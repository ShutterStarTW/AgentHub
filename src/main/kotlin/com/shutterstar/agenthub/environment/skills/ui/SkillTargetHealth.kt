package com.shutterstar.agenthub.environment.skills.ui

import com.shutterstar.agenthub.environment.capabilities.AgentCapabilityRegistry
import com.shutterstar.agenthub.environment.skills.sync.model.SkillTargetStatus

/** How the observed sharing targets of the listed skills are doing: counts per state and the managed coverage. */
internal data class SkillTargetHealth(
    val healthy: Int,
    val outOfSync: Int,
    val conflicts: Int,
    val broken: Int,
    val notShared: Int,
    val unmanaged: Int,
    val unavailable: Int,
    val managedCoverage: Int,
    val eligibleCoverage: Int,
) {
    /** "3 healthy / 1 out of sync" with a "targets" lead, or null when no target was observed. */
    val targetsLabel: String?
        get() = listOfNotNull(
            healthy.takeIf { it > 0 }?.let { "$it healthy" },
            outOfSync.takeIf { it > 0 }?.let { "$it out of sync" },
            conflicts.takeIf { it > 0 }?.let { "$it conflicts" },
            broken.takeIf { it > 0 }?.let { "$it broken" },
            notShared.takeIf { it > 0 }?.let { "$it not shared" },
            unmanaged.takeIf { it > 0 }?.let { "$it unmanaged" },
            unavailable.takeIf { it > 0 }?.let { "$it unavailable" },
        ).takeIf { it.isNotEmpty() }?.let { "targets " + it.joinToString(" / ") }

    val coverageLabel: String?
        get() = if (managedCoverage > 0 && eligibleCoverage > 0) "managed coverage $managedCoverage/$eligibleCoverage" else null

    companion object {
        /** [copiedInSync] tells whether a copied target still matches the shared source of its skill. */
        fun of(
            snapshot: SkillBrowserSnapshot?,
            allRows: List<SkillOccurrenceRow>,
            managedTargetIds: (SkillOccurrenceRow) -> Set<String>,
            syncTargetIds: () -> Set<String>,
            copiedInSync: (skillId: String, targetAgentId: String, fingerprint: String?) -> Boolean,
        ): SkillTargetHealth {
            val sharedRows = allRows.filter { it.source.shared }
            val managedCoverage = sharedRows.sumOf { managedTargetIds(it).size }
            // Agents that read the shared source directly (SkillTargetStatus.NATIVE) never get a
            // managed link/copy - counting them in the denominator would cap "managed coverage" below
            // 100% even when every agent that could possibly need managing already has it.
            val manageableTargetIds = syncTargetIds() - AgentCapabilityRegistry.agentIdsSupportingSharedSkills()
            val eligibleCoverage = sharedRows.size * manageableTargetIds.size
            val observedTargets = snapshot?.targetStatuses.orEmpty().flatMap { (skillId, targets) -> targets.map { skillId to it } }
            return SkillTargetHealth(
                healthy = observedTargets.count { (skillId, target) ->
                    target.status == SkillTargetStatus.LINKED || target.status == SkillTargetStatus.NATIVE ||
                        (target.status == SkillTargetStatus.COPIED && copiedInSync(skillId, target.agentId, target.fingerprint))
                },
                outOfSync = observedTargets.count { (skillId, target) ->
                    target.status == SkillTargetStatus.COPIED && !copiedInSync(skillId, target.agentId, target.fingerprint)
                },
                conflicts = observedTargets.count { (_, target) -> target.status == SkillTargetStatus.DIFFERENT },
                broken = observedTargets.count { (_, target) ->
                    target.status == SkillTargetStatus.BROKEN_LINK || target.status == SkillTargetStatus.MISSING_SOURCE
                },
                notShared = observedTargets.count { (_, target) -> target.status == SkillTargetStatus.NOT_AVAILABLE },
                unmanaged = observedTargets.count { (_, target) -> target.status == SkillTargetStatus.IDENTICAL_UNMANAGED },
                unavailable = observedTargets.count { (_, target) ->
                    target.status == SkillTargetStatus.UNSUPPORTED || target.status == SkillTargetStatus.ERROR
                },
                managedCoverage = managedCoverage,
                eligibleCoverage = eligibleCoverage,
            )
        }
    }
}
