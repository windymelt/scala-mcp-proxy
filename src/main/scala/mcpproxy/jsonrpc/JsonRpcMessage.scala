package mcpproxy.jsonrpc

import io.circe.Json

/** JSON-RPC 2.0 request ID (string or number). */
enum RequestId {
  case StringId(value: String)
  case NumberId(value: Long)
}

/** JSON-RPC 2.0 error object. */
case class JsonRpcError(
    code: Int,
    message: String,
    data: Option[Json] = None
)

/** JSON-RPC 2.0 message ADT. */
sealed trait JsonRpcMessage

object JsonRpcMessage {

  /** Request: has id and method. */
  case class Request(
      jsonrpc: String,
      id: RequestId,
      method: String,
      params: Option[Json]
  ) extends JsonRpcMessage

  /** Notification: has method but no id. */
  case class Notification(
      jsonrpc: String,
      method: String,
      params: Option[Json]
  ) extends JsonRpcMessage

  /** Successful response: has id and result. */
  case class Response(
      jsonrpc: String,
      id: RequestId,
      result: Json
  ) extends JsonRpcMessage

  /** Error response: has id (possibly null) and error. */
  case class ErrorResponse(
      jsonrpc: String,
      id: Option[RequestId],
      error: JsonRpcError
  ) extends JsonRpcMessage

  def request(
      id: RequestId,
      method: String,
      params: Option[Json] = None
  ): Request = {
    Request("2.0", id, method, params)
  }

  def notification(
      method: String,
      params: Option[Json] = None
  ): Notification = {
    Notification("2.0", method, params)
  }

  def response(id: RequestId, result: Json): Response = {
    Response("2.0", id, result)
  }

  def errorResponse(
      id: Option[RequestId],
      error: JsonRpcError
  ): ErrorResponse = {
    ErrorResponse("2.0", id, error)
  }
}
