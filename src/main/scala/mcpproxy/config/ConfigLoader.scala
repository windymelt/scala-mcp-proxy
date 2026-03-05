package mcpproxy.config

import cats.effect.IO
import _root_.io.circe.*
import _root_.io.circe.parser.*
import mcpproxy.cli.StdioServerParams

/** JSON config file loader.
  *
  * Supports the same format as the Python mcp-proxy:
  * {{{
  * {
  *   "mcpServers": {
  *     "server_name": {
  *       "command": "uvx",
  *       "args": ["mcp-server-fetch"],
  *       "enabled": true,
  *       "env": {"KEY": "VALUE"}
  *     }
  *   }
  * }
  * }}}
  */
object ConfigLoader {

  def loadFromFile(
      path: String,
      baseEnv: Map[String, String] = Map.empty
  ): IO[Map[String, StdioServerParams]] = {
    for {
      content <- IO.blocking(scala.io.Source.fromFile(path).mkString)
      json    <- IO.fromEither(
        parse(content).left.map(e =>
          new RuntimeException(s"Invalid JSON in config file: ${e.getMessage}")
        )
      )
      servers <- IO.fromEither(extractServers(json, baseEnv))
    } yield servers
  }

  private def extractServers(
      json: Json,
      baseEnv: Map[String, String]
  ): Either[Throwable, Map[String, StdioServerParams]] = {
    val cursor = json.hcursor.downField("mcpServers")
    cursor
      .as[Map[String, Json]]
      .left
      .map(e =>
        new RuntimeException(
          s"Missing or invalid 'mcpServers' field: ${e.getMessage}"
        )
      )
      .map { serversMap =>
        serversMap.flatMap { case (name, serverJson) =>
          val c       = serverJson.hcursor
          val enabled = c.downField("enabled").as[Boolean].getOrElse(true)
          if (!enabled) {
            None
          } else {
            val command = c.downField("command").as[String].toOption
            command.map { cmd =>
              val args = c.downField("args").as[List[String]].getOrElse(Nil)
              val env  =
                c.downField("env").as[Map[String, String]].getOrElse(Map.empty)
              name -> StdioServerParams(
                command = cmd,
                args = args,
                env = baseEnv ++ env
              )
            }
          }
        }
      }
  }
}
