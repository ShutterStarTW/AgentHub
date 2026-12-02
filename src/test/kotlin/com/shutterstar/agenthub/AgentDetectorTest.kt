package com.shutterstar.agenthub

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit

class AgentDetectorTest {
    private val native = WslSupport.Settings()
    private val wsl = WslSupport.Settings(useWsl = true, distro = "Ubuntu")

    /** A child process that has finished with [exitValue] (null: it is still running when the wait ends). */
    private class FakeProcess(private val exitValue: Int? = 0, private val interruptOnWait: Boolean = false) : Process() {
        var destroyed = false

        override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()
        override fun getInputStream(): InputStream = InputStream.nullInputStream()
        override fun getErrorStream(): InputStream = InputStream.nullInputStream()
        override fun waitFor(): Int = exitValue ?: -1
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
            if (interruptOnWait) throw InterruptedException("test")
            return exitValue != null
        }
        override fun exitValue(): Int = exitValue ?: throw IllegalThreadStateException()
        override fun destroy() {
            destroyed = true
        }
        override fun isAlive(): Boolean = exitValue == null && !destroyed
    }

    private fun probe(process: () -> Process): Boolean? = AgentDetector.probeCommand("claude", native) { _, _ -> process() }

    @Test fun `a command the shell finds is installed and one it does not find is not`() {
        assertEquals(true, probe { FakeProcess(exitValue = 0) })
        assertEquals(false, probe { FakeProcess(exitValue = 1) })
    }

    @Test fun `a probe that cannot start the shell is unknown rather than not installed`() {
        assertNull(AgentDetector.probeCommand("claude", native) { _, _ -> throw IOException("no shell") })
    }

    @Test fun `a probe that does not finish in time is unknown and its process is stopped`() {
        val hung = FakeProcess(exitValue = null)

        assertNull(probe { hung })

        assertTrue(hung.destroyed)
    }

    @Test fun `an interrupted probe is unknown, stops its process and keeps the interrupt flag`() {
        val interrupted = FakeProcess(interruptOnWait = true)
        try {
            assertNull(probe { interrupted })

            assertTrue(interrupted.destroyed)
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
    }

    @Test fun `the probe is started with the argv of the active shell`() {
        var started: List<String>? = null

        AgentDetector.probeCommand("claude", native) { argv, _ -> started = argv; FakeProcess() }

        assertEquals(AgentDetector.probeArgv("claude", native), started)
    }

    @Test fun `the probe asks the shell of the platform, and WSL mode only counts on Windows`() {
        val expected = if (OsDetector.isWindows()) {
            listOf("where", "claude")
        } else {
            listOf(if (OsDetector.isMac()) "zsh" else "bash", "-lc", "command -v claude")
        }

        assertEquals(expected, AgentDetector.probeArgv("claude", native))
        if (OsDetector.isWindows()) {
            assertEquals(WslSupport.wrapArgv(WslSupport.nativeCheck("claude"), wsl), AgentDetector.probeArgv("claude", wsl))
        } else {
            assertEquals(expected, AgentDetector.probeArgv("claude", wsl))
        }
    }

    @Test fun `off Windows the probe gets an extended PATH, on Windows the environment is left alone`() {
        var seen: Map<String, String>? = null

        AgentDetector.probeCommand("claude", native) { _, environment -> seen = environment; FakeProcess() }

        if (OsDetector.isWindows()) {
            assertEquals(emptyMap<String, String>(), seen)
        } else {
            assertTrue(seen!!.getValue("PATH").contains("/usr/local/bin"))
        }
    }

    @Test fun `shell commands run in the active shell with stderr folded into stdout`() {
        val command = "claude --version"

        if (OsDetector.isWindows()) {
            assertEquals(listOf("cmd", "/c", command), AgentDetector.shellArgv(command, native).toList())
            assertEquals(WslSupport.wrapArgv("$command 2>&1", wsl), AgentDetector.shellArgv(command, wsl).toList())
        } else {
            assertEquals(listOf("bash", "-lc", "$command 2>&1"), AgentDetector.shellArgv(command, native).toList())
            assertEquals(listOf("bash", "-lc", "$command 2>&1"), AgentDetector.shellArgv(command, wsl).toList())
        }
    }

    @Test fun `detection keeps definite answers and leaves out probes that could not run`() {
        val unique = (CodingAgents.all).filterNot { it.unsupportedOnWindows }
            .filter { agent -> CodingAgents.all.count { it.command == agent.command } == 1 }
        val (installed, missing, unknown) = unique.take(3)

        val results = AgentDetector.detectAllAgents(native) { command ->
            when (command) {
                installed.command -> true
                unknown.command -> null
                else -> false
            }
        }

        assertEquals(true, results[installed.id])
        assertEquals(false, results[missing.id])
        assertFalse(results.containsKey(unknown.id))
    }

    @Test fun `a probe that throws leaves that agent out and does not disturb the others`() {
        val unique = CodingAgents.all.filterNot { it.unsupportedOnWindows }
            .filter { agent -> CodingAgents.all.count { it.command == agent.command } == 1 }
        val (broken, healthy) = unique.take(2)

        val results = AgentDetector.detectAllAgents(native) { command ->
            if (command == broken.command) throw IllegalStateException("probe failed") else true
        }

        assertFalse(results.containsKey(broken.id))
        assertEquals(true, results[healthy.id])
    }

    @Test fun `every detectable agent and companion tool is probed exactly once`() {
        val probed = ConcurrentLinkedQueue<String>()
        val expected = (CodingAgents.all + CompanionTools.all).filterNot { OsDetector.isWindows() && it.unsupportedOnWindows }

        val results = AgentDetector.detectAllAgents(native) { command -> probed += command; true }

        assertEquals(expected.map { it.command }.sorted(), probed.sorted())
        assertEquals(expected.map { it.id }.toSet(), results.keys)
        assertTrue(results.values.all { it })
    }

    @Test fun `WSL mode brings back the agents that have no native Windows binary`() {
        val everything = (CodingAgents.all + CompanionTools.all).map { it.id }.toSet()

        val results = AgentDetector.detectAllAgents(wsl) { true }

        assertEquals(everything, results.keys)
    }
}
