package com.shutterstar.agenthub.environment.skills.ui

import com.shutterstar.agenthub.environment.model.ProjectEnvironment
import com.shutterstar.agenthub.environment.skills.model.AgentSkill
import com.shutterstar.agenthub.environment.skills.model.SkillConsistency
import com.shutterstar.agenthub.environment.skills.model.SkillIdentity
import com.shutterstar.agenthub.environment.skills.model.SkillScope
import com.shutterstar.agenthub.environment.skills.model.SkillSource
import com.shutterstar.agenthub.projects.model.DiscoveredProject
import com.shutterstar.agenthub.projects.model.ProjectIdentity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SkillSnapshotCacheTest {
    private fun source(agentId: String?, path: String, scope: SkillScope = SkillScope.GLOBAL) =
        SkillSource(agentId, path, scope, shared = agentId == null, fingerprint = "fp")

    private fun skill(id: String, scope: SkillScope, compatible: Set<String>, vararg sources: SkillSource) =
        AgentSkill(SkillIdentity(id), id, null, scope, sources.toList(), compatible, SkillConsistency.IDENTICAL)

    private fun project(name: String) =
        DiscoveredProject(ProjectIdentity("id-$name", "/work/$name", null, null), name, "/work/$name", null, null, null, emptyList(), null)

    private fun environment(project: DiscoveredProject, vararg skills: AgentSkill) =
        ProjectEnvironment(project.identity.id, emptySet(), skills.toList(), emptyList(), emptyList())

    private fun cache(
        indexed: Map<String, List<AgentSkill>> = emptyMap(),
        links: Map<String, Set<String>> = emptyMap(),
        environments: Map<String, ProjectEnvironment> = emptyMap(),
        visible: Set<String> = setOf("claude", "codex"),
        projects: List<DiscoveredProject> = emptyList(),
    ) = SkillSnapshotCache(
        indexedSkills = { key -> indexed[key].orEmpty() },
        cachedLinkPaths = { key -> links[key].orEmpty() },
        savedEnvironments = { environments },
        isAgentVisible = { it in visible },
        projects = { projects },
    )

    @Test fun `an indexed scope shows its saved skills and marks the saved link paths`() {
        val context = SkillBrowserContext(SkillScope.GLOBAL)
        val saved = skill("humanizer", SkillScope.GLOBAL, setOf("claude"), source("claude", "/home/.claude/skills/humanizer"))

        val snapshot = cache(
            indexed = mapOf(context.key to listOf(saved)),
            links = mapOf(context.key to setOf("/home/.claude/skills/humanizer")),
        ).snapshot(context)

        assertNotNull(snapshot)
        assertEquals(listOf("humanizer"), snapshot!!.skills.map { it.identity.id })
        assertTrue(snapshot.sourceStats.getValue("/home/.claude/skills/humanizer").isLink)
    }

    @Test fun `skills and sources of agents that are not installed are hidden`() {
        val context = SkillBrowserContext(SkillScope.GLOBAL)
        val mixed = skill(
            "humanizer", SkillScope.GLOBAL, setOf("claude", "gone"),
            source(null, "/home/.agents/skills/humanizer"),
            source("claude", "/home/.claude/skills/humanizer"),
            source("gone", "/home/.gone/skills/humanizer"),
        )
        val onlyGone = skill("hidden", SkillScope.GLOBAL, setOf("gone"), source("gone", "/home/.gone/skills/hidden"))

        val snapshot = cache(indexed = mapOf(context.key to listOf(mixed, onlyGone))).snapshot(context)!!

        assertEquals(listOf("humanizer"), snapshot.skills.map { it.identity.id })
        val kept = snapshot.skills.single()
        assertEquals(setOf("claude"), kept.compatibleAgents)
        assertEquals(listOf(null, "claude"), kept.sources.map { it.agentId })
    }

    @Test fun `an index whose skills are all hidden falls back to the saved environments`() {
        val context = SkillBrowserContext(SkillScope.GLOBAL)
        val hiddenInIndex = skill("hidden", SkillScope.GLOBAL, setOf("gone"), source("gone", "/home/.gone/skills/hidden"))
        val saved = skill("humanizer", SkillScope.GLOBAL, setOf("claude"), source("claude", "/home/.claude/skills/humanizer"))
        val owner = project("one")

        val snapshot = cache(
            indexed = mapOf(context.key to listOf(hiddenInIndex)),
            environments = mapOf(owner.identity.id to environment(owner, saved)),
        ).snapshot(context)

        assertNotNull(snapshot)
        assertEquals(listOf("humanizer"), snapshot!!.skills.map { it.identity.id })
    }

    @Test fun `without an index the global scope merges the saved environments by skill id`() {
        val first = project("one")
        val second = project("two")
        val fromOne = skill("humanizer", SkillScope.GLOBAL, setOf("claude"), source("claude", "/home/.claude/skills/humanizer"))
        val fromTwo = skill("humanizer", SkillScope.GLOBAL, setOf("codex"), source("codex", "/home/.codex/skills/humanizer"))
        val projectOnly = skill("local", SkillScope.PROJECT, setOf("claude"), source("claude", "/work/one/.claude/skills/local", SkillScope.PROJECT))

        val snapshot = cache(
            environments = mapOf(
                first.identity.id to environment(first, fromOne, projectOnly),
                second.identity.id to environment(second, fromTwo),
            ),
        ).snapshot(SkillBrowserContext(SkillScope.GLOBAL))!!

        val merged = snapshot.skills.single()
        assertEquals("humanizer", merged.identity.id)
        assertEquals(setOf("claude", "codex"), merged.compatibleAgents)
        assertEquals(setOf("claude", "codex"), merged.sources.mapNotNull { it.agentId }.toSet())
    }

    @Test fun `a project scope shows only that project's saved project skills`() {
        val target = project("one")
        val other = project("two")
        val mine = skill("local", SkillScope.PROJECT, setOf("claude"), source("claude", "/work/one/.claude/skills/local", SkillScope.PROJECT))
        val global = skill("shared", SkillScope.GLOBAL, setOf("claude"), source("claude", "/home/.claude/skills/shared"))
        val theirs = skill("theirs", SkillScope.PROJECT, setOf("claude"), source("claude", "/work/two/.claude/skills/theirs", SkillScope.PROJECT))

        val snapshot = cache(
            environments = mapOf(
                target.identity.id to environment(target, mine, global),
                other.identity.id to environment(other, theirs),
            ),
            projects = listOf(target, other),
        ).snapshot(SkillBrowserContext(SkillScope.PROJECT, target))!!

        assertEquals(listOf("local"), snapshot.skills.map { it.identity.id })
    }

    @Test fun `all projects builds the rows per project and ignores the per-scope index`() {
        val first = project("one")
        val second = project("two")
        val context = SkillBrowserContext(SkillScope.PROJECT, null)
        val inOne = skill("one-skill", SkillScope.PROJECT, setOf("claude"), source("claude", "/work/one/.claude/skills/one-skill", SkillScope.PROJECT))
        val inTwo = skill("two-skill", SkillScope.PROJECT, setOf("claude"), source("claude", "/work/two/.claude/skills/two-skill", SkillScope.PROJECT))
        val stale = skill("stale", SkillScope.PROJECT, setOf("claude"), source("claude", "/work/stale", SkillScope.PROJECT))

        val snapshot = cache(
            indexed = mapOf(context.key to listOf(stale)),
            environments = mapOf(
                first.identity.id to environment(first, inOne),
                second.identity.id to environment(second, inTwo),
            ),
            projects = listOf(first, second),
        ).snapshot(context)!!

        assertEquals(setOf("one-skill", "two-skill"), snapshot.skills.map { it.identity.id }.toSet())
        assertEquals(
            mapOf("one-skill" to first.identity.id, "two-skill" to second.identity.id),
            snapshot.rows.associate { it.skill.identity.id to it.context.project!!.identity.id },
        )
    }

    @Test fun `nothing saved or nothing visible gives no snapshot`() {
        val onlyGone = skill("hidden", SkillScope.GLOBAL, setOf("gone"), source("gone", "/home/.gone/skills/hidden"))
        val context = SkillBrowserContext(SkillScope.GLOBAL)

        assertNull(cache().snapshot(context))
        assertNull(cache(indexed = mapOf(context.key to listOf(onlyGone))).snapshot(context))
        assertNull(cache().snapshot(SkillBrowserContext(SkillScope.PROJECT, null)))
    }
}
