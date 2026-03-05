package mcpproxy.transport

import cats.effect.*
import fs2.*
import fs2.io.*
import _root_.io.circe.parser.{decode => jsonDecode}
import _root_.io.circe.syntax.*
import mcpproxy.jsonrpc.*
import mcpproxy.jsonrpc.JsonRpcCodec.given

/** Transport over the current process's stdin/stdout.
  *
  * MCP stdio transport uses newline-delimited JSON messages.
  */
object StdioTransport {
  def make: Resource[IO, McpTransport] = {
    for {
      outMutex <- Resource.eval(cats.effect.std.Mutex[IO])
    } yield new McpTransport {
      val incoming: Stream[IO, JsonRpcMessage] = {
        fs2.io
          .stdinUtf8[IO](4096)
          .through(fs2.text.lines)
          .filter(_.trim.nonEmpty)
          .evalMap { line =>
            IO.fromEither(
              jsonDecode[JsonRpcMessage](line).left.map(e =>
                new RuntimeException(
                  s"Failed to parse JSON-RPC message: ${e.getMessage}"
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
            .through(fs2.io.stdout[IO])
            .compile
            .drain
        }
      }
    }
  }
}
