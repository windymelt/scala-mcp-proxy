package mcpproxy.transport

import cats.effect.*
import cats.effect.std.Queue
import cats.implicits.*
import fs2.*
import fs2.concurrent.Topic
import org.http4s.*
import org.http4s.dsl.io.*
import org.typelevel.ci.CIString
import _root_.io.circe.parser.{decode => jsonDecode}
import _root_.io.circe.syntax.*
import mcpproxy.jsonrpc.*
import mcpproxy.jsonrpc.JsonRpcCodec.given
import java.util.concurrent.atomic.AtomicLong

/** SSE server transport.
  *
  * For each client connection:
  *   - GET /sse : Returns SSE stream. First event is "endpoint" with POST URL.
  *   - POST /messages/?session_id=xxx : Receives messages from client.
  */
object SseServerTransport {

  case class SseSession(
      id: String,
      incomingQueue: Queue[IO, JsonRpcMessage],
      outgoingTopic: Topic[IO, Option[SseEvent]]
  )

  private val sessionCounter = new AtomicLong(0)

  def nextSessionId(): String = {
    val ts  = System.currentTimeMillis()
    val seq = sessionCounter.getAndIncrement()
    f"$ts%x-$seq%04x"
  }

  def create(basePath: String = ""): Resource[IO, SseServerRoutes] = {
    for {
      sessions <- Resource.eval(Ref[IO].of(Map.empty[String, SseSession]))
    } yield new SseServerRoutes(sessions, basePath)
  }
}

class SseServerRoutes(
    sessions: Ref[IO, Map[String, SseServerTransport.SseSession]],
    basePath: String
) {
  import SseServerTransport.*

  def routes: HttpRoutes[IO] = {
    HttpRoutes.of[IO] {
      case GET -> Root / "sse" => {
        for {
          sessionId <- IO(SseServerTransport.nextSessionId())
          queue     <- Queue.unbounded[IO, JsonRpcMessage]
          topic     <- Topic[IO, Option[SseEvent]]
          session = SseSession(sessionId, queue, topic)
          _ <- sessions.update(_ + (sessionId -> session))
          endpointEvent = SseEvent(
            Some("endpoint"),
            s"$basePath/messages?session_id=$sessionId"
          )
          sseStream = Stream.emit(endpointEvent) ++
            topic
              .subscribe(1024)
              .collect { case Some(event) => event }
          body = sseStream
            .through(SseCodec.encode)
            .through(fs2.text.utf8.encode)
          response <- Ok(body).map(
            _.withContentType(
              headers.`Content-Type`(MediaType.unsafeParse("text/event-stream"))
            ).putHeaders(
              Header.Raw(CIString("Cache-Control"), "no-cache"),
              Header.Raw(CIString("Connection"), "keep-alive")
            )
          )
        } yield response
      }

      case req @ POST -> Root / "messages" => {
        val sessionId = req.uri.query.params.get("session_id")
        sessionId match {
          case Some(sid) =>
            sessions.get.flatMap { sessionMap =>
              sessionMap.get(sid) match {
                case Some(session) =>
                  req.as[String].flatMap { body =>
                    jsonDecode[JsonRpcMessage](body) match {
                      case Right(msg) =>
                        session.incomingQueue.offer(msg) *> Accepted()
                      case Left(err) =>
                        BadRequest(s"Invalid JSON-RPC: ${err.getMessage}")
                    }
                  }
                case None => NotFound(s"Session not found: $sid")
              }
            }
          case None => BadRequest("Missing session_id parameter")
        }
      }
    }
  }

  /** Get a transport for a specific session. */
  def transportFor(sessionId: String): IO[Option[McpTransport]] = {
    sessions.get.map { sessionMap =>
      sessionMap.get(sessionId).map { session =>
        new McpTransport {
          val incoming: Stream[IO, JsonRpcMessage] = {
            Stream.fromQueueUnterminated(session.incomingQueue)
          }

          def send(msg: JsonRpcMessage): IO[Unit] = {
            val event = SseEvent(Some("message"), msg.asJson.noSpaces)
            session.outgoingTopic.publish1(Some(event)).void
          }
        }
      }
    }
  }

  /** Get all session IDs. */
  def sessionIds: IO[Set[String]] = {
    sessions.get.map(_.keySet)
  }

  /** Remove a session. */
  def removeSession(sessionId: String): IO[Unit] = {
    sessions.update(_ - sessionId)
  }
}
