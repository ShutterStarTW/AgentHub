package com.shutterstar.agenthub.environment.discovery

import java.nio.file.Path

/** Cline's home: `CLINE_DIR` moves all of `~/.cline`, `CLINE_DATA_DIR` only its `data` folder. */
object ClineHomeSupport {
    fun directory(homeDirectory: Path): Path = EnvHomeDirectorySupport.resolveGuarded("CLINE_DIR", homeDirectory, ".cline")

    fun dataDirectory(homeDirectory: Path): Path =
        EnvHomeDirectorySupport.configuredDirectoryGuarded("CLINE_DATA_DIR", homeDirectory)
            ?: directory(homeDirectory).resolve("data")
}
