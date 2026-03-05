# mcp-proxy (Scala Native)

A proxy that bridges different MCP (Model Context Protocol) server transports.
This is a Scala 3 + Scala Native reimplementation inspired by [mcp-proxy](https://github.com/sparfenyuk/mcp-proxy) (Python).

Compiles to a native binary and runs standalone without a JVM.

## Overview

Sits between MCP clients and MCP servers, transparently converting transports such as stdio, SSE, and Streamable HTTP.
For example, you can expose a stdio-only MCP server over HTTP, or connect to a remote SSE server from a local stdio client.

## Modes

### Client Mode

Connect to a remote MCP server (SSE / Streamable HTTP) and expose it via local stdio.

```bash
# Connect to an SSE server
mcp-proxy http://localhost:8080/sse

# Connect to a Streamable HTTP server
mcp-proxy https://server.example.com/mcp --transport streamablehttp

# With authorization headers
mcp-proxy http://server.example.com/sse --headers Authorization "Bearer TOKEN"
```

### Server Mode

Spawn a local stdio MCP server process and expose it as an HTTP endpoint.

```bash
# Expose a single server
mcp-proxy --port 8080 -- python my-server.py

# Expose multiple named servers
mcp-proxy --port 8080 \
  --named-server fetch "uvx mcp-server-fetch" \
  --named-server weather "python weather-server.py"

# Load from a JSON config file
mcp-proxy --port 8080 --named-server-config servers.json
```

### HTTP Backend Mode

Spawn an external HTTP MCP server process, connect to it, and expose it via local stdio.

```bash
mcp-proxy --http-backend http://localhost:3000 -- node server.js
mcp-proxy --http-backend http://localhost:8000 -- python -m mcp_server_fetch
```

## Options

| Option | Description | Default |
|---|---|---|
| `--host` | Host to bind to | `127.0.0.1` |
| `--port` | Port to bind to (0 for auto-assign) | `0` |
| `--transport` | Transport type (`sse` / `streamablehttp`) | `sse` |
| `-H, --headers` | Custom HTTP headers (key-value pairs) | - |
| `-e, --env` | Environment variables for child processes (key-value pairs) | - |
| `--cwd` | Working directory for child processes | - |
| `--allow-origin` | Allowed CORS origins (can be specified multiple times) | - |
| `--stateless` | Stateless mode | `false` |
| `--named-server` | Named server definition (name command pairs) | - |
| `--named-server-config` | Path to a JSON config file for named servers | - |
| `--http-backend` | URL for HTTP backend mode | - |

## Configuration File

Format for the JSON file specified with `--named-server-config`:

```json
{
  "mcpServers": {
    "fetch": {
      "command": "uvx",
      "args": ["mcp-server-fetch"],
      "enabled": true,
      "env": {
        "API_KEY": "your-api-key"
      }
    },
    "weather": {
      "command": "python",
      "args": ["weather-server.py"],
      "enabled": true
    }
  }
}
```

This format is compatible with the Python version of mcp-proxy.

## Building

### Prerequisites

- sbt
- Scala Native toolchain (clang, LLVM, etc.)

### Commands

```bash
# Compile
sbt compile

# Run tests
sbt test

# Build a native binary
sbt nativeLink

# Run on the JVM (for development)
sbt "run -- http://localhost:8080/sse"
```

The native binary is output to `target/scala-3.3.4/mcp-proxy-out`.

## Tech Stack

- **Scala 3.3.4** / **Scala Native 0.5**
- **cats-effect** -- async runtime
- **fs2** -- stream processing
- **http4s** -- HTTP server and client
- **circe** -- JSON encoding/decoding
- **decline** -- CLI argument parsing

## Relation to the Original Project

This project is a Scala reimplementation inspired by [sparfenyuk/mcp-proxy](https://github.com/sparfenyuk/mcp-proxy) (Python).
The config file format and CLI option design aim for compatibility with the original.

## License

MIT
