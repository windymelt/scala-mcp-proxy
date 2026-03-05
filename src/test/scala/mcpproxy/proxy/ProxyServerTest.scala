package mcpproxy.proxy

import cats.effect.IO
import cats.effect.std.Queue
import cats.syntax.all.*
import fs2.Stream
import io.circe.*
import io.circe.syntax.*
import munit.CatsEffectSuite
import mcpproxy.jsonrpc.*
import mcpproxy.jsonrpc.JsonRpcCodec.given
import mcpproxy.transport.McpTransport

class ProxyServerTest extends CatsEffectSuite {

  /** Queue-based mock transport. inQ: messages the handler reads (simulated
    * remote responses). sentQ: messages the handler sends (captured for
    * assertions).
    */
  private class MockTransport(
      val inQ: Queue[IO, JsonRpcMessage],
      val sentQ: Queue[IO, JsonRpcMessage]
  ) extends McpTransport {
    def incoming: Stream[IO, JsonRpcMessage] =
      Stream.fromQueueUnterminated(inQ)
    def send(message: JsonRpcMessage): IO[Unit] =
      sentQ.offer(message)
    override def readOne: IO[JsonRpcMessage] =
      inQ.take
  }

  private def createMock(
      incomingMessages: List[JsonRpcMessage]
  ): IO[MockTransport] =
    for {
      inQ   <- Queue.unbounded[IO, JsonRpcMessage]
      sentQ <- Queue.unbounded[IO, JsonRpcMessage]
      _     <- incomingMessages.traverse_(inQ.offer)
    } yield new MockTransport(inQ, sentQ)

  private val initializeResult = Json.obj(
    "protocolVersion" := "2024-11-05",
    "capabilities"    := Json.obj(),
    "serverInfo"      := Json.obj(
      "name"    := "test-server",
      "version" := "1.0"
    )
  )

  test("ProxyServer.create sends initialize and returns RemoteInfo") {
    val initResponse = JsonRpcMessage.response(
      RequestId.NumberId(0),
      initializeResult
    )

    createMock(List(initResponse)).flatMap { mock =>
      ProxyServer.create(mock).use { handler =>
        for {
          _ <- IO(assertEquals(handler.remoteInfo.serverName, "test-server"))
          _ <- IO(
            assertEquals(handler.remoteInfo.initializeResult, initializeResult)
          )
          sent1 <- mock.sentQ.take
          _     <- IO {
            sent1 match {
              case r: JsonRpcMessage.Request =>
                assertEquals(r.method, "initialize")
              case other => fail(s"Expected Request, got $other")
            }
          }
          sent2 <- mock.sentQ.take
          _     <- IO {
            sent2 match {
              case n: JsonRpcMessage.Notification =>
                assertEquals(n.method, "notifications/initialized")
              case other => fail(s"Expected Notification, got $other")
            }
          }
        } yield ()
      }
    }
  }

  test("ProxyHandler.handle forwards Request and returns response") {
    val initResponse = JsonRpcMessage.response(
      RequestId.NumberId(0),
      initializeResult
    )
    val toolsResult = Json.obj("tools" := Json.arr())

    createMock(List(initResponse)).flatMap { mock =>
      ProxyServer.create(mock).use { handler =>
        for {
          _ <- mock.sentQ.take // drain initialize request
          _ <- mock.sentQ.take // drain initialized notification
          // Start fiber that watches sentQ for forwarded request, then injects response into inQ
          fiber <- (for {
            sent <- mock.sentQ.take
            remappedId = sent match {
              case r: JsonRpcMessage.Request => r.id
              case _                         => RequestId.NumberId(1)
            }
            _ <- mock.inQ.offer(
              JsonRpcMessage.response(remappedId, toolsResult)
            )
          } yield ()).start
          clientReq = JsonRpcMessage.request(
            RequestId.StringId("client-1"),
            "tools/list"
          )
          result <- handler.handle(clientReq)
          _      <- fiber.join
        } yield {
          assert(result.isDefined)
          result.get match {
            case r: JsonRpcMessage.Response =>
              assertEquals(r.id, RequestId.StringId("client-1"))
              assertEquals(r.result, toolsResult)
            case other => fail(s"Expected Response, got $other")
          }
        }
      }
    }
  }

  test("ProxyHandler.handle returns cached result for initialize request") {
    val initResponse = JsonRpcMessage.response(
      RequestId.NumberId(0),
      initializeResult
    )

    createMock(List(initResponse)).flatMap { mock =>
      ProxyServer.create(mock).use { handler =>
        for {
          _ <- mock.sentQ.take // drain initialize
          _ <- mock.sentQ.take // drain initialized
          clientInit = JsonRpcMessage.request(
            RequestId.StringId("init-1"),
            "initialize",
            Some(Json.obj("capabilities" := Json.obj()))
          )
          result <- handler.handle(clientInit)
        } yield {
          assert(result.isDefined)
          result.get match {
            case r: JsonRpcMessage.Response =>
              assertEquals(r.id, RequestId.StringId("init-1"))
              assertEquals(r.result, initializeResult)
            case other => fail(s"Expected cached Response, got $other")
          }
        }
      }
    }
  }

  test("ProxyHandler.handle forwards Notification and returns None") {
    val initResponse = JsonRpcMessage.response(
      RequestId.NumberId(0),
      initializeResult
    )

    createMock(List(initResponse)).flatMap { mock =>
      ProxyServer.create(mock).use { handler =>
        for {
          _ <- mock.sentQ.take // drain initialize
          _ <- mock.sentQ.take // drain initialized
          notif = JsonRpcMessage.notification("notifications/progress")
          result <- handler.handle(notif)
          sent   <- mock.sentQ.take
        } yield {
          assertEquals(result, None)
          sent match {
            case n: JsonRpcMessage.Notification =>
              assertEquals(n.method, "notifications/progress")
            case other => fail(s"Expected Notification forwarded, got $other")
          }
        }
      }
    }
  }
}
