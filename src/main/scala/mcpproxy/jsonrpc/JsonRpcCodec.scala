package mcpproxy.jsonrpc

import io.circe.*
import io.circe.syntax.*

object JsonRpcCodec {

  // --- RequestId ---

  given Encoder[RequestId] = Encoder.instance {
    case RequestId.StringId(s) => Json.fromString(s)
    case RequestId.NumberId(n) => Json.fromLong(n)
  }

  given Decoder[RequestId] = Decoder.instance { cursor =>
    cursor
      .as[Long]
      .map(RequestId.NumberId(_))
      .orElse(cursor.as[String].map(RequestId.StringId(_)))
  }

  // --- JsonRpcError ---

  given Encoder[JsonRpcError] = Encoder.instance { e =>
    val base = Json.obj(
      "code"    := e.code,
      "message" := e.message
    )
    e.data match {
      case Some(d) => base.deepMerge(Json.obj("data" := d))
      case None    => base
    }
  }

  given Decoder[JsonRpcError] = Decoder.instance { c =>
    for {
      code    <- c.downField("code").as[Int]
      message <- c.downField("message").as[String]
      data    <- c.downField("data").as[Option[Json]]
    } yield JsonRpcError(code, message, data)
  }

  // --- JsonRpcMessage ---

  given Encoder[JsonRpcMessage] = Encoder.instance {
    case r: JsonRpcMessage.Request => {
      val base = Json.obj(
        "jsonrpc" := r.jsonrpc,
        "id"      := r.id,
        "method"  := r.method
      )
      r.params match {
        case Some(p) => base.deepMerge(Json.obj("params" := p))
        case None    => base
      }
    }

    case n: JsonRpcMessage.Notification => {
      val base = Json.obj(
        "jsonrpc" := n.jsonrpc,
        "method"  := n.method
      )
      n.params match {
        case Some(p) => base.deepMerge(Json.obj("params" := p))
        case None    => base
      }
    }

    case r: JsonRpcMessage.Response =>
      Json.obj(
        "jsonrpc" := r.jsonrpc,
        "id"      := r.id,
        "result"  := r.result
      )

    case e: JsonRpcMessage.ErrorResponse =>
      Json.obj(
        "jsonrpc" := e.jsonrpc,
        "id"      := e.id,
        "error"   := e.error
      )
  }

  /** Decode by discriminating on field presence:
    *   - "method" + "id" => Request
    *   - "method" without "id" => Notification
    *   - "error" => ErrorResponse
    *   - "result" => Response
    */
  given Decoder[JsonRpcMessage] = Decoder.instance { c =>
    val hasMethod = c.downField("method").focus.isDefined
    val hasId     = c.downField("id").focus.exists(!_.isNull)
    val hasError  = c.downField("error").focus.isDefined
    val hasResult = c.downField("result").focus.isDefined

    if (hasMethod && hasId) {
      for {
        jsonrpc <- c.downField("jsonrpc").as[String]
        id      <- c.downField("id").as[RequestId]
        method  <- c.downField("method").as[String]
        params  <- c.downField("params").as[Option[Json]]
      } yield JsonRpcMessage.Request(jsonrpc, id, method, params)
    } else if (hasMethod && !hasId) {
      for {
        jsonrpc <- c.downField("jsonrpc").as[String]
        method  <- c.downField("method").as[String]
        params  <- c.downField("params").as[Option[Json]]
      } yield JsonRpcMessage.Notification(jsonrpc, method, params)
    } else if (hasError) {
      for {
        jsonrpc <- c.downField("jsonrpc").as[String]
        id      <- c.downField("id").as[Option[RequestId]]
        error   <- c.downField("error").as[JsonRpcError]
      } yield JsonRpcMessage.ErrorResponse(jsonrpc, id, error)
    } else if (hasResult) {
      for {
        jsonrpc <- c.downField("jsonrpc").as[String]
        id      <- c.downField("id").as[RequestId]
        result  <- c.downField("result").as[Json]
      } yield JsonRpcMessage.Response(jsonrpc, id, result)
    } else {
      Left(DecodingFailure("Unrecognized JSON-RPC message", c.history))
    }
  }
}
