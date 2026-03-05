package mcpproxy.cli

import cats.effect.IO

/** Simple CLI argument parser.
  *
  * Determines the mode based on the first positional argument:
  *   - If it starts with http:// or https://, it's client mode
  *   - Otherwise, it's server mode (command to spawn)
  */
object CliParser {

  def parse(args: List[String]): IO[AppMode] = {
    IO.fromEither(parseEither(args)).flatMap {
      case mode: AppMode.ServerMode =>
        // Load named-server-config if specified
        val namedServerConfig = {
          val (flags, _) = partitionArgs(args)
          extractStringFlag(flags, "--named-server-config")
        }
        namedServerConfig match {
          case Some(configPath) =>
            mcpproxy.config.ConfigLoader.loadFromFile(configPath).map {
              configServers =>
                mode.copy(namedServers = mode.namedServers ++ configServers)
            }
          case None => IO.pure(mode)
        }
      case other => IO.pure(other)
    }
  }

  def parseEither(args: List[String]): Either[Throwable, AppMode] = {
    val (flags, positional) = partitionArgs(args)

    val headers = extractHeaders(flags)
    val envVars = extractKeyValuePairs(flags, "-e", "--env")

    // HTTP backend mode takes priority
    extractStringFlag(flags, "--http-backend") match {
      case Some(url) =>
        return positional match {
          case Nil =>
            Left(
              new IllegalArgumentException(
                "HTTP backend mode requires a command to spawn.\n" +
                  "Usage: mcp-proxy --http-backend <url> <command> [args...]"
              )
            )
          case cmd :: rest =>
            Right(
              AppMode.HttpBackendMode(
                backendUrl = url,
                serverParams = StdioServerParams(
                  command = cmd,
                  args = rest,
                  env = envVars
                ),
                headers = headers
              )
            )
        }
      case None => // fall through to existing logic
    }

    val transport = extractTransport(flags)
    val host      = extractStringFlag(flags, "--host").getOrElse("127.0.0.1")
    val port      =
      extractStringFlag(flags, "--port").flatMap(_.toIntOption).getOrElse(0)
    val stateless         = flags.contains("--stateless")
    val allowOrigins      = extractAllValues(flags, "--allow-origin")
    val namedServers      = extractNamedServers(flags)
    val namedServerConfig = extractStringFlag(flags, "--named-server-config")

    positional match {
      case Nil if namedServerConfig.isDefined || namedServers.nonEmpty =>
        // Server mode with only named servers
        Right(
          AppMode.ServerMode(
            defaultServer = None,
            namedServers = namedServers,
            serverSettings = McpServerSettings(
              host = host,
              port = port,
              stateless = stateless,
              allowOrigins =
                if (allowOrigins.isEmpty) None else Some(allowOrigins)
            )
          )
        )
      case Nil =>
        Left(
          new IllegalArgumentException(
            "Usage: mcp-proxy <url-or-command> [args...]\n" +
              "  Client mode: mcp-proxy http://server/sse\n" +
              "  Server mode: mcp-proxy --port=8080 command [args...]\n" +
              "  HTTP backend: mcp-proxy --http-backend <url> <command> [args...]"
          )
        )
      case urlOrCmd :: rest =>
        if (urlOrCmd.startsWith("http://") || urlOrCmd.startsWith("https://")) {
          // Client mode
          Right(
            AppMode.ClientMode(
              url = urlOrCmd,
              transport = transport,
              headers = headers
            )
          )
        } else {
          // Server mode
          Right(
            AppMode.ServerMode(
              defaultServer = Some(
                StdioServerParams(
                  command = urlOrCmd,
                  args = rest,
                  env = envVars
                )
              ),
              namedServers = namedServers,
              serverSettings = McpServerSettings(
                host = host,
                port = port,
                stateless = stateless,
                allowOrigins =
                  if (allowOrigins.isEmpty) None else Some(allowOrigins)
              )
            )
          )
        }
    }
  }

