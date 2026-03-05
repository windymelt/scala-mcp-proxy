package mcpproxy

import cats.effect.*
import cats.implicits.*
import mcpproxy.cli.*
import mcpproxy.proxy.*
import mcpproxy.transport.*
import org.http4s.*
import org.http4s.client.Client
import org.http4s.ember.client.EmberClientBuilder
import fs2.io.process.{ProcessBuilder => Fs2ProcessBuilder}

import scala.concurrent.duration.*

object Main extends IOApp {

  def run(args: List[String]): IO[ExitCode] = {
    CliParser
      .parse(args)
      .flatMap {
        case mode: AppMode.ClientMode      => runClientMode(mode)
        case mode: AppMode.ServerMode      => runServerMode(mode)
        case mode: AppMode.HttpBackendMode => runHttpBackendMode(mode)
      }
      .as(ExitCode.Success)
      .handleErrorWith { err =>
        IO(scribe.error(s"Fatal error: ${err.getMessage}")).as(ExitCode.Error)
      }
  }

  private def runClientMode(config: AppMode.ClientMode): IO[Unit] = {
    val resources = for {
      httpClient      <- EmberClientBuilder.default[IO].build
      remoteTransport <- config.transport match {
        case Transport.SSE =>
          SseClientTransport.connect(config.url, config.headers, httpClient)
        case Transport.StreamableHTTP =>
          StreamableHttpClientTransport.connect(
            config.url,
            config.headers,
            httpClient
          )
      }
      handler        <- ProxyServer.create(remoteTransport)
      stdioTransport <- StdioTransport.make
    } yield (stdioTransport, handler)

    resources.use { case (stdio, handler) =>
      IO(
        scribe.info(
          s"Connected to remote MCP server: ${handler.remoteInfo.serverName}"
        )
      ) *>
        stdio.incoming
          .evalMap(handler.handle)
          .collect { case Some(response) => response }
          .evalMap(stdio.send)
          .compile
          .drain
    }
  }

  private def runServerMode(config: AppMode.ServerMode): IO[Unit] = {
    McpHttpServer.run(config)
  }

  private def spawnBackendProcess(
      params: StdioServerParams
  ): Resource[IO, fs2.io.process.Process[IO]] = {
    val builder = Fs2ProcessBuilder(params.command, params.args*)
      .withExtraEnv(params.env)

    builder.spawn[IO].evalTap { process =>
      // Forward stdout and stderr of the backend process to our stderr
      // (stdout is reserved for MCP protocol over stdio)
      val forwardStdout = process.stdout
        .through(fs2.io.stderr[IO])
        .compile
        .drain
      val forwardStderr = process.stderr
        .through(fs2.io.stderr[IO])
        .compile
        .drain
      (forwardStdout, forwardStderr).parTupled.start.void
    }
  }

  private def waitForBackendReady(
      url: String,
      client: Client[IO],
      process: fs2.io.process.Process[IO]
  ): IO[Unit] = {
    val probeUri = Uri.unsafeFromString(url)
    val probe    = Request[IO](method = Method.GET, uri = probeUri)

    val poll: IO[Unit] = {
      def attempt: IO[Unit] =
        client.status(probe).attempt.flatMap {
          case Right(_) =>
            // Any status (200, 404, 405, etc.) means the server is up
            IO(scribe.info(s"Backend server is ready at $url"))
          case Left(_) =>
            IO.sleep(500.millis) *> attempt
        }
      attempt
    }

    val processExited: IO[Unit] =
      process.exitValue.flatMap { code =>
        IO.raiseError(
          new RuntimeException(
            s"Backend process exited with code $code before becoming ready"
          )
        )
      }

    IO.race(
      poll.timeout(30.seconds),
      processExited
    ).flatMap {
      case Left(_)  => IO.unit // poll succeeded
      case Right(_) => IO.unit // unreachable (processExited always raises)
    }
  }

  private def runHttpBackendMode(config: AppMode.HttpBackendMode): IO[Unit] = {
    val resources = for {
      process    <- spawnBackendProcess(config.serverParams)
      httpClient <- EmberClientBuilder.default[IO].build
      _          <- Resource.eval(
        waitForBackendReady(config.backendUrl, httpClient, process)
      )
      remoteTransport <- StreamableHttpClientTransport.connect(
        config.backendUrl,
        config.headers,
        httpClient
      )
      handler        <- ProxyServer.create(remoteTransport)
      stdioTransport <- StdioTransport.make
    } yield (stdioTransport, handler)

    resources.use { case (stdio, handler) =>
      IO(
        scribe.info(s"HTTP backend connected: ${handler.remoteInfo.serverName}")
      ) *>
        stdio.incoming
          .evalMap(handler.handle)
          .collect { case Some(response) => response }
          .evalMap(stdio.send)
          .compile
          .drain
    }
  }
}
