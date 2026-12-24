package com.shutterstar.agenthub.environment.skills.discovery

import com.shutterstar.agenthub.environment.discovery.OmpHomeSupport
import com.shutterstar.agenthub.environment.discovery.ClaudePlugins
import com.shutterstar.agenthub.AgentRuntime
import com.shutterstar.agenthub.environment.discovery.AgentSettingsReader
import com.shutterstar.agenthub.environment.discovery.EnvHomeDirectorySupport
import com.shutterstar.agenthub.environment.discovery.HermesHomeSupport
import com.shutterstar.agenthub.environment.discovery.VibeConfigFragments
import com.shutterstar.agenthub.environment.mcp.discovery.CodexMcpConfigParser
import com.shutterstar.agenthub.environment.mcp.discovery.JsonObject
import com.shutterstar.agenthub.environment.mcp.discovery.JsonString
import com.shutterstar.agenthub.environment.mcp.discovery.McpConfigFileReader
import java.nio.file.Path
import java.util.Locale

/** Whether an agent's own settings switch a skill off. The skill stays listed; it is only marked. */
fun interface SkillDisablement {
    fun isDisabled(name: String, path: String): Boolean
}

/**
 * The per-agent "disabled skill" settings: Claude Code `skillOverrides`, Codex and Kimi `[[skills.config]]`,
 * Copilot `disabledSkills`, Grok `[skills] disabled`, Hermes `skills.disabled`, Qwen `skills.disabled` /
 * `defaultDisabled` and Mistral Vibe `disabled_skills` / `enabled_skills`. Read-only; a missing or malformed
 * settings file disables nothing.
 */
