package mcpproxy.process

import cats.effect.*
import cats.effect.std.Mutex
import fs2.*
import fs2.io.process.{ProcessBuilder, Process}
import _root_.io.circe.parser.{decode => jsonDecode}
import _root_.io.circe.syntax.*
import mcpproxy.cli.StdioServerParams
import mcpproxy.jsonrpc.*
import mcpproxy.jsonrpc.JsonRpcCodec.given
import mcpproxy.transport.McpTransport

/** Spawns a child process and communicates via stdin/stdout JSON-RPC. */
object ProcessSpawner {

  /** Spawn an MCP stdio server process and return a transport wrapping its
    * stdin/stdout.
    */
  def spawn(params: StdioServerParams): Resource[IO, McpTransport] = {
    val builder = ProcessBuilder(params.command, params.args*)
      .withExtraEnv(params.env)

    for {
      process <- builder.spawn[IO]
      outMutex <- Resource.eval(Mutex[IO])
    } yield new McpTransport {
      val incoming: Stream[IO, JsonRpcMessage] = {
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
      }

      def send(message: JsonRpcMessage): IO[Unit] = {
        outMutex.lock.surround {
          val json = message.asJson.noSpaces + "\n"
          Stream
            .emit(json)
            .through(fs2.text.utf8.encode)
            .through(process.stdin)
            .compile
            .drain
        }
      }
    }
  }
}
