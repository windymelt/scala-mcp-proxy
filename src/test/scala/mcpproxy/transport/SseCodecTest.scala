package mcpproxy.transport

import cats.effect.IO
import fs2.Stream
import munit.CatsEffectSuite

class SseCodecTest extends CatsEffectSuite {

  /** Feed lines joined by newlines into the SSE decoder. */
  private def decodeLines(lines: String*): IO[List[SseEvent]] =
    Stream
      .emit(lines.mkString("\n"))
      .through(SseCodec.decode[IO])
      .compile
      .toList

  test("Basic data-only event") {
    decodeLines("data: hello world", "").map { events =>
      assertEquals(events.length, 1)
      assertEquals(events.head.data, "hello world")
      assertEquals(events.head.event, None)
      assertEquals(events.head.id, None)
    }
  }

  test("Event with event type and data") {
    decodeLines("event: message", "data: payload", "").map { events =>
      assertEquals(events.length, 1)
      assertEquals(events.head.event, Some("message"))
      assertEquals(events.head.data, "payload")
    }
  }

  test("Event with id field") {
    decodeLines("id: 42", "data: content", "").map { events =>
      assertEquals(events.length, 1)
      assertEquals(events.head.id, Some("42"))
      assertEquals(events.head.data, "content")
    }
  }

  test("Multiple consecutive events") {
    decodeLines(
      "data: first",
      "",
      "data: second",
      "",
      "data: third",
      ""
    ).map { events =>
      assertEquals(events.length, 3)
      assertEquals(events.map(_.data), List("first", "second", "third"))
    }
  }

  test("Comment lines are ignored") {
    decodeLines(
      ": this is a comment",
      "data: actual data",
      ""
    ).map { events =>
      assertEquals(events.length, 1)
      assertEquals(events.head.data, "actual data")
    }
  }

  test("Encode then decode roundtrip") {
    val original = SseEvent(
      event = Some("message"),
      data = "hello",
      id = Some("1")
    )
    Stream
      .emit(original)
      .through(SseCodec.encode[IO])
      .through(SseCodec.decode[IO])
      .compile
      .toList
      .map { events =>
        assertEquals(events.length, 1)
        assertEquals(events.head.event, original.event)
        assertEquals(events.head.data, original.data)
        assertEquals(events.head.id, original.id)
      }
  }

  test("Multi-line data") {
    decodeLines("data: line1", "data: line2", "").map { events =>
      assertEquals(events.length, 1)
      assertEquals(events.head.data, "line1\nline2")
    }
  }
}
