package mcpproxy.transport

import fs2.*

/** Server-Sent Event representation. */
case class SseEvent(
    event: Option[String] = None,
    data: String,
    id: Option[String] = None,
    retry: Option[Int] = None
)

/** SSE wire format encoder/decoder as fs2 Pipes. */
object SseCodec:

  /** Parse an SSE text stream into SseEvent values.
    *
    * SSE format: fields separated by newlines, events separated by blank lines.
    *   event: <type>
    *   data: <payload>
    *   id: <id>
    *   retry: <ms>
    *   (blank line)
    */
  def decode[F[_]]: Pipe[F, String, SseEvent] =
    _.through(fs2.text.lines)
      .scan(DecoderState.empty) { (state, line) =>
        if line.isEmpty then
          // Blank line = end of event
          val data = state.dataLines.mkString("\n")
          if data.nonEmpty then
            state.copy(
              emitted = Some(
                SseEvent(
                  event = state.currentEvent,
                  data = data,
                  id = state.currentId,
                  retry = state.currentRetry
                )
              ),
              dataLines = Vector.empty,
              currentEvent = None,
              currentId = None,
              currentRetry = None
            )
          else state.copy(emitted = None)
        else if line.startsWith("data: ") then
          state.copy(
            dataLines = state.dataLines :+ line.drop(6),
            emitted = None
          )
        else if line.startsWith("data:") then
          state.copy(
            dataLines = state.dataLines :+ line.drop(5),
            emitted = None
          )
        else if line.startsWith("event: ") then
          state.copy(currentEvent = Some(line.drop(7)), emitted = None)
        else if line.startsWith("event:") then
          state.copy(currentEvent = Some(line.drop(6)), emitted = None)
        else if line.startsWith("id: ") then
          state.copy(currentId = Some(line.drop(4)), emitted = None)
        else if line.startsWith("id:") then
          state.copy(currentId = Some(line.drop(3)), emitted = None)
        else if line.startsWith("retry: ") then
          state.copy(
            currentRetry = line.drop(7).toIntOption,
            emitted = None
          )
        else if line.startsWith(":") then
          // Comment line, ignore
          state.copy(emitted = None)
        else
          state.copy(emitted = None)
      }
      .collect { case DecoderState(Some(event), _, _, _, _) => event }

  private case class DecoderState(
      emitted: Option[SseEvent],
      dataLines: Vector[String],
      currentEvent: Option[String],
      currentId: Option[String],
      currentRetry: Option[Int]
  )

  private object DecoderState:
    val empty: DecoderState =
      DecoderState(None, Vector.empty, None, None, None)

  /** Encode SseEvent values to SSE wire format text. */
  def encode[F[_]]: Pipe[F, SseEvent, String] =
    _.flatMap { event =>
      val parts = Vector.newBuilder[String]
      event.event.foreach(e => parts += s"event: $e\n")
      event.data.split("\n", -1).foreach(d => parts += s"data: $d\n")
      event.id.foreach(i => parts += s"id: $i\n")
      event.retry.foreach(r => parts += s"retry: $r\n")
      parts += "\n" // blank line terminator
      Stream.emits(parts.result())
    }
