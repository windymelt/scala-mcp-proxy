package mcpproxy.cli

import cats.effect.IO
import munit.CatsEffectSuite

class CliParserTest extends CatsEffectSuite {

  test("Client mode: URL argument returns ClientMode with SSE transport") {
    val result = CliParser.parseEither(List("http://localhost:8080/sse"))
    result match {
      case Right(AppMode.ClientMode(url, transport, headers, _)) =>
        assertEquals(url, "http://localhost:8080/sse")
        assertEquals(transport, Transport.SSE)
        assertEquals(headers, Map.empty[String, String])
      case other => fail(s"Expected ClientMode, got $other")
    }
  }

  test("Client mode: HTTPS URL returns ClientMode") {
    val result = CliParser.parseEither(List("https://remote.server/sse"))
    assert(result.isRight)
    assert(result.toOption.get.isInstanceOf[AppMode.ClientMode])
  }

  test("Server mode: command argument returns ServerMode") {
    val result = CliParser.parseEither(List("uvx", "mcp-server-fetch"))
    result match {
      case Right(mode: AppMode.ServerMode) =>
        assert(mode.defaultServer.isDefined)
        assertEquals(mode.defaultServer.get.command, "uvx")
        assertEquals(mode.defaultServer.get.args, List("mcp-server-fetch"))
      case other => fail(s"Expected ServerMode, got $other")
    }
  }

  test("HTTP backend mode: --http-backend flag returns HttpBackendMode") {
    val result = CliParser.parseEither(
      List("--http-backend", "http://localhost:3000", "node", "server.js")
    )
    result match {
      case Right(AppMode.HttpBackendMode(backendUrl, serverParams, headers)) =>
        assertEquals(backendUrl, "http://localhost:3000")
        assertEquals(serverParams.command, "node")
        assertEquals(serverParams.args, List("server.js"))
        assertEquals(headers, Map.empty[String, String])
      case other => fail(s"Expected HttpBackendMode, got $other")
    }
  }

  test("HTTP backend mode: no command returns error") {
    val result =
      CliParser.parseEither(List("--http-backend", "http://localhost:3000"))
    assert(result.isLeft)
    val msg = result.left.toOption.get.getMessage
    assert(msg.contains("HTTP backend mode requires a command"))
  }

  test("No arguments returns error with usage message") {
    val result = CliParser.parseEither(Nil)
    assert(result.isLeft)
    val msg = result.left.toOption.get.getMessage
    assert(msg.contains("Usage:"))
    assert(msg.contains("HTTP backend:"))
  }

  test("--transport streamablehttp sets StreamableHTTP transport") {
    val result = CliParser.parseEither(
      List("--transport", "streamablehttp", "http://localhost/mcp")
    )
    result match {
      case Right(AppMode.ClientMode(_, transport, _, _)) =>
        assertEquals(transport, Transport.StreamableHTTP)
      case other => fail(s"Expected ClientMode with StreamableHTTP, got $other")
    }
  }

  test("Server mode with --port and --host") {
    val result = CliParser.parseEither(
      List("--port", "8080", "--host", "0.0.0.0", "my-server")
    )
    result match {
      case Right(mode: AppMode.ServerMode) =>
        assertEquals(mode.serverSettings.port, 8080)
        assertEquals(mode.serverSettings.host, "0.0.0.0")
        assertEquals(mode.defaultServer.get.command, "my-server")
      case other => fail(s"Expected ServerMode with port/host, got $other")
    }
  }

  test("Server mode with --stateless flag (using -- separator)") {
    val result = CliParser.parseEither(List("--stateless", "--", "my-server"))
    result match {
      case Right(mode: AppMode.ServerMode) =>
        assert(mode.serverSettings.stateless)
        assertEquals(mode.defaultServer.get.command, "my-server")
      case other => fail(s"Expected ServerMode with stateless, got $other")
    }
  }
}
