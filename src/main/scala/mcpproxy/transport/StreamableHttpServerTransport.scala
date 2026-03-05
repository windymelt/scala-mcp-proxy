package mcpproxy.transport

import cats.effect.*
import fs2.*
import org.http4s.*
import org.http4s.dsl.io.*
import org.typelevel.ci.CIString
import _root_.io.circe.parser.{decode => jsonDecode}
import _root_.io.circe.syntax.*
import mcpproxy.jsonrpc.*
import mcpproxy.jsonrpc.JsonRpcCodec.given
import mcpproxy.proxy.ProxyHandler

/** Streamable HTTP server routes.
  *
  *   - POST /mcp : Receive JSON-RPC, return response as JSON or SSE
  *   - Notifications get 202 Accepted
  */
object StreamableHttpServerTransport {

  def routes(handler: ProxyHandler): HttpRoutes[IO] = {
    HttpRoutes.of[IO] {
      case req @ POST -> Root / "mcp" => {
        val acceptsSSE = req.headers
          .get(CIString("Accept"))
          .exists(_.exists(_.value.contains("text/event-stream")))

        req.as[String].flatMap { body =>
          jsonDecode[JsonRpcMessage](body) match {
            case Right(msg) =>
              msg match {
                case _: JsonRpcMessage.Notification =>
                  handler.handle(msg) *> Accepted()
                case _ if acceptsSSE =>
                  handler.handle(msg).flatMap {
                    case Some(response) => {
                      val event =
                        SseEvent(Some("message"), response.asJson.noSpaces)
                      val sseStream: Stream[IO, Byte] = Stream
                        .emit[IO, SseEvent](event)
                        .through(SseCodec.encode)
                        .through(fs2.text.utf8.encode)
                      Ok(sseStream).map(
                        _.withContentType(
                          headers.`Content-Type`(
                            MediaType.unsafeParse("text/event-stream")
                          )
                        )
                      )
                    }
                    case None => Accepted()
                  }
                case _ =>
                  handler.handle(msg).flatMap {
                    case Some(response) =>
                      Ok(response.asJson.noSpaces).map(
                        _.withContentType(
                          headers.`Content-Type`(MediaType.application.json)
                        )
                      )
                    case None => Accepted()
                  }
              }
            case Left(err) =>
              BadRequest(s"Invalid JSON-RPC: ${err.getMessage}")
          }
        }
      }
    }
  }
}
