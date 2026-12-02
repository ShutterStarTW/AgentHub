package com.shutterstar.agenthub.projects.ui

import com.shutterstar.agenthub.environment.discovery.AgentEnvironmentDiscoveryService
import com.shutterstar.agenthub.environment.discovery.ProjectEnvironmentDiscoveryService
import com.shutterstar.agenthub.environment.model.ProjectEnvironment
import com.shutterstar.agenthub.environment.model.visibleTo
import com.shutterstar.agenthub.environment.ui.EnvironmentUiModel
import com.shutterstar.agenthub.projects.model.DiscoveredProject
import java.util.concurrent.atomic.AtomicLong
import java.util.logging.Level
import java.util.logging.Logger

/**
 * The one-line environment summary of every project and agent row, scanned in the background. A scan is remembered by
 * what it was started for ([EnvironmentScanKey]), so an identical request starts nothing new; a newer scan makes
 * older results stale through the generation ticket. The thread hops are injected: [executor] runs the scan,
 * [deliver] returns to the UI thread.
 */
internal class EnvironmentSummaryCoordinator(
    private val environmentDiscovery: ProjectEnvironmentDiscoveryService,
    private val agentEnvironmentDiscovery: AgentEnvironmentDiscoveryService,
    private val cachedEnvironment: (projectId: String) -> ProjectEnvironment?,
    private val projects: () -> List<DiscoveredProject>,
    private val sessionlessAgentIds: () -> Set<String>,
    private val publishProjectLabels: (Map<String, String>) -> Unit,
    private val publishAgentLabels: (Map<String, String>) -> Unit,
    private val refreshDetails: () -> Unit,
    private val executor: (() -> Unit) -> Unit,
    private val deliver: (() -> Unit) -> Unit,
    private val isDisposed: () -> Boolean,
) {
    private val environmentSummaryGeneration = AtomicLong()

    private var environmentScanKey: EnvironmentScanKey? = null
    private var projectEnvironmentLabels: Map<String, String> = emptyMap()
    private var agentEnvironmentLabels: Map<String, String> = emptyMap()
    private val environmentSummaryResults = mutableMapOf<String, Result<ProjectEnvironment>>()
    private var environmentSummaryProjectsByAgent: Map<String, List<DiscoveredProject>> = emptyMap()

    /** What the running/finished environment scan was started for; an identical request needs no new scan. */
    private data class EnvironmentScanKey(
        val cacheGeneration: Long,
        val projects: List<Triple<String, String?, Set<String>>>,
        val sessionlessAgents: Set<String>,
    )

    fun update() {
        val candidates = projects().toList()
        val sessionless = sessionlessAgentIds()
        val scanKey = EnvironmentScanKey(environmentDiscovery.generation, inputs(candidates), sessionless)
        // Same projects, same agents and no cache invalidation since the last scan: its results (or its
        // still-running scan) are current. Failures are retried explicitly, which bumps the generation.
        if (scanKey == environmentScanKey) {
            publishEnvironmentSummaryLabels()
            return
        }
        environmentScanKey = scanKey
        val ticket = environmentSummaryGeneration.incrementAndGet()
        environmentSummaryResults.clear()
        candidates.forEach { candidate ->
            val cached = cachedEnvironment(candidate.identity.id)
            if (cached != null) {
                val visible = cached.visibleTo(candidate.agents.mapTo(mutableSetOf()) { it.agentId })
                environmentSummaryResults[candidate.identity.id] = Result.success(visible)
            }
        }
        environmentSummaryProjectsByAgent = candidates.flatMap { candidate ->
            candidate.agents.map { relation -> relation.agentId to candidate }
        }.groupBy({ it.first }, { it.second })
        projectEnvironmentLabels = candidates.associate { candidate ->
            candidate.identity.id to (
                environmentSummaryResults[candidate.identity.id]?.getOrNull()
                    ?.let { EnvironmentUiModel.summaryLabel(EnvironmentUiModel.summary(it)) }
                    ?: SCANNING_ENVIRONMENT
            )
        }
        agentEnvironmentLabels = environmentSummaryProjectsByAgent.keys.associateWith(::agentEnvironmentLabel) +
            sessionless.associateWith { SCANNING_ENVIRONMENT }
        publishEnvironmentSummaryLabels()
        executor scan@{
            candidates.forEach { candidate ->
                if (ticket != environmentSummaryGeneration.get()) return@scan
                scanProjectEnvironmentSummary(candidate, ticket)
            }
            sessionless.forEach { agentId ->
                if (ticket != environmentSummaryGeneration.get()) return@scan
                scanSessionlessAgentEnvironment(agentId, ticket)
            }
        }
    }

    /** An installed agent without sessions has no project to scan: its summary is its global environment. */
    private fun scanSessionlessAgentEnvironment(agentId: String, ticket: Long) {
        val result = runCatching { agentEnvironmentDiscovery.discover(agentId, emptyList()) }
        result.onFailure { error -> LOG.log(Level.WARNING, "Environment summary failed for agent $agentId", error) }
        deliver apply@{
            if (isDisposed() || ticket != environmentSummaryGeneration.get()) return@apply
            agentEnvironmentLabels = agentEnvironmentLabels + (
                agentId to result.fold(
                    onSuccess = { EnvironmentUiModel.agentSummaryLabel(EnvironmentUiModel.agentSummary(it), it.warnings.size) },
                    onFailure = { ENVIRONMENT_UNAVAILABLE },
                )
            )
            publishEnvironmentSummaryLabels()
        }
    }

    private fun scanProjectEnvironmentSummary(candidate: DiscoveredProject, ticket: Long) {
        val result = runCatching { environmentDiscovery.discover(candidate) }
        result.onFailure { error ->
            LOG.log(Level.WARNING, "Environment summary failed for ${candidate.identity.id}", error)
        }
        deliver apply@{
            if (isDisposed() || ticket != environmentSummaryGeneration.get()) return@apply
            environmentSummaryResults[candidate.identity.id] = result
            projectEnvironmentLabels = projectEnvironmentLabels + (
                candidate.identity.id to result.fold(
                    onSuccess = { EnvironmentUiModel.summaryLabel(EnvironmentUiModel.summary(it)) },
                    onFailure = { ENVIRONMENT_UNAVAILABLE },
                )
            )
            candidate.agents.forEach { relation ->
                agentEnvironmentLabels = agentEnvironmentLabels + (relation.agentId to agentEnvironmentLabel(relation.agentId))
            }
            publishEnvironmentSummaryLabels()
        }
    }

    private fun agentEnvironmentLabel(agentId: String): String {
        val related = environmentSummaryProjectsByAgent[agentId].orEmpty()
        val completed = related.mapNotNull { environmentSummaryResults[it.identity.id] }
        val successful = completed.mapNotNull(Result<ProjectEnvironment>::getOrNull)
        val failed = completed.count(Result<ProjectEnvironment>::isFailure)
        val pending = related.size - completed.size
        val summary = successful.takeIf { it.isNotEmpty() }?.let { environments ->
            val perProject = environments.map { environment -> environmentDiscovery.forAgent(environment, agentId) }
            val aggregate = agentEnvironmentDiscovery.aggregate(agentId, perProject)
            EnvironmentUiModel.agentSummaryLabel(EnvironmentUiModel.agentSummary(aggregate), aggregate.warnings.size)
        }?.takeUnless { it == "No environment items" && (pending > 0 || failed > 0) }
        return when {
            pending > 0 -> listOfNotNull(summary, "Scanning environment… ${completed.size}/${related.size} projects").joinToString(" · ")
            failed > 0 -> listOfNotNull(summary, "$failed project${if (failed == 1) "" else "s"} unavailable · Retry from the row menu or details")
                .joinToString(" · ")
            else -> summary ?: "No environment items"
        }
    }

    private fun publishEnvironmentSummaryLabels() {
        publishProjectLabels(projectEnvironmentLabels)
        publishAgentLabels(agentEnvironmentLabels)
    }

    fun hasProjectFailure(projectId: String): Boolean =
        environmentSummaryResults[projectId]?.isFailure == true

    fun hasAgentFailure(agentId: String): Boolean =
        environmentSummaryProjectsByAgent[agentId].orEmpty().any(::projectEnvironmentFailed)

    private fun projectEnvironmentFailed(candidate: DiscoveredProject): Boolean =
        hasProjectFailure(candidate.identity.id)

    fun retryProject(projectId: String) {
        val candidate = projects().firstOrNull { it.identity.id == projectId } ?: return
        if (!hasProjectFailure(projectId)) return
        environmentDiscovery.invalidateAll()
        refreshDetails()
        environmentSummaryResults.remove(projectId)
        projectEnvironmentLabels = projectEnvironmentLabels + (projectId to SCANNING_ENVIRONMENT)
        candidate.agents.forEach { relation ->
            agentEnvironmentLabels = agentEnvironmentLabels + (relation.agentId to agentEnvironmentLabel(relation.agentId))
        }
        publishEnvironmentSummaryLabels()
        val ticket = environmentSummaryGeneration.get()
        executor { scanProjectEnvironmentSummary(candidate, ticket) }
    }

    fun retryAgent(agentId: String) {
        environmentSummaryProjectsByAgent[agentId].orEmpty().filter(::projectEnvironmentFailed)
            .forEach { retryProject(it.identity.id) }
    }

    fun dispose() {
        environmentSummaryGeneration.incrementAndGet()
    }

    companion object {
        private val LOG = Logger.getLogger(EnvironmentSummaryCoordinator::class.java.name)
        private const val SCANNING_ENVIRONMENT = "Scanning environment…"
        private const val ENVIRONMENT_UNAVAILABLE = "Environment unavailable · Retry from the row menu or details"

        /** The parts of a project list its environment depends on (not session counts or activity times). */
        fun inputs(list: List<DiscoveredProject>): List<Triple<String, String?, Set<String>>> =
            list.map { Triple(it.identity.id, it.path, it.agents.mapTo(mutableSetOf()) { relation -> relation.agentId }) }
    }
}
