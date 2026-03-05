package mcpproxy.transport

import cats.effect.IO
import cats.effect.std.Queue
import munit.CatsEffectSuite
import org.http4s.*
import org.http4s.client.Client
import org.http4s.headers.`Content-Type`
import org.typelevel.ci.CIString
import io.circe.syntax.*
import mcpproxy.jsonrpc.*
import mcpproxy.jsonrpc.JsonRpcCodec.given

class StreamableHttpClientTransportTest extends CatsEffectSuite {

  private val initRequest = JsonRpcMessage.request(
    RequestId.NumberId(1),
    "initialize"
  )

  private val initResponse = JsonRpcMessage.response(
    RequestId.NumberId(1),
    io.circe.Json.obj()
  )

  private val notification =
    JsonRpcMessage.notification("notifications/initialized")

  test("Mcp-Session-Id from response is sent in subsequent requests") {
    val sessionId = "test-session-123"

    val requestLog = Queue.unbounded[IO, Request[IO]].unsafeRunSync()

    val mockClient = Client.apply[IO] { req =>
      cats.effect.Resource.eval {
        requestLog.offer(req).as {
          val hasSessionId = req.headers
            .get(CIString("mcp-session-id"))
            .map(_.head.value)

          hasSessionId match {
            case None =>
              // First request: return response with session ID header
              Response[IO](Status.Ok)
                .withHeaders(
                  Header.Raw(CIString("Content-Type"), "application/json"),
                  Header.Raw(CIString("Mcp-Session-Id"), sessionId)
                )
                .withEntity((initResponse: JsonRpcMessage).asJson.noSpaces)
            case Some(_) =>
              // Subsequent request: return 202 Accepted (notification response)
              Response[IO](Status.Accepted)
          }
        }
      }
    }

    StreamableHttpClientTransport
      .connect("http://localhost:8080/mcp", Map.empty, mockClient)
      .use { transport =>
        for {
          // First send: should NOT have session ID header
          _    <- transport.send(initRequest)
          req1 <- requestLog.take
          _    <- IO(
            assertEquals(
              req1.headers.get(CIString("mcp-session-id")),
              None
            )
          )

          // Second send: should have session ID header from first response
          _    <- transport.send(notification)
          req2 <- requestLog.take
          _    <- IO(
            assertEquals(
              req2.headers.get(CIString("mcp-session-id")).map(_.head.value),
              Some(sessionId)
            )
          )
        } yield ()
      }
  }

  test("202 Accepted with empty body does not cause errors") {
    val mockClient = Client.apply[IO] { _ =>
      cats.effect.Resource.eval {
        IO.pure(Response[IO](Status.Accepted))
      }
    }

    StreamableHttpClientTransport
      .connect("http://localhost:8080/mcp", Map.empty, mockClient)
      .use { transport =>
        // Should complete without error
        transport.send(notification)
      }
  }
}
