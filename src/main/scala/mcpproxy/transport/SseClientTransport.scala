package mcpproxy.transport

import cats.effect.*
import scala.concurrent.duration.DurationInt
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

/** SSE client transport.
  *
  * Connects to a remote MCP server via SSE:
  *   1. GET /sse to open SSE stream
  *   2. Receive "endpoint" event with POST URL for sending messages
  *   3. Receive "message" events with JSON-RPC responses
  *   4. POST to endpoint URL to send JSON-RPC requests
  */
object SseClientTransport {

  def connect(
      url: String,
      headers: Map[String, String],
      client: Client[IO]
  ): Resource[IO, McpTransport] = {
    for {
      endpointRef   <- Resource.eval(Ref[IO].of(Option.empty[Uri]))
      incomingQueue <- Resource.eval(Queue.unbounded[IO, JsonRpcMessage])
      sendMutex     <- Resource.eval(Mutex[IO])
      baseUri       <- Resource.eval(
        IO.fromEither(
          Uri
            .fromString(url)
            .left
            .map(e => new RuntimeException(s"Invalid URL: $url - ${e.message}"))
        )
      )
      // Start background fiber to consume SSE stream
      _ <- cats.effect.std.Supervisor[IO].flatMap { supervisor =>
        Resource.eval(
          supervisor.supervise(
            consumeSseStream(
              client,
              baseUri,
              headers,
              endpointRef,
              incomingQueue
            )
          )
        )
      }
    } yield new McpTransport {
      val incoming: Stream[IO, JsonRpcMessage] = {
        Stream.fromQueueUnterminated(incomingQueue)
      }

      def send(message: JsonRpcMessage): IO[Unit] = {
        sendMutex.lock.surround {
          waitForEndpoint(endpointRef).flatMap { endpoint =>
            val request = Request[IO](
              method = Method.POST,
              uri = endpoint,
              headers = Headers(
                Header.Raw(CIString("Content-Type"), "application/json") ::
                  headers.map { case (k, v) =>
                    Header.Raw(CIString(k), v)
                  }.toList
              )
            ).withEntity(message.asJson.noSpaces)
            client.expect[String](request).void
          }
        }
      }
    }
  }

  private def consumeSseStream(
      client: Client[IO],
      baseUri: Uri,
      headers: Map[String, String],
      endpointRef: Ref[IO, Option[Uri]],
      queue: Queue[IO, JsonRpcMessage]
  ): IO[Unit] = {
    val request = Request[IO](
      method = Method.GET,
      uri = baseUri,
      headers = Headers(
        headers.map { case (k, v) => Header.Raw(CIString(k), v) }.toList
      )
    )
    client
      .stream(request)
      .flatMap { response =>
        response.body
          .through(fs2.text.utf8.decode)
          .through(SseCodec.decode)
          .evalMap { event =>
            event.event match {
              case Some("endpoint") =>
                val endpointUrl = resolveEndpointUrl(baseUri, event.data)
                endpointRef.set(Some(endpointUrl))
              case Some("message") | None =>
                jsonDecode[JsonRpcMessage](event.data) match {
                  case Right(msg) => queue.offer(msg)
                  case Left(err)  =>
                    IO(
                      scribe
                        .warn(s"Failed to parse SSE message: ${err.getMessage}")
                    )
                }
              case Some(other) =>
                IO(scribe.debug(s"Ignoring SSE event type: $other"))
            }
          }
      }
      .compile
      .drain
  }

  private def resolveEndpointUrl(base: Uri, endpoint: String): Uri = {
    if (endpoint.startsWith("http://") || endpoint.startsWith("https://")) {
      Uri.unsafeFromString(endpoint)
    } else {
      // Relative URL: use base scheme + authority
      val resolved = Uri.unsafeFromString(endpoint)
      resolved.copy(scheme = base.scheme, authority = base.authority)
    }
  }

  private def waitForEndpoint(ref: Ref[IO, Option[Uri]]): IO[Uri] = {
    ref.get.flatMap {
      case Some(uri) => IO.pure(uri)
      case None      =>
        IO.sleep(50.millis) *> waitForEndpoint(ref)
    }
  }
}
