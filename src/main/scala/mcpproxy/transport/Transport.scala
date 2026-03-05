package mcpproxy.transport

import cats.effect.IO
import fs2.Stream
import mcpproxy.jsonrpc.JsonRpcMessage

/** Bidirectional JSON-RPC transport abstraction. */
trait McpTransport {

  /** Incoming message stream from the remote side. */
  def incoming: Stream[IO, JsonRpcMessage]

  /** Send a message to the remote side. */
  def send(message: JsonRpcMessage): IO[Unit]

  /** Read a single message from the remote side.
    *
    * Default implementation pulls one element from `incoming`. Process-based
    * transports override this with a direct blocking read to avoid concurrency
    * issues on single-threaded runtimes.
    */
  def readOne: IO[JsonRpcMessage] = {
    incoming.head.compile.lastOrError
  }
}
