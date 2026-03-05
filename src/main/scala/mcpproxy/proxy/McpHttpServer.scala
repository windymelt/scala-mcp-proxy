package mcpproxy.proxy

import cats.effect.*
import cats.implicits.*
import com.comcast.ip4s.*
import fs2.*
import org.http4s.*
import org.http4s.dsl.io.*
import org.http4s.ember.server.EmberServerBuilder
import org.http4s.server.Router
import org.http4s.server.middleware.CORS
import org.typelevel.ci.CIString
import _root_.io.circe.syntax.*
import _root_.io.circe.Json
import mcpproxy.cli.*
import mcpproxy.process.ProcessSpawner
import mcpproxy.transport.*
import scala.concurrent.duration.DurationInt

/** HTTP server that exposes stdio MCP servers via SSE and Streamable HTTP. */
object McpHttpServer {

  /** Run the server mode: spawn stdio processes and expose via HTTP. */
  def run(config: AppMode.ServerMode): IO[Unit] = {
    val serverResource = for {
      // Build routes for default server (if any)
      defaultRoutes <- config.defaultServer.traverse { params =>
        buildServerRoutes(params, "")
      }

      // Build routes for named servers
      namedRoutes <- config.namedServers.toList.traverse {
        case (name, params) =>
          buildServerRoutes(params, s"/servers/$name").map(name -> _)
      }

      // Status endpoint
      statusRoute = HttpRoutes.of[IO] {
        case GET -> Root / "status" => {
          val serverNames = config.defaultServer.map(_ => "default").toList ++
            config.namedServers.keys.toList
          Ok(
            Json
              .obj(
                "status"  := "running",
                "servers" := serverNames
              )
              .noSpaces
          ).map(
            _.withContentType(
              headers.`Content-Type`(MediaType.application.json)
            )
          )
        }
      }

      // Combine all routes
      allRoutes = {
        val base        = statusRoute
        val withDefault = defaultRoutes.fold(base) { routes =>
          base <+> routes
        }
        namedRoutes.foldLeft(withDefault) { case (acc, (name, routes)) =>
          acc <+> Router(s"/servers/$name" -> routes)
        }
      }

      // Resolve host and port
      host <- Resource.eval(
        IO.fromOption(Host.fromString(config.serverSettings.host))(
          new RuntimeException(s"Invalid host: ${config.serverSettings.host}")
        )
      )
      port <- Resource.eval(
        IO.fromOption(Port.fromInt(config.serverSettings.port))(
          new RuntimeException(s"Invalid port: ${config.serverSettings.port}")
        )
      )

      // Apply CORS if configured
      finalApp = config.serverSettings.allowOrigins match {
        case Some(_) =>
          CORS.policy.withAllowOriginAll(allRoutes.orNotFound)
        case None =>
          allRoutes.orNotFound
      }

      // Build and start the Ember server
      server <- EmberServerBuilder
        .default[IO]
        .withHost(host)
        .withPort(port)
        .withHttpApp(finalApp)
        .withIdleTimeout(600.seconds)
        .build
    } yield server

    serverResource.use { server =>
      val addr = server.address
      IO(
        scribe.info(
          s"MCP proxy server listening on http://${addr.host}:${addr.port}"
        )
      ) *>
        IO(
          scribe.info(s"SSE endpoint: http://${addr.host}:${addr.port}/sse")
        ) *>
        IO.never
    }
  }

  /** Build SSE + Streamable HTTP routes for a single stdio server. */
  private def buildServerRoutes(
      params: StdioServerParams,
      basePath: String
  ): Resource[IO, HttpRoutes[IO]] = {
    for {
      // Spawn the stdio process
      _         <- Resource.eval(IO(scribe.debug("Spawning stdio process")))
      transport <- ProcessSpawner.spawn(params)
      _         <- Resource.eval(
        IO(scribe.debug("Process spawned, creating proxy handler"))
      )
      handler <- ProxyServer.create(transport)
      _       <- Resource.eval(
        IO(scribe.debug("Proxy handler created, setting up routes"))
      )
      // Create SSE server routes
      sseRoutes <- SseServerTransport.create(basePath)
      // Start a fiber that connects SSE sessions to the proxy
      _ <- cats.effect.std.Supervisor[IO].flatMap { supervisor =>
        Resource.eval(
          supervisor.supervise(
            handleSseSessions(sseRoutes, handler)
          )
        )
      }
    } yield {
      val streamableRoutes = StreamableHttpServerTransport.routes(handler)
      sseRoutes.routes <+> streamableRoutes
    }
  }

  /** Background loop: check for new SSE sessions and handle their messages. */
  private def handleSseSessions(
      sseRoutes: SseServerRoutes,
      handler: ProxyHandler
  ): IO[Unit] = {
    // Poll for new sessions and handle their messages
    def loop(knownSessions: Set[String]): IO[Unit] = {
      for {
        currentSessions <- sseRoutes.sessionIds
        newSessions = currentSessions -- knownSessions
        _ <- newSessions.toList.traverse_ { sessionId =>
          sseRoutes.transportFor(sessionId).flatMap {
            case Some(transport) =>
              // Handle messages from this session in a new fiber
              transport.incoming
                .evalMap(handler.handle)
                .collect { case Some(response) => response }
                .evalMap(transport.send)
                .compile
                .drain
                .start
                .void
            case None => IO.unit
          }
        }
        _ <- IO.sleep(100.millis)
        _ <- loop(currentSessions)
      } yield ()
    }
    loop(Set.empty)
  }
}