  /** Partition args into flags (starting with -) and positional args.
    * Everything after "--" is positional.
    */
  private def partitionArgs(
      args: List[String]
  ): (List[String], List[String]) = {
    val dashDashIdx = args.indexOf("--")
    if (dashDashIdx >= 0) {
      val (before, after) = args.splitAt(dashDashIdx)
      val (flags, pos)    = before.partition(_.startsWith("-"))
      (flags, pos ++ after.drop(1))
    } else {
      // Flags with values (--flag value) need to be kept together
      val result     = scala.collection.mutable.ListBuffer.empty[String]
      val positional = scala.collection.mutable.ListBuffer.empty[String]
      var i          = 0
      while (i < args.length) {
        val arg = args(i)
        if (arg.startsWith("-")) {
          result += arg
          // Check if next arg is a value for this flag
          if (
            needsValue(arg) && i + 1 < args.length && !args(i + 1).startsWith(
              "-"
            )
          ) {
            i += 1
            result += args(i)
          }
        } else {
          positional += arg
          // Everything after the first positional is also positional
          positional ++= args.drop(i + 1)
          i = args.length // break
        }
        i += 1
      }
      (result.toList, positional.toList)
    }
  }

  private def needsValue(flag: String): Boolean = {
    val valuedFlags = Set(
      "-H",
      "--headers",
      "--transport",
      "--host",
      "--port",
      "-e",
      "--env",
      "--named-server",
      "--named-server-config",
      "--allow-origin",
      "--cwd",
      "--log-level",
      "--http-backend"
    )
    valuedFlags.contains(flag) || flag.startsWith("--") && !flag.contains("=")
  }

  private def extractHeaders(flags: List[String]): Map[String, String] = {
    extractKeyValuePairs(flags, "-H", "--headers")
  }

  private def extractTransport(flags: List[String]): Transport = {
    extractStringFlag(flags, "--transport") match {
      case Some("streamablehttp") => Transport.StreamableHTTP
      case _                      => Transport.SSE
    }
  }

  private def extractStringFlag(
      flags: List[String],
      name: String
  ): Option[String] = {
    val idx = flags.indexOf(name)
    if (idx >= 0 && idx + 1 < flags.length) {
      Some(flags(idx + 1))
    } else {
      // Check for --name=value form
      flags.find(_.startsWith(s"$name=")).map(_.drop(name.length + 1))
    }
  }

  private def extractKeyValuePairs(
      flags: List[String],
      shortFlag: String,
      longFlag: String
  ): Map[String, String] = {
    val pairs = scala.collection.mutable.Map.empty[String, String]
    var i     = 0
    while (i < flags.length) {
      if (
        (flags(i) == shortFlag || flags(i) == longFlag) && i + 2 < flags.length
      ) {
        pairs += (flags(i + 1) -> flags(i + 2))
        i += 3
      } else {
        i += 1
      }
    }
    pairs.toMap
  }

  private def extractAllValues(
      flags: List[String],
      name: String
  ): List[String] = {
    val values = scala.collection.mutable.ListBuffer.empty[String]
    var i      = 0
    while (i < flags.length) {
      if (flags(i) == name && i + 1 < flags.length) {
        values += flags(i + 1)
        i += 2
      } else {
        i += 1
      }
    }
    values.toList
  }

  private def extractNamedServers(
      flags: List[String]
  ): Map[String, StdioServerParams] = {
    val servers = scala.collection.mutable.Map.empty[String, StdioServerParams]
    var i       = 0
    while (i < flags.length) {
      if (flags(i) == "--named-server" && i + 2 < flags.length) {
        val name   = flags(i + 1)
        val cmdStr = flags(i + 2)
        val parts  = cmdStr.split("\\s+").toList
        parts match {
          case cmd :: cmdArgs =>
            servers += (name -> StdioServerParams(
              command = cmd,
              args = cmdArgs
            ))
          case _ => ()
        }
        i += 3
      } else {
        i += 1
      }
    }
    servers.toMap
  }
}
