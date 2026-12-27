package com.shutterstar.agenthub.usage.cleanup

import com.shutterstar.agenthub.projects.discovery.LocalSessionSupport
import com.shutterstar.agenthub.projects.discovery.MetadataJsonParser
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * Empty sessions older AgentHub versions left in Kiro's history (`chat --no-interactive "/usage"` saves one on
 * every run, in the working directory of the IDE process). Pure JDK so it can be tested without the IDE.
 */
internal object KiroProbeSessions {
    private const val MAX_FILES = 50_000
    private const val MAX_JSON_CHARACTERS = 256 * 1024
    private val SESSION_ID = Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")

    /** Ids of the sessions under [kiroDirectory] that are empty and were started in one of [ideDirectories]. */
    fun find(kiroDirectory: Path, ideDirectories: List<String>): List<String> {
        val sessions = kiroDirectory.resolve("sessions").resolve("cli")
        if (!Files.isDirectory(sessions, LinkOption.NOFOLLOW_LINKS)) return emptyList()
        val directories = ideDirectories.map(::normalized).toSet()
        return Files.list(sessions).use { files ->
            files.limit(MAX_FILES.toLong())
                .filter { it.fileName.toString().endsWith(".json") }
                .filter { runCatching { isProbe(it, directories) }.getOrDefault(false) }
                .map { it.fileName.toString().removeSuffix(".json") }
                .filter(SESSION_ID::matches)
                .sorted()
                .toList()
        }
    }

    private fun isProbe(sessionFile: Path, directories: Set<String>): Boolean {
        if (!Files.isRegularFile(sessionFile, LinkOption.NOFOLLOW_LINKS)) return false
        val json = LocalSessionSupport.readBoundedText(sessionFile, MAX_JSON_CHARACTERS) ?: return false
        val fields = MetadataJsonParser.topLevelStringFields(json, setOf("cwd", "title", "session_created_reason"))
        val cwd = fields["cwd"] ?: return false
        if (normalized(cwd) !in directories || fields["session_created_reason"] != "subagent") return false
        if (!fields["title"].isNullOrBlank()) return false
        val transcript = sessionFile.resolveSibling(sessionFile.fileName.toString().removeSuffix(".json") + ".jsonl")
        return Files.isRegularFile(transcript, LinkOption.NOFOLLOW_LINKS) && Files.size(transcript) == 0L
    }

    private fun normalized(path: String): String = path.replace('\\', '/').trimEnd('/').lowercase()
}
