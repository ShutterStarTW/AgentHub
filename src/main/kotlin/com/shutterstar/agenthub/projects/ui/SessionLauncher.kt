package com.shutterstar.agenthub.projects.ui

import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.shutterstar.agenthub.AgentDetector
import com.shutterstar.agenthub.AgentSettingsState
import com.shutterstar.agenthub.DetectionResultsWatcher
import com.shutterstar.agenthub.TerminalCommandRunner
import com.shutterstar.agenthub.projects.launch.NativeImportCommands
import com.shutterstar.agenthub.projects.launch.NativeResumeCommands
import com.shutterstar.agenthub.projects.launch.ResumeTabTitle
import com.shutterstar.agenthub.projects.launch.RunningSessionProbe
import com.shutterstar.agenthub.projects.model.AgentSession
import java.nio.file.Files
import java.nio.file.Path

/**
 * Starts and opens sessions from the tool window: native resume in a terminal, opening one agent's session in another
 * agent, and the transcript file actions. [isDisposed] is the owning panel's flag, checked before anything touches the UI
 * from a background thread.
 */
internal class SessionLauncher(
    private val project: Project,
    private val isDisposed: () -> Boolean,
) {
    /**
     * Native resume: reopen [session] with its own agent in a new IDE
     * terminal, in the session's project directory. The transcript file is re-checked first so a
     * session whose store was cleaned up since the last index refresh does not start a bare agent.
     */
    fun resume(session: AgentSession) {
        if (NativeResumeCommands.command(session.agentId, session.nativeResumeId) == null) return
        val settings = AgentSettingsState.getInstance()
        val snapshot = settings.executionSnapshot()
        ApplicationManager.getApplication().executeOnPooledThread {
            val transcriptMissing = session.sourcePath
                ?.let { path -> runCatching { !Files.exists(Path.of(path)) }.getOrDefault(true) }
                ?: false
            // Blocking `--help` probe of the installed CLI — decides which optional flags to pass.
            val command = NativeResumeCommands.command(session.agentId, session.nativeResumeId) { AgentDetector.shellOutput(it, executionSettings = snapshot.settings) }
                ?: return@executeOnPooledThread
            val versionMismatch = NativeResumeCommands.versionMismatch(session.agentId, session.sourcePath) {
                AgentDetector.shellOutput("grok --version", executionSettings = snapshot.settings)
            }
            val workingDirectory = com.shutterstar.agenthub.projects.launch.SessionLaunchDirectory.resolve(session.projectPath)
            val holder = session.nativeResumeId?.let { RunningSessionProbe.find(session.agentId, it) }
            ApplicationManager.getApplication().invokeLater({
                if (isDisposed() || project.isDisposed) return@invokeLater
                if (!settings.isExecutionCurrent(snapshot)) return@invokeLater
                if (transcriptMissing) {
                    DetectionResultsWatcher.showNotification(
                        project,
                        "Resume session",
                        "The session file is no longer available. Refresh the project index.",
                        NotificationType.WARNING,
                    )
                    return@invokeLater
                }
                if (versionMismatch != null) {
                    DetectionResultsWatcher.showNotification(project, "Resume session", versionMismatch, NotificationType.WARNING)
                    return@invokeLater
                }
                if (workingDirectory == null) {
                    DetectionResultsWatcher.showNotification(
                        project, "Resume session",
                        "The session project directory is unavailable. Refresh the project index; the agent was not started.",
                        NotificationType.WARNING,
                    )
                    return@invokeLater
                }
                val agentName = AgentHubUiComponents.displayName(session.agentId)
                if (holder != null) {
                    val openAnyway = Messages.showYesNoDialog(
                        project,
                        "This $agentName session is already open in a running process (PID ${holder.pid}). " +
                            "Opening it twice can conflict or be refused by the agent.",
                        "Resume session",
                        "Open Anyway",
                        "Cancel",
                        Messages.getWarningIcon(),
                    ) == Messages.YES
                    if (!openAnyway) return@invokeLater
                }
                val label = ResumeTabTitle.label(session.title ?: session.firstMessage, session.id)
                TerminalCommandRunner.run(project, "🤖 $agentName · $label", command, workingDirectory)
            }, ModalityState.any())
        }
    }

    /**
     * Cross-agent open: starts [targetAgentId]'s own importer for [session] (see [NativeImportCommands])
     * in the session's project directory. AgentHub only launches the command; the target agent reads
     * the source transcript and writes its own session store.
     */
    fun openIn(session: AgentSession, targetAgentId: String) {
        val command = NativeImportCommands.command(session.agentId, targetAgentId, session.nativeResumeId) ?: return
        ApplicationManager.getApplication().executeOnPooledThread {
            val transcriptMissing = session.sourcePath
                ?.let { path -> runCatching { !Files.exists(Path.of(path)) }.getOrDefault(true) }
                ?: true
            val workingDirectory = com.shutterstar.agenthub.projects.launch.SessionLaunchDirectory.resolve(session.projectPath)
            ApplicationManager.getApplication().invokeLater({
                if (isDisposed() || project.isDisposed) return@invokeLater
                val warning = when {
                    transcriptMissing -> "The session file is no longer available. Refresh the project index."
                    workingDirectory == null -> "The session project directory is unavailable. Refresh the project index; the agent was not started."
                    else -> null
                }
                if (warning != null) {
                    DetectionResultsWatcher.showNotification(project, "Open session in another agent", warning, NotificationType.WARNING)
                    return@invokeLater
                }
                val label = ResumeTabTitle.label(session.title ?: session.firstMessage, session.id)
                TerminalCommandRunner.run(project, "🤖 ${AgentHubUiComponents.displayName(targetAgentId)} · $label", command, workingDirectory!!)
            }, ModalityState.any())
        }
    }

    fun openTranscript(session: AgentSession) = AgentHubFileActions.open(
        project,
        session.sourcePath,
        "Open transcript",
        "The session file is no longer available. Refresh the project index.",
    ) { isDisposed() }

    fun revealTranscript(session: AgentSession) = AgentHubFileActions.reveal(
        project,
        session.sourcePath,
        "Reveal transcript",
        "The session file is no longer available. Refresh the project index.",
    ) { isDisposed() }
}
