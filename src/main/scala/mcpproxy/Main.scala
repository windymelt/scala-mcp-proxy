package mcpproxy

import cats.effect.*
import cats.implicits.*
import mcpproxy.cli.*
import mcpproxy.proxy.*
import mcpproxy.transport.*
import org.http4s.ember.client.EmberClientBuilder

object Main extends IOApp {

  def run(args: List[String]): IO[ExitCode] = {
    CliParser.parse(args).flatMap {
      case mode: AppMode.ClientMode => runClientMode(mode)
      case mode: AppMode.ServerMode => runServerMode(mode)
    }.as(ExitCode.Success)
      .handleErrorWith { err =>
        IO(scribe.error(s"Fatal error: ${err.getMessage}")).as(ExitCode.Error)
      }
  }

  private def runClientMode(config: AppMode.ClientMode): IO[Unit] = {
    val resources = for {
      httpClient <- EmberClientBuilder.default[IO].build
      remoteTransport <- config.transport match {
        case Transport.SSE =>
          SseClientTransport.connect(config.url, config.headers, httpClient)
        case Transport.StreamableHTTP =>
          StreamableHttpClientTransport.connect(config.url, config.headers, httpClient)
      }
      handler <- ProxyServer.create(remoteTransport)
      stdioTransport <- StdioTransport.make
    } yield (stdioTransport, handler)

    resources.use { case (stdio, handler) =>
      IO(scribe.info(s"Connected to remote MCP server: ${handler.remoteInfo.serverName}")) *>
        stdio.incoming
          .evalMap(handler.handle)
          .collect { case Some(response) => response }
          .evalMap(stdio.send)
          .compile
          .drain
    }
  }

  private def runServerMode(config: AppMode.ServerMode): IO[Unit] = {
    // Will be implemented in Phase 4
    IO(scribe.error("Server mode not yet implemented"))
  }
}
