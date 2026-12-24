package com.shutterstar.agenthub.environment.skills.discovery

import com.shutterstar.agenthub.environment.discovery.QwenExtensions
import com.shutterstar.agenthub.environment.skills.model.SkillScope
import com.shutterstar.agenthub.environment.discovery.AgentSettingsReader
import com.shutterstar.agenthub.environment.discovery.EnvHomeDirectorySupport
import java.nio.file.Path
import com.shutterstar.agenthub.AgentRuntime

class QwenSkillProvider(
    private val homeDirectory: Path = AgentRuntime.userHome(),
) : DirectorySkillProvider(
    agentId = "qwen",
    userHome = homeDirectory,
    relativeSkillDirectory = Path.of(".qwen", "skills"),
    shared = false,
    globalSkillDirectory = EnvHomeDirectorySupport.resolveGuarded("QWEN_HOME", homeDirectory, ".qwen").resolve("skills"),
) {
    private val qwenDirectory = EnvHomeDirectorySupport.resolveGuarded("QWEN_HOME", homeDirectory, ".qwen")

    // The user setting `skills.directories` adds personal skill folders.
    override fun discoverGlobal(): List<SkillSourceRecord> {
        val scanner = SkillDirectoryScanner()
        val extra = AgentSettingsReader.strings(qwenDirectory.resolve("settings.json"), "skills", "directories")
            .mapNotNull { AgentSettingsReader.directory(it, homeDirectory) }
            .flatMap { scanner.discover(it, agentId, SkillScope.GLOBAL, shared = false, projectName = null) }
        val extensions = QwenExtensions.directories(qwenDirectory).flatMap {
            scanner.discover(it.resolve("skills"), agentId, SkillScope.GLOBAL, shared = false, projectName = null)
        }
        return (super.discoverGlobal() + extra + extensions).distinctBy { it.path }
    }
}
