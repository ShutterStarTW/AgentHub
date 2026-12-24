package com.shutterstar.agenthub.environment.discovery

import com.shutterstar.agenthub.environment.instructions.discovery.CodexInstructionProvider
import com.shutterstar.agenthub.environment.mcp.discovery.ClaudeMcpProvider
import com.shutterstar.agenthub.environment.mcp.discovery.CopilotMcpProvider
import com.shutterstar.agenthub.environment.mcp.discovery.QwenMcpProvider
import com.shutterstar.agenthub.environment.skills.discovery.AntigravitySkillProvider
import com.shutterstar.agenthub.environment.skills.discovery.ClaudeSkillProvider
import com.shutterstar.agenthub.environment.skills.discovery.SkillDisableRules
import com.shutterstar.agenthub.environment.skills.discovery.CopilotSkillProvider
import com.shutterstar.agenthub.environment.skills.discovery.GrokSkillProvider
import com.shutterstar.agenthub.environment.skills.discovery.OpenClawSkillProvider
import com.shutterstar.agenthub.environment.skills.discovery.OpenCodeSkillProvider
import com.shutterstar.agenthub.environment.skills.discovery.QwenSkillProvider
import com.shutterstar.agenthub.projects.model.DiscoveredProject
import com.shutterstar.agenthub.projects.model.ProjectIdentity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ConfiguredSourcesTest {
    @TempDir
    lateinit var home: Path

    private fun write(relative: String, content: String): Path {
        val file = home.resolve(relative)
        Files.createDirectories(file.parent)
        return Files.writeString(file, content)
    }

    private fun skill(directory: String, name: String) =
        write("$directory/$name/SKILL.md", "---\nname: $name\ndescription: d\n---\n")

    private fun project(): DiscoveredProject {
        val root = Files.createDirectories(home.resolve("project"))
        return DiscoveredProject(
            identity = ProjectIdentity("test", null, null, null),
            name = "project",
            path = root.toString(),
            gitRoot = null,
            gitRemote = null,
            currentBranch = null,
            agents = emptyList(),
            lastActivity = null,
        )
    }

    private fun json(path: Path) = path.toString().replace("\\", "/")

    @Test
    fun `should read the configured skill folders of Grok OpenCode Copilot OpenClaw and Qwen`() {
        skill("extra/grok", "from-grok")
        skill("extra/grok/wip", "hidden")
        skill("extra/opencode", "from-opencode")
        skill("extra/copilot", "from-copilot")
        skill("extra/openclaw", "from-openclaw")
        skill(".qwen/extensions/kit/skills", "from-extension")
        write(".qwen/extensions/kit/qwen-extension.json", """{"mcpServers":{"kit":{"command":"kit"}}}""")
        val extra = json(home.resolve("extra"))
        write(".grok/config.toml", "[skills]\npaths = [\"$extra/grok\"]\nignore = [\"$extra/grok/wip\"]\n")
        write(".config/opencode/opencode.json", """{"skills":["$extra/opencode","https://example.com/skills"]}""")
        write(".openclaw/openclaw.json", """{"skills":{"load":{"extraDirs":["$extra/openclaw"]}}}""")

        fun names(records: List<com.shutterstar.agenthub.environment.skills.discovery.SkillSourceRecord>) =
            records.map { it.name }.toSet()

        assertEquals(setOf("from-grok"), names(GrokSkillProvider(home, home.resolve(".grok")).discoverGlobal()))
        assertEquals(setOf("from-opencode"), names(OpenCodeSkillProvider(home).discoverGlobal()))
        assertEquals(
            setOf("from-copilot"),
            names(CopilotSkillProvider(home.resolve(".copilot"), listOf(home.resolve("extra/copilot"))).discoverGlobal()),
        )
        assertEquals(setOf("from-openclaw"), names(OpenClawSkillProvider(home).discoverGlobal()))
        assertEquals(setOf("from-extension"), names(QwenSkillProvider(home).discoverGlobal()))
        assertEquals(listOf("kit"), QwenMcpProvider(home).discoverGlobal().map { it.name })
    }

    @Test
    fun `should mark the MCP servers switched off by name`() {
        val project = project()
        val root = json(Path.of(project.path!!))
        write("project/.mcp.json", """{"mcpServers":{"a":{"command":"a"},"b":{"command":"b"},"c":{"command":"c"}}}""")
        write(".claude.json", """{"projects":{"$root":{"disabledMcpServers":["a"]}}}""")
        write("project/.claude/settings.local.json", """{"disabledMcpjsonServers":["b"]}""")
        write(".copilot/mcp-config.json", """{"mcpServers":{"a":{"command":"a"},"b":{"command":"b"}}}""")
        write(".copilot/settings.json", """{"disabledMcpServers":["b"]}""")

        assertEquals(
            listOf("a" to true, "b" to true, "c" to false),
            ClaudeMcpProvider(home).discoverProject(project).map { it.name to it.disabled },
        )
        assertEquals(
            listOf("a" to false, "b" to true),
            CopilotMcpProvider(home.resolve(".copilot")).discoverGlobal().map { it.name to it.disabled },
        )
    }

    @Test
    fun `should list Claude plugin content and mark a disabled plugin`() {
        val plugin = json(home.resolve("plugins-cache/kit"))
        skill("plugins-cache/kit/skills", "plugged")
        write("plugins-cache/kit/.mcp.json", """{"mcpServers":{"plug":{"command":"p"}}}""")
        write(".claude/plugins/installed_plugins.json", """{"version":2,"plugins":{"kit@m":[{"scope":"user","installPath":"$plugin"}]}}""")
        write(".claude/settings.json", """{"enabledPlugins":{"kit@m":false}}""")

        val records = ClaudeSkillProvider(home).discoverGlobal()
        val servers = ClaudeMcpProvider(home).discoverGlobal()

        assertEquals(listOf("plugged"), records.map { it.name })
        assertEquals(listOf("plug" to true), servers.map { it.name to it.disabled })
        assertEquals(true, SkillDisableRules { home }.forAgent("claude", null)?.isDisabled("plugged", records[0].path))
    }

    @Test
    fun `should keep the newest Antigravity skill version and read the Cline and Oh My Pi switches`() {
        listOf("1.2.0", "1.10.0").forEach { write(".gemini/config/skills/pack/$it/SKILL.md", "---\nname: pack\n---\n") }
        write("off/SKILL.md", "---\nname: off\ndisabled: true\n---\n")
        write(".omp/agent/config.yml", "skills:\n  ignoredSkills:\n    - draft-*\ndisabledExtensions: [skill:old]\n")

        val versions = AntigravitySkillProvider(home).discoverGlobal().map { Path.of(it.path).fileName.toString() }
        val rules = SkillDisableRules { home }

        assertEquals(listOf("1.10.0"), versions)
        assertEquals(true, rules.forAgent("cline", null)?.isDisabled("off", home.resolve("off").toString()))
        val omp = rules.forAgent("omp", null)!!
        assertEquals(listOf(true, true, false), listOf("draft-a", "old", "kept").map { omp.isDisabled(it, it) })
    }

    @Test
    fun `should read the Codex fallback instruction file names`() {
        write(".codex/config.toml", "project_doc_fallback_filenames = [\"TEAM.md\"]\n")
        write("project/TEAM.md", "team")
        write("project/sub/AGENTS.md", "agents")
        write("project/sub/TEAM.md", "shadowed")

        val files = CodexInstructionProvider(home.resolve(".codex")).discoverProject(project())
            .map { Path.of(it.path).let { path -> "${path.parent.fileName}/${path.fileName}" } }

        assertEquals(listOf("sub/AGENTS.md", "project/TEAM.md"), files)
    }
}
