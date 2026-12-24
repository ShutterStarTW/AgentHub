package com.shutterstar.agenthub

import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.project.Project
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object AgentDetector {
    private const val TIMEOUT_MS = 5000L
    private const val VERSION_TIMEOUT_SECONDS = 30L

    private val EXTRA_PATHS = listOf(
        "/opt/homebrew/bin",      // Homebrew on Apple Silicon
        "/usr/local/bin",         // Homebrew on Intel Mac, common Linux
        "/home/linuxbrew/.linuxbrew/bin", // Linuxbrew
        System.getProperty("user.home") + "/.local/bin", // pipx, cargo, etc.
        System.getProperty("user.home") + "/.cargo/bin", // Rust/cargo
        System.getProperty("user.home") + "/bin",        // User binaries
    )

    private val extendedPath: String by lazy {
        val currentPath = System.getenv("PATH") ?: ""
        (EXTRA_PATHS + currentPath.split(":")).joinToString(":")
    }

    fun isCommandAvailable(command: String, executionSettings: WslSupport.Settings = WslSupport.settings): Boolean =
        probeCommand(command, executionSettings) == true

    /**
     * Tri-state probe: `true`/`false` when the shell answered, `null` when the check itself could
     * not run (shell missing, timeout, interruption). Detection uses this so a broken probe is
     * "unknown" rather than a false "not installed" that would hide the agent's data.
     */
    fun probeCommand(
        command: String,
        executionSettings: WslSupport.Settings = WslSupport.settings,
        start: (argv: List<String>, extraEnvironment: Map<String, String>) -> Process = ::startProcess,
    ): Boolean? {
        var started: Process? = null
        return try {
            val extraEnvironment = if (OsDetector.isWindows()) emptyMap() else mapOf("PATH" to extendedPath)
            val process = start(probeArgv(command, executionSettings), extraEnvironment)
            started = process

            val completed = process.waitFor(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            if (!completed) {
                ProcessSupport.destroyTree(process)
                return null
            }

            process.exitValue() == 0
        } catch (_: IOException) {
            null
        } catch (_: InterruptedException) {
            started?.let(ProcessSupport::destroyTree)
            Thread.currentThread().interrupt()
            null
        }
    }

    /** The command line that asks the active shell whether [command] is installed. */
    internal fun probeArgv(command: String, executionSettings: WslSupport.Settings): List<String> = when {
        // nativeCheck, not plain `command -v`: WSL's interop PATH would report every
        // Windows-side binary (/mnt/*) as installed in the distro.
        OsDetector.isWindows() && executionSettings.useWsl -> WslSupport.wrapArgv(WslSupport.nativeCheck(command), executionSettings)
        OsDetector.isWindows() -> listOf("where", command)
        // Use zsh on macOS (default since Catalina), bash elsewhere
        else -> listOf(if (OsDetector.isMac()) "zsh" else "bash", "-lc", "command -v $command")
    }

    private fun startProcess(argv: List<String>, extraEnvironment: Map<String, String>): Process =
        ProcessBuilder(argv).redirectErrorStream(true).apply {
            WindowsPath.refresh()
            WindowsPath.applyTo(this)
            environment().putAll(extraEnvironment)
        }.start()

    /** The agents and companion tools a detection checks in this environment. */
    private fun detectableAgents(executionSettings: WslSupport.Settings): List<CodingAgent> =
        (CodingAgents.all + CompanionTools.all).filterNot {
            OsDetector.isWindows() && !executionSettings.useWsl && it.unsupportedOnWindows
        }

    /** Definitive results only: an agent whose probe could not run is left out (= unknown). */
    fun detectAllAgents(
        executionSettings: WslSupport.Settings = WslSupport.settings,
        probe: (command: String) -> Boolean? = { probeCommand(it, executionSettings) },
    ): Map<String, Boolean> {
        val agents = detectableAgents(executionSettings)
        val pool = Executors.newFixedThreadPool(minOf(agents.size, 16))
        return try {
            agents
                .map { agent -> agent.id to pool.submit(Callable { probe(agent.command) }) }
                .mapNotNull { (id, future) ->
                    val installed = try {
                        future.get()
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        null
                    } catch (_: ExecutionException) {
                        null
                    }
                    installed?.let { id to it }
                }
                .toMap()
        } finally {
            pool.shutdownNow()
        }
    }

    /**
     * Runs a full detection and stores it; `null` when the pass produced nothing usable (the
     * failure is recorded so the tool window can offer a retry — it is never read as "nothing
     * installed").
     */
    fun autoDetectAndConfigure(): Pair<Int, Int>? {
        val settings = AgentSettingsState.getInstance()
        val snapshot = settings.executionSnapshot()
        val results = detectAllAgents(snapshot.settings)
        var applied: Pair<Int, Int>? = null
        settings.applyIfCurrent(snapshot) { applied = applyDetection(results) }
        return applied
    }

    private fun applyDetection(results: Map<String, Boolean>): Pair<Int, Int>? {
        if (results.isEmpty()) {
            AgentSettingsState.getInstance().markDetectionFailed()
            return null
        }
        return DetectionResultsWatcher.applyResults(results)
    }

    // [onDone] runs on the EDT after detection finishes. With [reportInTerminal] the result is also printed in an
    // IDE terminal (the terminal mode of "Detect installed agents").
    fun detectAndNotify(project: Project?, reportInTerminal: Boolean = false, onDone: () -> Unit = {}) {
        val settings = AgentSettingsState.getInstance()
        val snapshot = settings.executionSnapshot()
        ApplicationManager.getApplication().executeOnPooledThread {
            val results = detectAllAgents(snapshot.settings)
            val reportFile = if (reportInTerminal && project != null) {
                writeReportFile(
                    DetectionReportFormatter.format(
                        detectableAgents(snapshot.settings).map { DetectionReportFormatter.Entry(it.name, results[it.id]) },
                        color = true,
                    ),
                )
            } else null
            // ModalityState.any() so this runs while the modal Settings dialog is open (else deferred until close).
            ApplicationManager.getApplication().invokeLater({
                var applied: Pair<Int, Int>? = null
                if (!settings.applyIfCurrent(snapshot) { applied = applyDetection(results) }) {
                    reportFile?.let { runCatching { Files.deleteIfExists(it) } }
                    onDone()
                    return@invokeLater
                }
                AgentSettingsConfigurable.scheduleRefresh()
                if (reportFile != null && project != null) {
                    TerminalCommandRunner.run(project, "🔍 Detect Agents", ReportFileCommand.build(reportFile))
                }
                val summary = applied
                if (summary != null) {
                    DetectionResultsWatcher.showNotification(
                        project,
                        "Detect",
                        "${summary.first} / ${summary.second} agents installed",
                        NotificationType.INFORMATION,
                    )
                } else {
                    DetectionResultsWatcher.showNotification(
                        project,
                        "Detect",
                        "Could not detect installed agents — check the shell/WSL setup and try again",
                        NotificationType.WARNING,
                    )
                }
                onDone()
            }, ModalityState.any())
        }
    }

    /**
     * Checks the installed agents for updates and stores the result. With [reportInTerminal] the per-agent versions
     * are collected too and the report is printed in an IDE terminal (the terminal mode of "Check for updates").
     */
    fun checkForUpdates(project: Project, notifyIfUpToDate: Boolean = false, reportInTerminal: Boolean = false) {
        val settings = AgentSettingsState.getInstance()
        val snapshot = settings.executionSnapshot()
        val detectionResults = settings.getDetectionResults() ?: return
        val installedAgents = (CodingAgents.all + CompanionTools.all).filter { detectionResults[it.id] == true }
        if (installedAgents.isEmpty()) return

        val outcome = UpdateChecker(
            runCommand = { runSilent(shellArgv(it, snapshot.settings), VERSION_TIMEOUT_SECONDS) },
            runCommandResult = { runSilentResult(shellArgv(it, snapshot.settings), VERSION_TIMEOUT_SECONDS) },
        ).check(installedAgents, collectInstalledVersions = reportInTerminal)
        val reportFile = if (reportInTerminal) writeUpdateReport(installedAgents, outcome) else null
        if (!settings.applyIfCurrent(snapshot) {
                settings.saveOutdatedAgents(outcome.outdated)
                settings.saveUnverifiedAgents(outcome.unverified)
            }) {
            reportFile?.let { runCatching { Files.deleteIfExists(it) } }
            return
        }

        val byId = installedAgents.associateBy { it.id }
        val outdatedNames = outcome.outdated.mapNotNull { byId[it]?.name }
        val unverifiedNames = outcome.unverified.mapNotNull { byId[it]?.name }
        ApplicationManager.getApplication().invokeLater({
            if (!settings.isExecutionCurrent(snapshot)) {
                reportFile?.let { runCatching { Files.deleteIfExists(it) } }
                return@invokeLater
            }
            AgentSettingsConfigurable.scheduleRefresh()
            reportFile?.let { TerminalCommandRunner.run(project, "📋 Check Updates", ReportFileCommand.build(it)) }
            when {
                outdatedNames.isNotEmpty() -> DetectionResultsWatcher.showNotification(
                    project,
                    "Update",
                    "${outdatedNames.size} update${if (outdatedNames.size > 1) "s" else ""} available: ${outdatedNames.joinToString(", ")}",
                    NotificationType.WARNING,
                )
                notifyIfUpToDate -> DetectionResultsWatcher.showNotification(
                    project,
                    "Update",
                    if (unverifiedNames.isEmpty()) {
                        "All agents are up to date"
                    } else {
                        "No updates found · could not verify: ${unverifiedNames.joinToString(", ")}"
                    },
                    NotificationType.INFORMATION,
                )
            }
        }, ModalityState.any())
    }

    /** The terminal report of [outcome] in a temp file the terminal prints and deletes; null when it cannot be written. */
    private fun writeUpdateReport(installedAgents: List<CodingAgent>, outcome: UpdateOutcome): Path? {
        val byId = installedAgents.associateBy { it.id }
        val entries = outcome.details.mapNotNull { info -> byId[info.agentId]?.let { UpdateReportFormatter.Entry(it.name, info) } }
        return writeReportFile(UpdateReportFormatter.format(entries, color = true))
    }

    /** [text] in a temp file the terminal prints and deletes; null when it cannot be written. */
    private fun writeReportFile(text: String): Path? = try {
        val file = Files.createTempFile("llmbrains-report-", ".txt")
        Files.writeString(file, text, Charsets.UTF_8)
        file
    } catch (_: IOException) {
        null
    }

    // Runs a command line in the active shell (WSL distro / cmd / login bash); 2>&1 because several
    // CLIs print their version on stderr.
    internal fun shellArgv(command: String, executionSettings: WslSupport.Settings = WslSupport.settings): Array<String> = when {
        OsDetector.isWindows() && executionSettings.useWsl -> WslSupport.wrapArgv("$command 2>&1", executionSettings).toTypedArray()
        OsDetector.isWindows() -> arrayOf("cmd", "/c", command)
        else -> arrayOf("bash", "-lc", "$command 2>&1")
    }

    /** Combined stdout+stderr of [commandLine] in the active shell ("" on failure/timeout); blocking. */
    internal fun shellOutput(commandLine: String, timeoutSeconds: Long = 10, executionSettings: WslSupport.Settings = WslSupport.settings): String =
        runSilent(shellArgv(commandLine, executionSettings), timeoutSeconds)

    /** Unlike [shellOutput], keeps the output of a non-zero exit: status commands print "not logged in" and fail. */
    internal fun shellOutputAnyExit(
        commandLine: String,
        timeoutSeconds: Long = 10,
        executionSettings: WslSupport.Settings = WslSupport.settings,
        environment: Map<String, String> = emptyMap(),
    ): String = runSilentResult(shellArgv(commandLine, executionSettings), timeoutSeconds, environment).output

    private fun runSilent(cmd: Array<String>, timeoutSeconds: Long): String =
        runSilentResult(cmd, timeoutSeconds).let { if (it.exitCode == 0) it.output else "" }

    private fun runSilentResult(cmd: Array<String>, timeoutSeconds: Long, environment: Map<String, String> = emptyMap()): CommandOutput {
        var process: Process? = null
        return try {
            val builder = ProcessBuilder(*cmd).redirectErrorStream(true)
            WindowsPath.refresh()
            WindowsPath.applyTo(builder)
            builder.environment().putAll(environment)
            val running = builder.start().also { process = it }
            val output = java.util.concurrent.atomic.AtomicReference("")
            val reader = Thread {
                runCatching { ProcessSupport.readCapped(running.inputStream) }
                    .onSuccess(output::set)
            }.also { it.isDaemon = true; it.start() }
            if (!running.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                ProcessSupport.destroyTree(running)
                CommandOutput("", null)
            } else {
                reader.join(1000)
                if (reader.isAlive) CommandOutput("", null) else CommandOutput(output.get(), running.exitValue())
            }
        } catch (_: IOException) {
            CommandOutput("", null)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            CommandOutput("", null)
        } finally {
            process?.let { running ->
                if (running.isAlive) ProcessSupport.destroyTree(running)
                runCatching { running.inputStream.close() }
            }
        }
    }
}
