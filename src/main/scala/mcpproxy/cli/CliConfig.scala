package mcpproxy.cli

/** Application mode ADT. */
sealed trait AppMode

object AppMode {

  /** Client mode: connect to remote SSE/HTTP server, expose via stdio. */
  case class ClientMode(
      url: String,
      transport: Transport,
      headers: Map[String, String] = Map.empty,
      verifySsl: Option[Boolean] = None
  ) extends AppMode

  /** Server mode: spawn stdio servers, expose via HTTP/SSE. */
  case class ServerMode(
      defaultServer: Option[StdioServerParams],
      namedServers: Map[String, StdioServerParams] = Map.empty,
      serverSettings: McpServerSettings = McpServerSettings()
  ) extends AppMode

  /** HTTP backend mode: spawn an HTTP server process, connect to its endpoint,
    * expose via stdio.
    */
  case class HttpBackendMode(
      backendUrl: String,
      serverParams: StdioServerParams,
      headers: Map[String, String] = Map.empty
  ) extends AppMode
}

enum Transport {
  case SSE, StreamableHTTP
}

case class StdioServerParams(
    command: String,
    args: List[String] = Nil,
    env: Map[String, String] = Map.empty,
    cwd: Option[String] = None
)

case class McpServerSettings(
    host: String = "127.0.0.1",
    port: Int = 0,
    stateless: Boolean = false,
    allowOrigins: Option[List[String]] = None,
    logLevel: String = "INFO"
)
