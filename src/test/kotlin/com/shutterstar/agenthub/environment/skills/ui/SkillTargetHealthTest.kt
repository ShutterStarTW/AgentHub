package com.shutterstar.agenthub.environment.skills.ui

import com.shutterstar.agenthub.environment.skills.model.AgentSkill
import com.shutterstar.agenthub.environment.skills.model.SkillConsistency
import com.shutterstar.agenthub.environment.skills.model.SkillIdentity
import com.shutterstar.agenthub.environment.skills.model.SkillScope
import com.shutterstar.agenthub.environment.skills.model.SkillSource
import com.shutterstar.agenthub.environment.skills.sync.model.SkillTargetStatus
import com.shutterstar.agenthub.environment.skills.sync.planning.ObservedSkillTarget
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SkillTargetHealthTest {
    private val scope = SkillScope.GLOBAL
    private val shared = SkillSource(null, "/home/user/.agents/skills/humanizer", scope, shared = true, fingerprint = "fp")
    private val skill = AgentSkill(
        SkillIdentity("humanizer"), "humanizer", null, scope, listOf(shared), setOf("claude"), SkillConsistency.IDENTICAL,
    )

    private fun target(agentId: String, status: SkillTargetStatus, fingerprint: String? = null) =
        ObservedSkillTarget(agentId, null, status, fingerprint = fingerprint)

    private fun snapshot(vararg targets: ObservedSkillTarget) =
        SkillBrowserSnapshot(SkillBrowserContext(scope), listOf(skill), targetStatuses = mapOf("humanizer" to targets.toList()))

    private fun health(
        snapshot: SkillBrowserSnapshot?,
        managed: Set<String> = emptySet(),
        syncTargets: Set<String> = emptySet(),
        inSync: (String) -> Boolean = { true },
    ) = SkillTargetHealth.of(
        snapshot = snapshot,
        allRows = snapshot?.let { SkillBrowserModel.rows(it) }.orEmpty(),
        managedTargetIds = { managed },
        syncTargetIds = { syncTargets },
        copiedInSync = { _, _, fingerprint -> inSync(fingerprint.orEmpty()) },
    )

    @Test fun `every observed state is counted under its own label, in the fixed order`() {
        val snapshot = snapshot(
            target("a1", SkillTargetStatus.LINKED),
            target("a2", SkillTargetStatus.NATIVE),
            target("a3", SkillTargetStatus.COPIED, fingerprint = "same"),
            target("a4", SkillTargetStatus.COPIED, fingerprint = "drifted"),
            target("a5", SkillTargetStatus.DIFFERENT),
            target("a6", SkillTargetStatus.BROKEN_LINK),
            target("a7", SkillTargetStatus.MISSING_SOURCE),
            target("a8", SkillTargetStatus.NOT_AVAILABLE),
            target("a9", SkillTargetStatus.IDENTICAL_UNMANAGED),
            target("b1", SkillTargetStatus.UNSUPPORTED),
            target("b2", SkillTargetStatus.ERROR),
        )

        val health = health(snapshot, inSync = { it == "same" })

        assertEquals(
            "targets 3 healthy / 1 out of sync / 1 conflicts / 2 broken / 1 not shared / 1 unmanaged / 2 unavailable",
            health.targetsLabel,
        )
    }

    @Test fun `a copied target counts as healthy only while it matches the shared source`() {
        val snapshot = snapshot(target("a1", SkillTargetStatus.COPIED, fingerprint = "fp"))

        assertEquals("targets 1 healthy", health(snapshot, inSync = { true }).targetsLabel)
        assertEquals("targets 1 out of sync", health(snapshot, inSync = { false }).targetsLabel)
    }

    @Test fun `no observed target and no snapshot give no label`() {
        assertNull(health(snapshot()).targetsLabel)
        assertNull(health(null).targetsLabel)
    }

    @Test fun `managed coverage compares the managed targets with the agents that can be managed`() {
        val snapshot = snapshot()

        val health = health(snapshot, managed = setOf("test-a"), syncTargets = setOf("test-a", "test-b"))

        assertEquals(1, health.managedCoverage)
        assertEquals(2, health.eligibleCoverage)
        assertEquals("managed coverage 1/2", health.coverageLabel)
    }

    @Test fun `there is no coverage label while nothing is managed or nothing could be`() {
        val snapshot = snapshot()

        assertNull(health(snapshot, managed = emptySet(), syncTargets = setOf("test-a")).coverageLabel)
        assertNull(health(snapshot, managed = setOf("test-a"), syncTargets = emptySet()).coverageLabel)
    }
}
