package mcpproxy.proxy

import cats.effect.*
import cats.effect.std.Mutex
import _root_.io.circe.*
import _root_.io.circe.syntax.*
import mcpproxy.jsonrpc.*
import mcpproxy.jsonrpc.JsonRpcCodec.given
import mcpproxy.transport.McpTransport
import java.util.concurrent.atomic.AtomicLong

/** Transparent JSON-RPC proxy between two transports.
  *
  * Rather than parsing MCP-specific message types, this proxy forwards all
  * JSON-RPC messages transparently. Only `initialize` is handled specially to
  * extract server capabilities and info for re-serving to local clients.
  *
  * Communication with the remote process is serialized (send-then-read) via a
  * Mutex to ensure correct request-response pairing.
  */
object ProxyServer {

  case class RemoteInfo(
      serverName: String,
      initializeResult: Json
  )

  /** Create a proxy handler.
    *
    * Sends initialize to the remote synchronously, then returns the handler.
    */
  def create(remote: McpTransport): Resource[IO, ProxyHandler] = {
    for {
      mutex      <- Resource.eval(Mutex[IO])
      remoteInfo <- Resource.eval(initialize(remote))
    } yield new ProxyHandler(remote, mutex, remoteInfo)
  }

  private def initialize(remote: McpTransport): IO[RemoteInfo] = {
    for {
      _ <- IO(scribe.debug("Sending initialize to remote"))
      _ <- remote.send(
        JsonRpcMessage.request(
          RequestId.NumberId(0),
          "initialize",
          Some(
            Json.obj(
              "protocolVersion" := "2024-11-05",
              "capabilities"    := Json.obj(),
              "clientInfo"      := Json.obj(
                "name"    := "mcp-proxy-scala",
                "version" := "0.1.0"
              )
            )
          )
        )
      )
      _        <- IO(scribe.debug("Waiting for initialize response"))
      response <- waitForResponse(remote, RequestId.NumberId(0))
      // Extract server name
      serverName = response match {
        case JsonRpcMessage.Response(_, _, result) =>
          result.hcursor
            .downField("serverInfo")
            .downField("name")
            .as[String]
            .getOrElse("unknown")
        case _ => "unknown"
      }
      initResult = response match {
        case JsonRpcMessage.Response(_, _, result) => result
        case _                                     => Json.obj()
      }
      // Send initialized notification
      _ <- remote.send(
        JsonRpcMessage.notification("notifications/initialized")
      )
      _ <- IO(scribe.info(s"Initialized remote server: $serverName"))
    } yield RemoteInfo(serverName, initResult)
  }

  /** Read messages from remote until we get a response matching expectedId.
    * Notifications are silently discarded.
    */
  private def waitForResponse(
      remote: McpTransport,
      expectedId: RequestId
  ): IO[JsonRpcMessage] = {
    remote.readOne.flatMap {
      case r: JsonRpcMessage.Response if r.id == expectedId => IO.pure(r)
      case e: JsonRpcMessage.ErrorResponse if e.id.contains(expectedId) =>
        IO.pure(e)
      case _: JsonRpcMessage.Notification =>
        // Skip notifications, keep waiting
        waitForResponse(remote, expectedId)
      case other =>
        IO(scribe.debug(s"Skipping unexpected message: $other")) *>
          waitForResponse(remote, expectedId)
    }
  }
}

/** Handles incoming JSON-RPC messages by proxying to the remote server.
  *
  * All communication with the remote is serialized via a Mutex.
  */
class ProxyHandler(
    remote: McpTransport,
    mutex: Mutex[IO],
    val remoteInfo: ProxyServer.RemoteInfo
) {
  private val idCounter = new AtomicLong(1)

  def handle(message: JsonRpcMessage): IO[Option[JsonRpcMessage]] = {
    message match {
      case req: JsonRpcMessage.Request =>
        handleRequest(req).map(Some(_))
      case notif: JsonRpcMessage.Notification =>
        mutex.lock
          .surround {
            remote.send(notif)
          }
          .as(None)
      case _ =>
        IO.pure(None)
    }
  }

  private def handleRequest(
      req: JsonRpcMessage.Request
  ): IO[JsonRpcMessage] = {
    req.method match {
      case "initialize" =>
        IO.pure(
          JsonRpcMessage.response(req.id, remoteInfo.initializeResult)
        )
      case _ =>
        val remoteId = RequestId.NumberId(idCounter.getAndIncrement())
        // Serialize: send request, then read response
        mutex.lock.surround {
          for {
            _        <- remote.send(req.copy(id = remoteId))
            response <- waitForResponse(remoteId)
          } yield remapId(response, req.id)
        }
    }
  }

  private def waitForResponse(expectedId: RequestId): IO[JsonRpcMessage] = {
    remote.readOne.flatMap {
      case r: JsonRpcMessage.Response if r.id == expectedId => IO.pure(r)
      case e: JsonRpcMessage.ErrorResponse if e.id.contains(expectedId) =>
        IO.pure(e)
      case _: JsonRpcMessage.Notification =>
        waitForResponse(expectedId)
      case _ =>
        waitForResponse(expectedId)
    }
  }

  private def remapId(
      msg: JsonRpcMessage,
      originalId: RequestId
  ): JsonRpcMessage = {
    msg match {
      case r: JsonRpcMessage.Response      => r.copy(id = originalId)
      case e: JsonRpcMessage.ErrorResponse => e.copy(id = Some(originalId))
      case other                           => other
    }
  }
}
