package mcpproxy.proxy

import cats.effect.*
import cats.effect.std.Queue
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
  */
object ProxyServer {

  /** Server capabilities extracted from the remote server's initialize
    * response.
    */
  case class RemoteInfo(
      serverName: String,
      initializeResult: Json
  )

  /** Create a proxy that bridges a local transport and a remote transport.
    *
    * Steps:
    *   1. Send initialize to the remote, capture capabilities
    *   2. Send notifications/initialized to the remote
    *   3. Return a handler that proxies all subsequent messages
    */
  def create(remote: McpTransport): Resource[IO, ProxyHandler] = {
    for {
      // Queue for responses coming back from the remote
      responseQueue <- Resource.eval(Queue.unbounded[IO, JsonRpcMessage])
      // Start a background fiber that reads remote incoming and routes responses
      _ <- cats.effect.std.Supervisor[IO].flatMap { supervisor =>
        Resource.eval(
          supervisor.supervise(
            remote.incoming
              .evalMap(responseQueue.offer)
              .compile
              .drain
          )
        )
      }
      // Initialize the remote server
      remoteInfo <- Resource.eval(initialize(remote, responseQueue))
    } yield new ProxyHandler(remote, responseQueue, remoteInfo)
  }

  private def initialize(
      remote: McpTransport,
      responseQueue: Queue[IO, JsonRpcMessage]
  ): IO[RemoteInfo] = {
    for {
      // Send initialize request
      _ <- remote.send(
        JsonRpcMessage.request(
          RequestId.NumberId(0),
          "initialize",
          Some(
            Json.obj(
              "protocolVersion" := "2024-11-05",
              "capabilities" := Json.obj(),
              "clientInfo" := Json.obj(
                "name" := "mcp-proxy-scala",
                "version" := "0.1.0"
              )
            )
          )
        )
      )
      // Wait for the response
      response <- waitForResponse(responseQueue, RequestId.NumberId(0))
      // Extract server name from response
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
    } yield RemoteInfo(serverName, initResult)
  }

  private def waitForResponse(
      queue: Queue[IO, JsonRpcMessage],
      expectedId: RequestId
  ): IO[JsonRpcMessage] = {
    queue.take.flatMap {
      case r: JsonRpcMessage.Response if r.id == expectedId             => IO.pure(r)
      case e: JsonRpcMessage.ErrorResponse if e.id.contains(expectedId) => IO.pure(e)
      case _ =>
        // Not the response we're looking for, keep waiting
        waitForResponse(queue, expectedId)
    }
  }
}

/** Handles incoming JSON-RPC messages by proxying to the remote server. */
class ProxyHandler(
    remote: McpTransport,
    responseQueue: Queue[IO, JsonRpcMessage],
    val remoteInfo: ProxyServer.RemoteInfo
) {
  private val idCounter = new AtomicLong(1)

  /** Handle a JSON-RPC message from the local side.
    *
    * @return
    *   Some(response) for requests, None for notifications
    */
  def handle(message: JsonRpcMessage): IO[Option[JsonRpcMessage]] = {
    message match {
      case req: JsonRpcMessage.Request =>
        handleRequest(req).map(Some(_))
      case notif: JsonRpcMessage.Notification =>
        remote.send(notif).as(None)
      case _ =>
        IO.pure(None)
    }
  }

  private def handleRequest(
      req: JsonRpcMessage.Request
  ): IO[JsonRpcMessage] = {
    req.method match {
      case "initialize" =>
        // Return cached capabilities from the remote
        IO.pure(
          JsonRpcMessage.response(req.id, remoteInfo.initializeResult)
        )
      case _ =>
        // Forward to remote with a new ID, then remap the response ID
        val remoteId = RequestId.NumberId(idCounter.getAndIncrement())
        for {
          _ <- remote.send(req.copy(id = remoteId))
          response <- waitForResponse(remoteId)
        } yield remapId(response, req.id)
    }
  }

  private def waitForResponse(expectedId: RequestId): IO[JsonRpcMessage] = {
    responseQueue.take.flatMap {
      case r: JsonRpcMessage.Response if r.id == expectedId => IO.pure(r)
      case e: JsonRpcMessage.ErrorResponse if e.id.contains(expectedId) =>
        IO.pure(e)
      case other =>
        // Not our response (could be a notification from remote), re-enqueue
        responseQueue.offer(other) *> waitForResponse(expectedId)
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
