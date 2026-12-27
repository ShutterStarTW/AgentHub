package com.shutterstar.agenthub.usage.cleanup

import com.intellij.openapi.application.PathManager
import com.shutterstar.agenthub.AgentDetector
import com.shutterstar.agenthub.AgentRuntime
import com.shutterstar.agenthub.AgentSettingsState
import com.shutterstar.agenthub.environment.discovery.EnvHomeDirectorySupport
import com.shutterstar.agenthub.projects.persistence.ProjectIndexService

/**
 * Removes, once per IDE after the update, the empty sessions earlier versions left in Kiro's history. Only native
 * Windows ever ran the probe. Kiro deletes them itself, so a session that is in use is refused and tried again
 * on the next start.
 */
object KiroProbeCleanup {
    fun runOnStartup() {
        val settings = AgentSettingsState.getInstance()
        if (settings.kiroProbeCleanupDone || !AgentRuntime.isWindowsRuntime()) return
        val kiroDirectory = EnvHomeDirectorySupport.resolve("KIRO_HOME", ".kiro")
        val directories = listOfNotNull(
            System.getenv("SystemRoot")?.let { "$it\\System32" },
            PathManager.getBinPath(),
        )
        val sessions = KiroProbeSessions.find(kiroDirectory, directories)
        sessions.forEach { AgentDetector.shellOutputAnyExit("kiro-cli chat --delete-session $it", timeoutSeconds = 30) }
        val remaining = KiroProbeSessions.find(kiroDirectory, directories)
        if (remaining.isEmpty()) settings.markKiroProbeCleanupDone()
        if (remaining.size < sessions.size) ProjectIndexService.getInstance().refreshInBackground()
    }
}
