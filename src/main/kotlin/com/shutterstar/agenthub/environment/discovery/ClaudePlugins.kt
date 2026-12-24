package com.shutterstar.agenthub.environment.discovery

import com.shutterstar.agenthub.AgentRuntime
import com.shutterstar.agenthub.environment.mcp.discovery.JsonArray
import com.shutterstar.agenthub.environment.mcp.discovery.JsonBoolean
import com.shutterstar.agenthub.environment.mcp.discovery.JsonObject
import com.shutterstar.agenthub.environment.mcp.discovery.JsonString
import java.nio.file.Path

/** One install recorded in `plugins/installed_plugins.json`; [projectPath] is set for project-scoped installs. */
internal data class ClaudePlugin(val id: String, val directory: Path, val projectPath: Path?, val enabled: Boolean)

/**
 * Claude Code's installed plugins (docs `plugins/loading`): the install record names each plugin's cache folder,
 * `enabledPlugins` of the settings files switches them on or off. Synced (claude.ai) and managed plugins are not read.
 */
internal object ClaudePlugins {
    fun installed(homeDirectory: Path, projectRoot: Path? = null): List<ClaudePlugin> {
        val claude = EnvHomeDirectorySupport.resolveGuarded("CLAUDE_CONFIG_DIR", homeDirectory, ".claude")
        val plugins = AgentSettingsReader.value(claude.resolve("plugins/installed_plugins.json"), "plugins")
            as? JsonObject ?: return emptyList()
        val settings = listOf(claude.resolve("settings.json")) + listOfNotNull(
            projectRoot?.resolve(".claude/settings.json"),
            projectRoot?.resolve(".claude/settings.local.json"),
        )
        val switches = linkedMapOf<String, Boolean>()
        settings.forEach { file ->
            (AgentSettingsReader.value(file, "enabledPlugins") as? JsonObject)?.fields?.forEach { (id, value) ->
                if (value is JsonBoolean) switches[id] = value.value
            }
        }
        return plugins.fields.flatMap { (id, value) ->
            val installs = (value as? JsonArray)?.values ?: listOf(value)
            installs.filterIsInstance<JsonObject>().mapNotNull { install ->
                fun path(field: String): Path? = (install.fields[field] as? JsonString)?.value
                    ?.let(AgentRuntime::toHostPath)
                    ?.let { runCatching { Path.of(it).takeIf(Path::isAbsolute)?.normalize() }.getOrNull() }
                val directory = path("installPath") ?: return@mapNotNull null
                ClaudePlugin(id, directory, path("projectPath"), switches[id] != false)
            }
        }
    }
}
