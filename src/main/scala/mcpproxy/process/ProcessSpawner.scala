package mcpproxy.process

import cats.effect.*
import cats.effect.std.{Mutex, Queue}
import fs2.*
import fs2.io.process.{ProcessBuilder => Fs2ProcessBuilder}
import _root_.io.circe.parser.{decode => jsonDecode}
import _root_.io.circe.syntax.*
import mcpproxy.cli.StdioServerParams
import mcpproxy.jsonrpc.*
import mcpproxy.jsonrpc.JsonRpcCodec.given
import mcpproxy.transport.McpTransport

/** Spawns a child process and communicates via stdin/stdout JSON-RPC.
  *
  * Uses fs2 Process for spawning. On Scala Native 0.5 with multithreading,
  * IO.blocking runs on a separate thread, allowing concurrent read/write.
  */
object ProcessSpawner {

  def spawn(params: StdioServerParams): Resource[IO, McpTransport] = {
    val builder = Fs2ProcessBuilder(params.command, params.args*)
      .withExtraEnv(params.env)

    for {
      process    <- builder.spawn[IO]
      stdinQueue <- Resource.eval(Queue.unbounded[IO, String])
      // Background fiber: drains queue and writes to process stdin
      _ <- cats.effect.std.Supervisor[IO].flatMap { supervisor =>
        Resource.eval(
          supervisor.supervise(
            Stream
              .fromQueueUnterminated(stdinQueue)
              .through(fs2.text.utf8.encode)
              .through(process.stdin)
              .compile
              .drain
          )
        )
      }
      // Background fiber: reads process stdout into a queue
      readQueue <- Resource.eval(Queue.unbounded[IO, JsonRpcMessage])
      _         <- cats.effect.std.Supervisor[IO].flatMap { supervisor =>
        Resource.eval(
          supervisor.supervise(
            process.stdout
              .through(fs2.text.utf8.decode)
              .through(fs2.text.lines)
              .filter(_.trim.nonEmpty)
              .evalMap { line =>
                IO.fromEither(
                  jsonDecode[JsonRpcMessage](line).left.map(e =>
                    new RuntimeException(
                      s"Failed to parse JSON-RPC from process: ${e.getMessage}"
                    )
                  )
                )
              }
              .evalMap(readQueue.offer)
              .compile
              .drain
          )
        )
      }
    } yield new McpTransport {
      val incoming: Stream[IO, JsonRpcMessage] = {
        Stream.fromQueueUnterminated(readQueue)
      }

      def send(message: JsonRpcMessage): IO[Unit] = {
        val json = message.asJson.noSpaces + "\n"
        stdinQueue.offer(json)
      }

      override def readOne: IO[JsonRpcMessage] = {
        readQueue.take
      }
    }
  }
}
