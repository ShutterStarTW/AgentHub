package com.shutterstar.agenthub.environment.discovery

import java.nio.file.Files
import java.nio.file.Path

/** The `.toml` files of `<vibe home>/config.d`, in the file-name order Vibe merges them. */
internal object VibeConfigFragments {
    private const val MAX_FRAGMENTS = 64

    fun list(vibeHome: Path): List<Path> = runCatching {
        Files.list(vibeHome.resolve("config.d")).use { entries ->
            entries.iterator().asSequence()
                .filter { path ->
                    val name = path.fileName.toString()
                    name.endsWith(".toml") && !name.startsWith(".") && Files.isRegularFile(path)
                }
                .take(MAX_FRAGMENTS)
                .sortedBy { it.fileName.toString() }
                .toList()
        }
    }.getOrDefault(emptyList())
}
