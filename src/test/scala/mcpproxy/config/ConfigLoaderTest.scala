package mcpproxy.config

import cats.effect.IO
import munit.CatsEffectSuite
import mcpproxy.cli.StdioServerParams
import java.nio.file.Files

class ConfigLoaderTest extends CatsEffectSuite {

  private def withTempConfigFile(content: String): IO[String] = IO {
    val path = Files.createTempFile("mcp-config-test", ".json")
    Files.writeString(path, content)
    path.toAbsolutePath.toString
  }

  test("Valid config file loads servers correctly") {
    val json = """{
      "mcpServers": {
        "fetch": {
          "command": "uvx",
          "args": ["mcp-server-fetch"],
          "env": {"API_KEY": "secret"}
        },
        "git": {
          "command": "mcp-server-git",
          "args": ["--repo", "/tmp/repo"]
        }
      }
    }"""

    for {
      path    <- withTempConfigFile(json)
      servers <- ConfigLoader.loadFromFile(path)
    } yield {
      assertEquals(servers.size, 2)
      assert(servers.contains("fetch"))
      assert(servers.contains("git"))
      assertEquals(servers("fetch").command, "uvx")
      assertEquals(servers("fetch").args, List("mcp-server-fetch"))
      assertEquals(servers("fetch").env, Map("API_KEY" -> "secret"))
      assertEquals(servers("git").command, "mcp-server-git")
      assertEquals(servers("git").args, List("--repo", "/tmp/repo"))
    }
  }

  test("Disabled servers are skipped") {
    val json = """{
      "mcpServers": {
        "active": {
          "command": "active-cmd"
        },
        "disabled": {
          "command": "disabled-cmd",
          "enabled": false
        }
      }
    }"""

    for {
      path    <- withTempConfigFile(json)
      servers <- ConfigLoader.loadFromFile(path)
    } yield {
      assertEquals(servers.size, 1)
      assert(servers.contains("active"))
      assert(!servers.contains("disabled"))
    }
  }

  test("Empty mcpServers returns empty map") {
    val json = """{"mcpServers": {}}"""

    for {
      path    <- withTempConfigFile(json)
      servers <- ConfigLoader.loadFromFile(path)
    } yield {
      assertEquals(servers, Map.empty[String, StdioServerParams])
    }
  }

  test("Base env is merged with server env") {
    val json = """{
      "mcpServers": {
        "srv": {
          "command": "cmd",
          "env": {"LOCAL": "val1"}
        }
      }
    }"""

    for {
      path    <- withTempConfigFile(json)
      servers <- ConfigLoader.loadFromFile(path, Map("GLOBAL" -> "gval"))
    } yield {
      assertEquals(
        servers("srv").env,
        Map("GLOBAL" -> "gval", "LOCAL" -> "val1")
      )
    }
  }
}
