package com.shutterstar.agenthub.environment.skills.ui

import com.shutterstar.agenthub.environment.model.ProjectEnvironment
import com.shutterstar.agenthub.environment.skills.model.AgentSkill
import com.shutterstar.agenthub.environment.skills.model.SkillScope
import com.shutterstar.agenthub.projects.model.DiscoveredProject

/**
 * The skill list the tab shows from saved metadata while the live filesystem scan is still running. Every source is
 * a function so the saved state is read when the snapshot is built, never captured earlier.
 */
internal class SkillSnapshotCache(
    private val indexedSkills: (contextKey: String) -> List<AgentSkill>,
    private val cachedLinkPaths: (contextKey: String) -> Set<String>,
    private val savedEnvironments: () -> Map<String, ProjectEnvironment>,
    private val isAgentVisible: (String) -> Boolean,
    private val projects: () -> List<DiscoveredProject>,
) {
    fun snapshot(context: SkillBrowserContext): SkillBrowserSnapshot? {
        val indexed = indexedSkills(context.key)
        val savedEnvironments = savedEnvironments()
        fun visibleSkills(skills: List<AgentSkill>) = skills.mapNotNull { skill ->
            val visible = skill.compatibleAgents.filterTo(mutableSetOf(), isAgentVisible)
            if (visible.isEmpty()) null else skill.copy(
                compatibleAgents = visible,
                sources = skill.sources.filter { it.agentId == null || isAgentVisible(it.agentId) },
            )
        }
        if (indexed.isNotEmpty() && (context.scope != SkillScope.PROJECT || context.project != null)) {
            // An index of hidden agents' skills only has nothing to show: fall through to the saved environments.
            val visibleIndexed = visibleSkills(indexed)
            if (visibleIndexed.isNotEmpty()) {
                // Link-ness is part of what the list looks like (links fold into their source), so it is cached too.
                val links = cachedLinkPaths(context.key)
                return SkillBrowserSnapshot(context, visibleIndexed, sourceStats = links.associateWith { SourceStat(0, 0L, isLink = true) })
            }
        }
        if (context.scope == SkillScope.GLOBAL) {
            val merged = savedEnvironments.values.flatMap { it.skills }
                .filter { it.scope == SkillScope.GLOBAL }
                .groupBy { it.identity.id }
                .values.map { copies ->
                    copies.first().copy(
                        sources = copies.flatMap { it.sources }.distinctBy { it.agentId to it.path },
                        compatibleAgents = copies.flatMapTo(mutableSetOf()) { it.compatibleAgents },
                    )
                }
            val skills = visibleSkills(merged)
            return skills.takeIf { it.isNotEmpty() }?.let {
                SkillBrowserSnapshot(context, it)
            }
        }
        val scoped = if (context.project != null) listOf(context.project) else projects()
        val perProject = scoped.mapNotNull { candidate ->
            val skills = visibleSkills(savedEnvironments[candidate.identity.id]?.skills.orEmpty()
                .filter { it.scope == SkillScope.PROJECT })
            if (skills.isEmpty()) null else SkillBrowserContext(SkillScope.PROJECT, candidate) to skills
        }
        if (perProject.isEmpty()) return null
        if (context.project != null) {
            return SkillBrowserSnapshot(context, perProject.single().second)
        }
        return SkillBrowserSnapshot(
            context,
            perProject.flatMap { it.second },
            rows = perProject.flatMap { (projectContext, skills) ->
                SkillBrowserModel.rows(projectContext, skills)
            },
        )
    }
}