class SkillDisableRules(
    private val userHome: () -> Path = { AgentRuntime.userHome() },
) {
    fun forAgent(agentId: String, projectRoot: Path?): SkillDisablement? = runCatching {
        when (agentId) {
            "claude" -> claude(projectRoot)
            "cline" -> frontmatter()
            "codex" -> skillTables(directory("CODEX_HOME", ".codex").resolve(CONFIG_TOML))
            "copilot" -> copilot(projectRoot)
            "grok" -> grok(projectRoot)
            "hermes" -> hermes()
            "omp" -> omp(projectRoot)
            "kimi" -> skillTables(directory("KIMI_CODE_HOME", ".kimi-code").resolve(CONFIG_TOML))
            "qwen" -> qwen(projectRoot)
            "vibe" -> vibe(projectRoot)
            else -> null
        }
    }.getOrNull()

    private fun directory(variable: String, fallback: String): Path =
        EnvHomeDirectorySupport.resolveGuarded(variable, userHome(), fallback)

    private fun claude(projectRoot: Path?): SkillDisablement? {
        val files = listOf(directory("CLAUDE_CONFIG_DIR", ".claude").resolve("settings.json")) +
            projectFiles(projectRoot, ".claude/settings.json", ".claude/settings.local.json")
        val overrides = linkedMapOf<String, String>()
        files.forEach { file ->
            (AgentSettingsReader.value(file, "skillOverrides") as? JsonObject)?.fields?.forEach { (name, value) ->
                (value as? JsonString)?.let { overrides[key(name)] = it.value }
            }
        }
        val byOverride = byName(overrides.filterValues { it == "off" }.keys)
        val plugins = ClaudePlugins.installed(userHome(), projectRoot).filterNot { it.enabled }.map { pathKey(it.directory.toString()) }
        if (plugins.isEmpty()) return byOverride
        return SkillDisablement { name, path ->
            byOverride?.isDisabled(name, path) == true || plugins.any { pathKey(path).startsWith("$it/") }
        }
    }

    /** Cline switches a skill off in its own frontmatter: `disabled: true`. */
    private fun frontmatter() = SkillDisablement { _, path ->
        val lines = McpConfigFileReader.read(Path.of(path, "SKILL.md"))?.lineSequence()?.map(String::trimEnd)?.toList()
        lines?.firstOrNull() == "---" &&
            lines.drop(1).takeWhile { it != "---" }.any { it == "disabled: true" }
    }

    /** `skills.ignoredSkills` (globs) and `disabledExtensions: [skill:<name>]` of `config.yml`. */
    private fun omp(projectRoot: Path?): SkillDisablement? {
        val files = listOf("config.yml", "config.yaml").map(OmpHomeSupport.agentDirectory(userHome())::resolve) +
            projectFiles(projectRoot, ".omp/config.yml")
        val contents = files.mapNotNull(McpConfigFileReader::read)
        val ignored = contents.flatMap { yamlList(it, "skills", "ignoredSkills") }
        val extensions = contents.flatMap { yamlList(it, null, "disabledExtensions") }
            .filter { it.startsWith("skill:") }
            .map { key(it.removePrefix("skill:")) }
        if (ignored.isEmpty() && extensions.isEmpty()) return null
        return SkillDisablement { name, _ -> key(name) in extensions || ignored.any { matches(name, it) } }
    }

    private fun copilot(projectRoot: Path?): SkillDisablement? {
        val files = listOf(directory("COPILOT_HOME", ".copilot").resolve("settings.json")) +
            projectFiles(projectRoot, ".github/copilot/settings.json", ".github/copilot/settings.local.json")
        return byName(files.flatMap { AgentSettingsReader.strings(it, "disabledSkills") }.map(::key))
    }

    private fun qwen(projectRoot: Path?): SkillDisablement? {
        val files = listOf(directory("QWEN_HOME", ".qwen").resolve("settings.json")) +
            projectFiles(projectRoot, ".qwen/settings.json")
        fun list(name: String) = files.flatMap { AgentSettingsReader.strings(it, "skills", name) }.map(::key).toSet()
        return byName(list("disabled") + (list("defaultDisabled") - list("enabled")))
    }

    private fun grok(projectRoot: Path?): SkillDisablement? {
        val files = listOf(directory("GROK_HOME", ".grok").resolve(CONFIG_TOML)) + projectFiles(projectRoot, ".grok/config.toml")
        return byName(files.flatMap { tomlArray(it, listOf("skills", "disabled")) }.map(::key))
    }

    /** `[[skills.config]]` entries select by `name` or `path`; the last matching one wins. */
    private fun skillTables(config: Path): SkillDisablement? {
        val content = McpConfigFileReader.read(config) ?: return null
        val rules = arrayTables(content, "skills.config").mapNotNull { block ->
            val values = CodexMcpConfigParser.parseValues(block)
            fun value(field: String) = values[listOf("skills", "config", field)]
            val name = value("name")?.let(CodexMcpConfigParser::parseString)
            val path = value("path")?.let(CodexMcpConfigParser::parseString)
            val enabled = value("enabled")?.trim() != "false"
            if (name == null && path == null) null else Triple(name?.let(::key), path?.let(::pathKey), enabled)
        }
        if (rules.isEmpty()) return null
        return SkillDisablement { name, path ->
            val paths = setOf(pathKey(path), pathKey("$path/SKILL.md"))
            rules.lastOrNull { (ruleName, rulePath, _) -> ruleName == key(name) || rulePath in paths }?.third == false
        }
    }

    private fun vibe(projectRoot: Path?): SkillDisablement? {
        val vibeHome = directory("VIBE_HOME", ".vibe")
        // A trusted project's config.toml replaces the user's one; the fragments apply either way.
        val project = projectFiles(projectRoot, ".vibe/config.toml").filter { McpConfigFileReader.read(it) != null }
        val files = VibeConfigFragments.list(vibeHome) + project.ifEmpty { listOf(vibeHome.resolve(CONFIG_TOML)) }
        val enabled = files.flatMap { tomlArray(it, listOf("enabled_skills")) }
        val disabled = files.flatMap { tomlArray(it, listOf("disabled_skills")) }
        if (enabled.isEmpty() && disabled.isEmpty()) return null
        return SkillDisablement { name, _ ->
            if (enabled.isNotEmpty()) enabled.none { matches(name, it) } else disabled.any { matches(name, it) }
        }
    }

    /** `skills:` / `disabled:` of `config.yaml`, as a block or an inline list. */
    private fun hermes(): SkillDisablement? {
        val content = McpConfigFileReader.read(HermesHomeSupport.activeDirectory(userHome()).resolve("config.yaml")) ?: return null
        return byName(yamlList(content, "skills", "disabled").map(::key))
    }

    /** A block or inline list at `key:`, either top-level or one level below `parent:`. */
    private fun yamlList(content: String, parent: String?, key: String): List<String> {
        var lines = content.lineSequence().map(String::trimEnd).toList()
        if (parent != null) {
            lines = lines.dropWhile { it != "$parent:" }.drop(1)
                .takeWhile { it.isEmpty() || it.first() == ' ' || it.first() == '#' }
        }
        val start = lines.indexOfFirst { (if (parent == null) it else it.trimStart()).startsWith("$key:") }
        if (start < 0) return emptyList()
        val inline = lines[start].substringAfter("$key:").trim()
        val items = if (inline.startsWith("[")) {
            inline.removePrefix("[").substringBefore("]").split(',')
        } else {
            lines.drop(start + 1).map(String::trim).takeWhile { it.startsWith("- ") }.map { it.removePrefix("- ") }
        }
        return items.map { it.trim().trim('"', '\'') }.filter(String::isNotEmpty)
    }

    private fun projectFiles(projectRoot: Path?, vararg relative: String): List<Path> =
        if (projectRoot == null) emptyList() else relative.map(projectRoot::resolve)

    private fun byName(names: Collection<String>): SkillDisablement? {
        val disabled = names.filterTo(hashSetOf(), String::isNotEmpty)
        return if (disabled.isEmpty()) null else SkillDisablement { name, _ -> key(name) in disabled }
    }

    private fun tomlArray(file: Path, keyPath: List<String>): List<String> {
        val content = McpConfigFileReader.read(file) ?: return emptyList()
        return runCatching { CodexMcpConfigParser.parseValues(content)[keyPath]?.let(CodexMcpConfigParser::parseStringArray) }
            .getOrNull()
            .orEmpty()
    }

    /** Each `[[name]]` table of a TOML document, header included. */
    private fun arrayTables(content: String, name: String): List<String> {
        val blocks = mutableListOf<StringBuilder>()
        var current: StringBuilder? = null
        content.lineSequence().forEach { line ->
            val header = line.substringBefore('#').trim()
            if (header.startsWith("[") && header.endsWith("]")) {
                current = if (header == "[[$name]]") StringBuilder().also(blocks::add) else null
            }
            current?.append(line)?.append('\n')
        }
        return blocks.map(StringBuilder::toString)
    }

    /** Vibe's `name_matches`: a case-insensitive glob, or a regular expression prefixed with `re:`. */
    private fun matches(name: String, pattern: String): Boolean {
        val trimmed = pattern.trim()
        if (trimmed.startsWith("re:")) {
            return runCatching { Regex(trimmed.removePrefix("re:"), RegexOption.IGNORE_CASE).matches(name) }.getOrDefault(false)
        }
        val regex = trimmed.map { character ->
            when (character) {
                '*' -> ".*"
                '?' -> "."
                else -> Regex.escape(character.toString())
            }
        }.joinToString("")
        return Regex(regex, RegexOption.IGNORE_CASE).matches(name)
    }

    private fun key(name: String): String = name.trim().lowercase(Locale.ROOT)

    private fun pathKey(path: String): String = path.replace('\\', '/').trimEnd('/').lowercase(Locale.ROOT)

    private companion object {
        const val CONFIG_TOML = "config.toml"
    }
}
