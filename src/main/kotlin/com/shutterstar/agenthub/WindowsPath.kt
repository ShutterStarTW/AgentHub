package com.shutterstar.agenthub

import java.io.File
import java.util.concurrent.TimeUnit

/**
 * A Windows process keeps the PATH it started with, so a CLI installed while the IDE is running is not found.
 * This adds the entries the registry has gained since; the IDE's own entries stay first. Pure JDK.
 */
object WindowsPath {
    private const val MAX_AGE_MS = 5_000L
    private const val TIMEOUT_SECONDS = 5L

    private val SIMPLE_COMMAND = Regex("[A-Za-z0-9._-]+")
    private val EXECUTABLE_EXTENSIONS = listOf(".exe", ".cmd", ".bat", ".ps1")

    @Volatile
    private var registryPath: String = ""
    private var readAt = 0L

    /** Re-reads the registry when the last read is older than a few seconds. Blocking: not for the EDT. */
    @Synchronized
    fun refresh() {
        if (!OsDetector.isWindows()) return
        val now = System.currentTimeMillis()
        if (now - readAt < MAX_AGE_MS) return
        readRegistryPath()?.let { registryPath = it }
        readAt = now
    }

    /** Gives [builder] the PATH of the last [refresh]; a no-op before the first one. */
    fun applyTo(builder: ProcessBuilder) {
        val registry = registryPath
        if (registry.isEmpty()) return
        builder.environment()["Path"] = merge(System.getenv("PATH").orEmpty(), registry)
    }

    /**
     * PowerShell text to put before [command] in an IDE terminal, which inherits the IDE's stale PATH.
     * Empty when the command needs no help, so other shells are only affected where it would fail anyway.
     */
    fun launchPrefix(
        command: String,
        processPath: String = System.getenv("PATH").orEmpty(),
        registry: String = registryPath,
        exists: (directory: String, file: String) -> Boolean = { directory, file -> File(directory, file).isFile },
    ): String {
        val name = command.substringBefore(' ')
        if (registry.isEmpty() || !SIMPLE_COMMAND.matches(name)) return ""
        fun provides(directory: String) = EXECUTABLE_EXTENSIONS.any { exists(directory, name + it) }
        val current = entries(processPath)
        if (current.any(::provides)) return ""
        // Not by position in the merged list: it drops the duplicates a process PATH usually has.
        val known = current.map(::key).toSet()
        val directory = entries(registry).firstOrNull { key(it) !in known && provides(it) } ?: return ""
        return "\$env:Path += ';${directory.replace("'", "''")}'; "
    }

    internal fun merge(processPath: String, registry: String): String =
        (entries(processPath) + entries(registry))
            .distinctBy(::key)
            .joinToString(";")

    private fun key(directory: String) = directory.trimEnd('\\').lowercase()

    private fun entries(path: String): List<String> = path.split(';').map { it.trim() }.filter { it.isNotEmpty() }

    private fun readRegistryPath(): String? = runCatching {
        val script = "[Console]::OutputEncoding = [Text.Encoding]::UTF8; " +
            "[Environment]::GetEnvironmentVariable('Path','Machine'); " +
            "[Environment]::GetEnvironmentVariable('Path','User')"
        val builder = ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-Command", script)
        builder.environment().remove("PSModulePath")
        val process = builder.redirectError(ProcessBuilder.Redirect.DISCARD).start()
        try {
            // Two PATH values stay far below the pipe buffer, so waiting before reading cannot deadlock.
            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS) || process.exitValue() != 0) return null
            process.inputStream.bufferedReader(Charsets.UTF_8).readLines().joinToString(";").takeIf { it.isNotBlank() }
        } finally {
            process.destroy()
        }
    }.getOrNull()
}
