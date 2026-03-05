package mcpproxy.jsonrpc

import io.circe.*
import io.circe.syntax.*
import io.circe.parser.*
import munit.CatsEffectSuite
import JsonRpcCodec.given

class JsonRpcCodecTest extends CatsEffectSuite {

  test("Request encode/decode roundtrip") {
    val req = JsonRpcMessage.request(
      RequestId.NumberId(1),
      "tools/list",
      Some(Json.obj("cursor" := "abc"))
    )
    val json    = (req: JsonRpcMessage).asJson
    val decoded = json.as[JsonRpcMessage]
    assertEquals(decoded, Right(req: JsonRpcMessage))
  }

  test("Notification encode/decode roundtrip") {
    val notif = JsonRpcMessage.notification(
      "notifications/initialized",
      Some(Json.obj("key" := "value"))
    )
    val json    = (notif: JsonRpcMessage).asJson
    val decoded = json.as[JsonRpcMessage]
    assertEquals(decoded, Right(notif: JsonRpcMessage))
  }

  test("Response encode/decode roundtrip") {
    val resp = JsonRpcMessage.response(
      RequestId.NumberId(42),
      Json.obj("tools" := Json.arr())
    )
    val json    = (resp: JsonRpcMessage).asJson
    val decoded = json.as[JsonRpcMessage]
    assertEquals(decoded, Right(resp: JsonRpcMessage))
  }

  test("ErrorResponse encode/decode roundtrip") {
    val err = JsonRpcMessage.errorResponse(
      Some(RequestId.NumberId(5)),
      JsonRpcError(-32600, "Invalid Request")
    )
    val json    = (err: JsonRpcMessage).asJson
    val decoded = json.as[JsonRpcMessage]
    assertEquals(decoded, Right(err: JsonRpcMessage))
  }

  test("RequestId: NumberId roundtrip") {
    val id   = RequestId.NumberId(123)
    val json = id.asJson
    assertEquals(json, Json.fromLong(123))
    assertEquals(json.as[RequestId], Right(id))
  }

  test("RequestId: StringId roundtrip") {
    val id   = RequestId.StringId("req-abc")
    val json = id.asJson
    assertEquals(json, Json.fromString("req-abc"))
    assertEquals(json.as[RequestId], Right(id))
  }

  test("Request without params") {
    val req  = JsonRpcMessage.request(RequestId.NumberId(1), "ping")
    val json = (req: JsonRpcMessage).asJson
    // params should not appear in JSON
    assert(json.hcursor.downField("params").focus.isEmpty)
    val decoded = json.as[JsonRpcMessage]
    assertEquals(decoded, Right(req: JsonRpcMessage))
  }

  test("Null id decoded as Notification") {
    val jsonStr = """{"jsonrpc":"2.0","method":"test","id":null}"""
    val decoded = parse(jsonStr).flatMap(_.as[JsonRpcMessage])
    decoded match {
      case Right(_: JsonRpcMessage.Notification) => () // expected
      case other => fail(s"Expected Notification for null id, got $other")
    }
  }

  test("Invalid JSON causes DecodingFailure") {
    val jsonStr = """{"jsonrpc":"2.0"}"""
    val decoded = parse(jsonStr).flatMap(_.as[JsonRpcMessage])
    assert(decoded.isLeft)
  }
}
