package com.shutterstar.agenthub.projects.ui

import com.shutterstar.agenthub.environment.config.discovery.ConfigDiscoveryService
import com.shutterstar.agenthub.environment.discovery.AgentEnvironmentDiscoveryService
import com.shutterstar.agenthub.environment.discovery.ProjectEnvironmentDiscoveryService
import com.shutterstar.agenthub.environment.instructions.discovery.InstructionDiscoveryService
import com.shutterstar.agenthub.environment.mcp.discovery.McpDiscoveryService
import com.shutterstar.agenthub.environment.skills.discovery.SkillDiscoveryService
import com.shutterstar.agenthub.projects.model.AgentProject
import com.shutterstar.agenthub.projects.model.DiscoveredProject
import com.shutterstar.agenthub.projects.model.ProjectIdentity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EnvironmentSummaryCoordinatorTest {
    private val scanning = "Scanning environment…"
    private val empty = "No environment items"

    private val discovery = ProjectEnvironmentDiscoveryService(
        skillDiscovery = SkillDiscoveryService(emptyList()),
        mcpDiscovery = McpDiscoveryService(emptyList()),
        instructionDiscovery = InstructionDiscoveryService(emptyList()),
        persist = { _, _ -> },
        configDiscovery = ConfigDiscoveryService(emptyList()),
    )
    private val agentDiscovery = AgentEnvironmentDiscoveryService(discovery, cachedEnvironments = { emptyMap() })

    private fun project(name: String, sessions: Int = 1, vararg agentIds: String): DiscoveredProject {
        val id = "id-$name"
        return DiscoveredProject(
            ProjectIdentity(id, "/work/$name", null, null), name, "/work/$name", null, null, null,
            agentIds.map { AgentProject(it, id, sessions, null, emptyList()) }, null,
        )
    }

    /** The scan runs when [runTasks] is called; the hop back to the UI thread is immediate. */
    private inner class Harness(var projects: List<DiscoveredProject>, var sessionless: Set<String> = emptySet()) {
        val tasks = mutableListOf<() -> Unit>()
        val projectLabels = mutableListOf<Map<String, String>>()
        val agentLabels = mutableListOf<Map<String, String>>()
        var disposed = false
        val coordinator = EnvironmentSummaryCoordinator(
            environmentDiscovery = discovery,
            agentEnvironmentDiscovery = agentDiscovery,
            cachedEnvironment = { null },
            projects = { projects },
            sessionlessAgentIds = { sessionless },
            publishProjectLabels = { projectLabels += it },
            publishAgentLabels = { agentLabels += it },
            refreshDetails = {},
            executor = { tasks += it },
            deliver = { it() },
            isDisposed = { disposed },
        )

        fun runTasks() {
            while (tasks.isNotEmpty()) tasks.removeAt(0)()
        }
    }

    @Test fun `the inputs ignore session counts but not the project path or its agents`() {
        val base = project("one", sessions = 1, "claude")

        assertEquals(
            EnvironmentSummaryCoordinator.inputs(listOf(base)),
            EnvironmentSummaryCoordinator.inputs(listOf(project("one", sessions = 40, "claude"))),
        )
        assertNotEquals(
            EnvironmentSummaryCoordinator.inputs(listOf(base)),
            EnvironmentSummaryCoordinator.inputs(listOf(project("one", sessions = 1, "claude", "codex"))),
        )
        assertNotEquals(
            EnvironmentSummaryCoordinator.inputs(listOf(base)),
            EnvironmentSummaryCoordinator.inputs(listOf(base.copy(path = "/elsewhere/one"))),
        )
    }

    @Test fun `an update first shows the scanning label and then the scanned summary`() {
        val harness = Harness(listOf(project("one", 1, "claude")), sessionless = setOf("codex"))

        harness.coordinator.update()

        assertEquals(mapOf("id-one" to scanning), harness.projectLabels.last())
        assertEquals(scanning, harness.agentLabels.last().getValue("codex"))
        assertEquals("$scanning 0/1 projects", harness.agentLabels.last().getValue("claude"))

        harness.runTasks()

        assertEquals(mapOf("id-one" to empty), harness.projectLabels.last())
        assertEquals(empty, harness.agentLabels.last().getValue("codex"))
        assertEquals(empty, harness.agentLabels.last().getValue("claude"))
        assertFalse(harness.coordinator.hasProjectFailure("id-one"))
        assertFalse(harness.coordinator.hasAgentFailure("claude"))
    }

    @Test fun `an identical update starts no new scan`() {
        val harness = Harness(listOf(project("one", 1, "claude")))
        harness.coordinator.update()
        harness.runTasks()

        harness.coordinator.update()

        assertTrue(harness.tasks.isEmpty())
    }

    @Test fun `a change of the projects or of the discovery cache starts a new scan`() {
        val harness = Harness(listOf(project("one", 1, "claude")))
        harness.coordinator.update()
        harness.runTasks()

        discovery.invalidateAll()
        harness.coordinator.update()
        assertEquals(1, harness.tasks.size)
        harness.runTasks()

        harness.projects = harness.projects + project("two", 1, "claude")
        harness.coordinator.update()
        assertEquals(1, harness.tasks.size)
    }

    @Test fun `a scan that a newer update superseded publishes nothing`() {
        val harness = Harness(listOf(project("one", 1, "claude")))
        harness.coordinator.update()
        val firstScan = harness.tasks.removeAt(0)
        discovery.invalidateAll()
        harness.coordinator.update()
        val publishedBefore = harness.projectLabels.size

        firstScan()

        assertEquals(publishedBefore, harness.projectLabels.size)
        harness.runTasks()
        assertEquals(mapOf("id-one" to empty), harness.projectLabels.last())
    }

    @Test fun `a disposed panel receives nothing from a running scan`() {
        val harness = Harness(listOf(project("one", 1, "claude")))
        harness.coordinator.update()
        val publishedBefore = harness.projectLabels.size
        harness.disposed = true

        harness.runTasks()

        assertEquals(publishedBefore, harness.projectLabels.size)
        assertEquals(mapOf("id-one" to scanning), harness.projectLabels.last())
    }
}
