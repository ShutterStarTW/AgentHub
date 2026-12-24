package com.shutterstar.agenthub.environment.discovery

import com.shutterstar.agenthub.environment.mcp.discovery.JsonArray
import com.shutterstar.agenthub.environment.mcp.discovery.JsonObject
import com.shutterstar.agenthub.environment.mcp.discovery.JsonString
import com.shutterstar.agenthub.environment.mcp.discovery.JsonValue
import com.shutterstar.agenthub.environment.mcp.discovery.McpConfigFileReader
import com.shutterstar.agenthub.environment.mcp.discovery.SafeJsonParser
import java.nio.file.Path

/** Read-only access to single values of an agent's JSON(C) settings file; a missing or malformed file has none. */
internal object AgentSettingsReader {
    fun value(file: Path, vararg path: String): JsonValue? {
        var current: JsonValue? = McpConfigFileReader.read(file)?.let(SafeJsonParser::parseJsonc)
        path.forEach { field -> current = (current as? JsonObject)?.fields?.get(field) }
        return current
    }

    fun string(file: Path, vararg path: String): String? =
        (value(file, *path) as? JsonString)?.value?.trim()?.takeIf(String::isNotEmpty)

    fun strings(file: Path, vararg path: String): List<String> = when (val found = value(file, *path)) {
        is JsonString -> listOf(found.value)
        is JsonArray -> found.values.mapNotNull { (it as? JsonString)?.value }
        else -> emptyList()
    }.map(String::trim).filter(String::isNotEmpty)

    /** An absolute or `~`-prefixed directory setting; relative paths depend on the CLI's working directory. */
    fun directory(value: String?, homeDirectory: Path): Path? = value?.let {
        runCatching {
            if (it == "~") homeDirectory
            else if (it.startsWith("~/") || it.startsWith("~\\")) homeDirectory.resolve(it.substring(2))
            else Path.of(it).takeIf(Path::isAbsolute)
        }.getOrNull()
    }
}
