package com.shutterstar.agenthub.environment.discovery

import java.nio.file.Files
import java.nio.file.Path

/** Installed Qwen Code extensions: `<QWEN_HOME>/extensions/<name>/`, each with a `qwen-extension.json` and `skills/`. */
internal object QwenExtensions {
    const val MANIFEST = "qwen-extension.json"

    fun directories(qwenDirectory: Path): List<Path> = runCatching {
        Files.newDirectoryStream(qwenDirectory.resolve("extensions")).use { entries ->
            entries.filter { Files.isRegularFile(it.resolve(MANIFEST)) }.sorted()
        }
    }.getOrDefault(emptyList())
}
