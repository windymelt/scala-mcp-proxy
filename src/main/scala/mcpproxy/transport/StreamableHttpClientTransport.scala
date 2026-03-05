package mcpproxy.transport

import cats.effect.*
import cats.effect.std.{Mutex, Queue}
import fs2.*
import org.http4s.*
import org.http4s.client.Client
import org.http4s.headers.`Content-Type`
import org.typelevel.ci.CIString
import _root_.io.circe.parser.{decode => jsonDecode}
import _root_.io.circe.syntax.*
import mcpproxy.jsonrpc.*
import mcpproxy.jsonrpc.JsonRpcCodec.given

/** Streamable HTTP client transport.
  *
  * Communicates with a remote MCP server via HTTP POST:
  *   - POST JSON-RPC message to the endpoint
  *   - Response may be JSON directly or SSE stream
  */
object StreamableHttpClientTransport {

  def connect(
      url: String,
      headers: Map[String, String],
      client: Client[IO]
  ): Resource[IO, McpTransport] = {
    for {
      incomingQueue <- Resource.eval(Queue.unbounded[IO, JsonRpcMessage])
      sendMutex     <- Resource.eval(Mutex[IO])
      sessionIdRef  <- Resource.eval(Ref.of[IO, Option[String]](None))
      baseUri       <- Resource.eval(
        IO.fromEither(
          Uri
            .fromString(url)
            .left
            .map(e => new RuntimeException(s"Invalid URL: $url - ${e.message}"))
        )
      )
    } yield new McpTransport {
      val incoming: Stream[IO, JsonRpcMessage] = {
        Stream.fromQueueUnterminated(incomingQueue)
      }

      def send(message: JsonRpcMessage): IO[Unit] = {
        sendMutex.lock.surround {
          for {
            sessionId <- sessionIdRef.get
            sessionHeaders = sessionId
              .map(id => Header.Raw(CIString("Mcp-Session-Id"), id))
              .toList
            request = Request[IO](
              method = Method.POST,
              uri = baseUri,
              headers = Headers(
                Header.Raw(CIString("Content-Type"), "application/json") ::
                  Header.Raw(
                    CIString("Accept"),
                    "application/json, text/event-stream"
                  ) ::
                  sessionHeaders :::
                  headers.map { case (k, v) =>
                    Header.Raw(CIString(k), v)
                  }.toList
              )
            ).withEntity(message.asJson.noSpaces)
            _ <- client
              .stream(request)
              .evalMap { response =>
                val newSessionId = response.headers
                  .get(CIString("mcp-session-id"))
                  .map(_.head.value)
                val saveSession = newSessionId match {
                  case Some(id) => sessionIdRef.set(Some(id))
                  case None     => IO.unit
                }
                saveSession *> {
                  if (response.status == Status.Accepted) {
                    IO.unit
                  } else {
                    val contentType =
                      response.headers.get[`Content-Type`].map(_.mediaType)
                    contentType match {
                      case Some(mediaType)
                          if mediaType.mainType == "text" && mediaType.subType == "event-stream" =>
                        // SSE response: parse events
                        response.body
                          .through(fs2.text.utf8.decode)
                          .through(SseCodec.decode)
                          .evalMap { event =>
                            jsonDecode[JsonRpcMessage](event.data) match {
                              case Right(msg) => incomingQueue.offer(msg)
                              case Left(err)  =>
                                IO(
                                  scribe.warn(
                                    s"Failed to parse SSE response: ${err.getMessage}"
                                  )
                                )
                            }
                          }
                          .compile
                          .drain
                      case _ =>
                        // JSON response
                        response.as[String].flatMap { body =>
                          jsonDecode[JsonRpcMessage](body) match {
                            case Right(msg) => incomingQueue.offer(msg)
                            case Left(err)  =>
                              IO(
                                scribe.warn(
                                  s"Failed to parse JSON response: ${err.getMessage}"
                                )
                              )
                          }
                        }
                    }
                  }
                }
              }
              .compile
              .drain
          } yield ()
        }
      }
    }
  }
}
