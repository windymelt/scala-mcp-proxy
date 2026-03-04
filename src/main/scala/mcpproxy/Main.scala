package mcpproxy

import cats.effect.*

object Main extends IOApp.Simple:
  def run: IO[Unit] =
    IO.println("mcp-proxy (Scala Native) v0.1.0")
