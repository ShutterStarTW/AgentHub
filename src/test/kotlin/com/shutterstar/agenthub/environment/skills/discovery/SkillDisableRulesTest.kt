package com.shutterstar.agenthub.environment.skills.discovery

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class SkillDisableRulesTest {
    @TempDir
    lateinit var home: Path

    private fun write(relative: String, content: String) {
        val file = home.resolve(relative)
        Files.createDirectories(file.parent)
        Files.writeString(file, content)
    }

    private fun disabled(agentId: String, name: String, path: String = "/skills/$name", project: Path? = null): Boolean =
        SkillDisableRules { home }.forAgent(agentId, project)?.isDisabled(name, path) == true

    @Test
    fun `should read Kimi and Codex skill tables where the last match wins`() {
        write(
            ".kimi-code/config.toml",
            """
            [[skills.config]]
            name = "review"
            enabled = false

            [[skills.config]]
            name = "build"
            enabled = false

            [[skills.config]]
            name = "build"
            enabled = true
            """.trimIndent(),
        )
        write(".codex/config.toml", "[[skills.config]]\npath = \"/skills/deploy/SKILL.md\"\nenabled = false\n")

        assertTrue(disabled("kimi", "review"))
        assertFalse(disabled("kimi", "build"))
        assertTrue(disabled("codex", "deploy"))
        assertFalse(disabled("codex", "review"))
    }

    @Test
    fun `should read the name lists of the JSON, TOML and YAML settings`() {
        write(".claude/settings.json", """{"skillOverrides":{"review":"off","build":"off"}}""")
        write("project/.claude/settings.local.json", """{"skillOverrides":{"build":"on"}}""")
        write(".copilot/settings.json", """{"disabledSkills":["review"]}""")
        write(".qwen/settings.json", """{"skills":{"disabled":["review"],"defaultDisabled":["build","ship"],"enabled":["ship"]}}""")
        write(".grok/config.toml", "[skills]\ndisabled = [\"review\"]\n")
        write(".vibe/config.toml", "disabled_skills = [\"search-*\"]\n")
        write("AppData/Local/hermes/config.yaml", "skills:\n  disabled:\n    - review\n")
        write(".hermes/config.yaml", "skills:\n  disabled: [review]\n")
        val project = home.resolve("project")

        assertTrue(disabled("claude", "review", project = project))
        assertFalse(disabled("claude", "build", project = project))
        assertTrue(disabled("claude", "build"))
        listOf("copilot", "grok", "hermes", "qwen").forEach { assertTrue(disabled(it, "review"), it) }
        assertTrue(disabled("qwen", "build"))
        assertFalse(disabled("qwen", "ship"))
        assertTrue(disabled("vibe", "search-web"))
        assertFalse(disabled("vibe", "review"))
        assertFalse(disabled("cline", "review"))
    }
}
