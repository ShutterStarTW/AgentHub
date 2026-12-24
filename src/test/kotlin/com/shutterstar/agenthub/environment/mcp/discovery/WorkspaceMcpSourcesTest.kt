package com.shutterstar.agenthub.environment.mcp.discovery

import com.shutterstar.agenthub.environment.config.discovery.VibeConfigProvider
import com.shutterstar.agenthub.environment.skills.discovery.CopilotSkillProvider
import com.shutterstar.agenthub.project
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class WorkspaceMcpSourcesTest {
    @TempDir
    lateinit var temporaryDirectory: Path

    private fun write(relative: String, content: String): Path {
        val file = temporaryDirectory.resolve(relative)
        Files.createDirectories(file.parent)
        return Files.writeString(file, content)
    }

    @Test
    fun `should read Copilot workspace MCP config and skills`() {
        val projectRoot = Files.createDirectories(temporaryDirectory.resolve("project"))
        write("project/.copilot/mcp-config.json", """{"mcpServers":{"workspace":{"command":"node"}}}""")
        write("project/.mcp.json", """{"mcpServers":{"local":{"command":"node"}}}""")
        write("project/.copilot/skills/review/SKILL.md", "---\nname: review\ndescription: Reviews.\n---\n")
        val copilotHome = temporaryDirectory.resolve("home/.copilot")

        val servers = CopilotMcpProvider(copilotHome).discoverProject(project(projectRoot))
        val skills = CopilotSkillProvider(copilotHome).discoverProject(project(projectRoot))

        assertEquals(setOf("local", "workspace"), servers.map { it.name }.toSet())
        assertEquals(listOf("review"), skills.map { it.name })
    }

    @Test
    fun `should read Qwen project mcp json next to its settings`() {
        val projectRoot = Files.createDirectories(temporaryDirectory.resolve("project"))
        write("project/.mcp.json", """{"mcpServers":{"checked-in":{"command":"node"}}}""")
        write("project/.qwen/settings.json", """{"mcpServers":{"settings":{"command":"node"}}}""")

        val servers = QwenMcpProvider(temporaryDirectory.resolve("home")).discoverProject(project(projectRoot))

        assertEquals(setOf("checked-in", "settings"), servers.map { it.name }.toSet())
    }

    @Test
    fun `should merge Vibe config fragments under config toml`() {
        val home = temporaryDirectory.resolve("home")
        fun server(name: String, command: String) = "[[mcp_servers]]\nname = \"$name\"\ntransport = \"stdio\"\ncommand = \"$command\"\n"
        write("home/.vibe/config.toml", server("main", "from-config"))
        write("home/.vibe/config.d/10-a.toml", server("main", "from-fragment") + server("shared", "first"))
        write("home/.vibe/config.d/20-b.toml", server("shared", "second"))
        write("home/.vibe/config.d/.hidden.toml", server("hidden", "no"))

        val servers = VibeMcpProvider(home).discoverGlobal().associateBy { it.name }

        assertEquals(setOf("main", "shared"), servers.keys)
        assertEquals("from-config", servers.getValue("main").command)
        assertEquals("second", servers.getValue("shared").command)
        assertEquals(
            listOf("config.toml", "10-a.toml", "20-b.toml"),
            VibeConfigProvider(home).discoverGlobal().map { Path.of(it.path).fileName.toString() },
        )
    }
}
