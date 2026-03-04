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
}
