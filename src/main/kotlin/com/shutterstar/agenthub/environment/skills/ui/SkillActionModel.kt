package com.shutterstar.agenthub.environment.skills.ui

import com.shutterstar.agenthub.environment.capabilities.AgentCapabilityRegistry
import com.shutterstar.agenthub.environment.skills.model.SkillScope
import com.shutterstar.agenthub.environment.skills.model.SkillSource
import com.shutterstar.agenthub.environment.skills.sync.model.SkillSyncMode
import com.shutterstar.agenthub.environment.skills.sync.model.SkillTargetStatus
import com.shutterstar.agenthub.environment.skills.sync.planning.ObservedSkillTarget
import com.shutterstar.agenthub.projects.model.DiscoveredProject
import java.nio.file.Path

/** An agent's own link or identical copy of a shared skill, although the agent reads the shared folder on its own. */
internal class RedundantEntry(val agentId: String, val source: SkillSource, val link: Boolean) {
    val noun get() = if (link) "link" else "copy"
}

/** Where a row action is offered in the details: the Overview buttons, the History page, or the Agents page. */
internal enum class ActionGroup { FILE, MUTATION, HISTORY, RETRY }

internal data class SkillRowAction(
    val label: String,
    val tooltip: String,
    val group: ActionGroup,
    val enabled: Boolean = true,
    val perform: () -> Unit,
)

/**
 * What the Skills tab offers for a skill and why, without any Swing: which actions a row or an agent gets, which
 * copies are redundant, what the comparison dialog compares. [snapshot] is read on every call because the panel
 * replaces it on each refresh.
 */
internal class SkillActionModel(
    private val snapshot: () -> SkillBrowserSnapshot?,
    private val openSkill: (Path) -> Unit,
    private val revealSkill: (Path) -> Unit,
    private val shareSkill: (SkillOccurrenceRow) -> Unit,
    private val startSharingSkill: (SkillOccurrenceRow, String) -> Unit,
    private val promoteSkill: (SkillOccurrenceRow) -> Unit,
    private val resyncSkill: (SkillOccurrenceRow, String) -> Unit,
    private val stopSharingSkill: (SkillOccurrenceRow, String) -> Unit,
    private val removeRedundantCopy: (SkillOccurrenceRow, String) -> Unit,
    private val resolveVersions: (SkillOccurrenceRow, VersionSides) -> Unit,
    private val owningAgent: (path: String, candidateAgentIds: List<String>, scope: SkillScope, project: DiscoveredProject?) -> String?,
    private val owningAgentStrict: (path: String, candidateAgentIds: List<String>, scope: SkillScope, project: DiscoveredProject?) -> String?,
    private val hasHistory: (SkillOccurrenceRow) -> Boolean,
    private val restoreBackup: (SkillOccurrenceRow) -> Unit,
    private val hasBackups: (SkillOccurrenceRow) -> Boolean,
    private val retryFailedTargetIds: (SkillOccurrenceRow) -> Set<String>,
    private val retryFailedTargets: (SkillOccurrenceRow) -> Unit,
    private val syncTargetIds: () -> Set<String>,
    private val canReplaceCopyWithLink: (String) -> Boolean,
    private val displayName: (String) -> String,
    private val manageExistingTargets: () -> Boolean,
) {
    /** [removeCopy] goes right before Stop Sharing (or last when there is none). */
    internal fun withRemoveCopy(actions: List<SkillRowAction>, removeCopy: SkillRowAction?): List<SkillRowAction> {
        if (removeCopy == null) return actions
        val stop = actions.indexOfFirst { it.label == "Stop Sharing" }
        return if (stop < 0) actions + removeCopy else actions.take(stop) + removeCopy + actions.drop(stop)
    }

    internal fun canStopExisting(target: ObservedSkillTarget?): Boolean =
        target != null && manageExistingTargets() && !target.ownershipVerified &&
            target.status in setOf(SkillTargetStatus.LINKED, SkillTargetStatus.IDENTICAL_UNMANAGED)

    internal fun targetStateLabel(row: SkillOccurrenceRow, target: ObservedSkillTarget): String {
        val canonicalFingerprint = row.skill.sources.firstOrNull { it.shared }?.fingerprint
        val targetFingerprint = target.fingerprint ?: row.skill.sources.firstOrNull { it.agentId == target.agentId }?.fingerprint
        return if (target.status == SkillTargetStatus.COPIED && canonicalFingerprint != null && canonicalFingerprint != targetFingerprint) {
            "Copied \u00b7 Out of sync"
        } else {
            target.status.name.lowercase().replace('_', ' ').replaceFirstChar(Char::uppercase)
        }
    }

    private fun canRestoreBackup(row: SkillOccurrenceRow): Boolean =
        row.skill.identity.id in snapshot()?.backupSkillIds.orEmpty() || hasBackups(row)

    /** The History page exists only when there is history to read or a backup to restore. */
    internal fun hasHistoryPage(row: SkillOccurrenceRow): Boolean = hasHistory(row) || canRestoreBackup(row)

    internal fun primaryActions(row: SkillOccurrenceRow): List<SkillRowAction> = buildList {
        add(SkillRowAction("Open SKILL.md", "Open the skill instructions", ActionGroup.FILE, row.skillFile != null) { row.skillFile?.let(openSkill) })
        add(SkillRowAction("Reveal in Files", "Reveal the skill directory", ActionGroup.FILE) {
            runCatching { Path.of(row.source.path) }.getOrNull()?.let(revealSkill)
        })
        if (row.source.shared) {
            add(SkillRowAction("Share with agents\u2026", "Pick the installed agents to share this skill with", ActionGroup.MUTATION) { shareSkill(row) })
            if (canRestoreBackup(row)) {
                add(SkillRowAction("Restore Backup\u2026", "Restore a backup after reviewing its impact", ActionGroup.HISTORY) { restoreBackup(row) })
            }
            val failed = retryFailedTargetIds(row)
            if (failed.isNotEmpty()) add(SkillRowAction("Retry Failed Targets (${failed.size})", "Re-plan only failed targets", ActionGroup.RETRY) {
                retryFailedTargets(row)
            })
        } else {
            val agentId = ownerOf(row, row.source)
            // A shared skill has nothing to move; differing copies are resolved from the shared skill.
            if (sharedSourceOf(row) != null) {
                identicalCopyAction(row, row.source)?.let(::add)
            } else if (agentId != null && agentId in syncTargetIds()) {
                add(SkillRowAction("Move to Shared & Share…", "Move this skill into the shared folder and choose which agents get it", ActionGroup.MUTATION) { promoteSkill(row) })
            }
        }
    }

    /** Vendor-provided copies can be promoted too (the dialog warns); only overwriting one stays blocked. */
    internal fun versionAction(row: SkillOccurrenceRow, sides: VersionSides) = SkillRowAction(
        "Resolve Conflict…",
        "Compare this skill with another version and decide which one to keep",
        ActionGroup.MUTATION,
    ) { resolveVersions(row, sides) }

    internal fun sideOf(row: SkillOccurrenceRow, source: SkillSource): VersionSide? {
        val path = runCatching { Path.of(source.path).toAbsolutePath().normalize() }.getOrNull() ?: return null
        if (source.shared) return VersionSide(null, path)
        val owner = ownerOf(row, source)?.takeIf { it in syncTargetIds() } ?: return null
        return VersionSide(owner, path, system = source.system)
    }

    /**
     * What the comparison dialog shows: always the opened skill on the left, against the shared source
     * when it is an agent copy that has one, against its differing agent copies when it is the shared
     * source, otherwise against the other copies. Null when there is nothing to compare with.
     */
    internal fun versionSides(row: SkillOccurrenceRow, preferredAgentId: String? = null): VersionSides? {
        val current = sideOf(row, row.source) ?: return null
        val sources = row.skill.sources.filter { it.scope == row.source.scope }
        val canonical = sources.firstOrNull { it.shared }
        val candidates = when {
            row.source.shared -> sources.filter { !it.shared }
            // The shared version first, then every other copy: the opened skill is always what they are compared with.
            canonical != null -> listOf(canonical) + sources.filter { !it.shared }
            else -> sources.filter { !it.shared }
        }
        // Only real differences are worth comparing: identical copies, and folders that are just a link into
        // another skill (their content is that skill, already listed), never become a candidate.
        val linkPaths = snapshot()?.sourceStats.orEmpty().filterValues { it.isLink }.keys
        val others = candidates
            .filter { it.path !in linkPaths && it.fingerprint != row.source.fingerprint }
            .mapNotNull { sideOf(row, it) }
            .filter { it.path != current.path }
            .distinctBy { it.path }
        return others.takeIf { it.isNotEmpty() }?.let { VersionSides(current, it, preferredAgentId, sharedExists = canonical != null) }
    }

    /** The shared source of the opened skill (in the opened scope), if it has one. */
    private fun sharedSourceOf(row: SkillOccurrenceRow): SkillSource? =
        row.skill.sources.firstOrNull { it.shared && it.scope == row.source.scope }

    /** The agent whose own skill directory [source] is; the same strict rule as the clean-up. */
    private fun strictOwnerOf(row: SkillOccurrenceRow, source: SkillSource): String? {
        val listedUnder = row.skill.sources.filter { it.path == source.path }.mapNotNull { it.agentId }.distinct()
        return owningAgentStrict(source.path, listedUnder, source.scope, row.context.project)
    }

    /** True for a symlink or junction (the stats say so); such an entry is never a real copy. */
    private fun isLinkSource(source: SkillSource): Boolean = snapshot()?.sourceStats?.get(source.path)?.isLink == true

    /**
     * [source] as a redundant entry of the opened skill's shared source, when it is one: an agent that reads the
     * shared folder itself and keeps a link to it or an identical copy. A copy that differs is a conflict, handled
     * by Resolve Conflict, never redundant.
     */
    private fun redundantEntry(row: SkillOccurrenceRow, source: SkillSource): RedundantEntry? {
        val shared = sharedSourceOf(row) ?: return null
        if (source.shared || source.system || source.scope != shared.scope) return null
        val link = isLinkSource(source)
        if (!link && (source.fingerprint == null || source.fingerprint != shared.fingerprint)) return null
        val agentId = strictOwnerOf(row, source)?.takeIf { it in AgentCapabilityRegistry.agentIdsSupportingSharedSkills() } ?: return null
        return RedundantEntry(agentId, source, link)
    }

    /** Empty unless [row] is the shared source. */
    internal fun redundantEntries(row: SkillOccurrenceRow): List<RedundantEntry> =
        if (!row.source.shared) emptyList()
        else row.skill.sources.distinctBy { it.path }.mapNotNull { redundantEntry(row, it) }.sortedBy { it.agentId }

    /**
     * "Remove copy" for an agent that cannot read the shared folder: its identical real copy of the opened skill's
     * shared source is replaced by a link to it (the ordinary share operation, so the plan review and Undo apply).
     * Null when there is no shared source, the agent has no sync adapter, the copy is not identical, or links are not possible.
     */
    internal fun replaceCopyAction(row: SkillOccurrenceRow, agentId: String, target: ObservedSkillTarget?, identical: Boolean): SkillRowAction? {
        if (sharedSourceOf(row) == null || !identical || agentId !in syncTargetIds() || !canReplaceCopyWithLink(agentId)) return null
        if (target != null && (target.requestedMode != SkillSyncMode.SYMLINK || target.availableLinkMode == null)) return null
        return SkillRowAction(
            "Remove copy",
            "Replace ${displayName(agentId)}'s copy with a link to the shared skill",
            ActionGroup.MUTATION,
        ) { startSharingSkill(row, agentId) }
    }

    /** Remove copy for an identical copy of the shared source: dropped when the agent reads the shared folder, else replaced by a link. */
    internal fun identicalCopyAction(row: SkillOccurrenceRow, source: SkillSource): SkillRowAction? {
        val shared = sharedSourceOf(row) ?: return null
        if (source.shared || source.system || isLinkSource(source)) return null
        redundantEntry(row, source)?.let { return removeRedundantAction(row, it) }
        if (source.fingerprint == null || source.fingerprint != shared.fingerprint) return null
        val agentId = strictOwnerOf(row, source) ?: return null
        val target = snapshot()?.targetStatuses?.get(row.skill.identity.id)?.firstOrNull { it.agentId == agentId }
        return replaceCopyAction(row, agentId, target, true)
    }

    internal fun removeRedundantAction(row: SkillOccurrenceRow, entry: RedundantEntry) = SkillRowAction(
        "Remove ${entry.noun}",
        "Remove ${displayName(entry.agentId)}'s ${entry.noun}" + if (entry.link) "" else " (backed up first)",
        ActionGroup.MUTATION,
    ) { removeRedundantCopy(row, entry.agentId) }

    /** "Redundant links", "Redundant copies" or both, for the section that lists [entries]. */
    internal fun redundantTitle(entries: List<RedundantEntry>): String = when {
        entries.all { it.link } -> "Redundant links"
        entries.none { it.link } -> "Redundant copies"
        else -> "Redundant links and copies"
    }

    /** The agent a source directory belongs to; discovery may list one folder under every agent that scans it. */
    internal fun ownerOf(row: SkillOccurrenceRow, source: SkillSource): String? {
        val candidates = row.skill.sources.filter { it.path == source.path && it.agentId != null }.mapNotNull { it.agentId }.distinct()
        return if (candidates.size <= 1) candidates.firstOrNull() ?: source.agentId
        else owningAgent(source.path, candidates, row.source.scope, row.context.project) ?: source.agentId
    }

    internal fun copiedInSync(skillId: String, targetAgentId: String, fingerprint: String?): Boolean {
        val skill = snapshot()?.skills.orEmpty().firstOrNull { it.identity.id == skillId } ?: return false
        val canonicalFingerprint = skill.sources.firstOrNull { it.shared }?.fingerprint
        val targetFingerprint = fingerprint ?: skill.sources.firstOrNull { it.agentId == targetAgentId }?.fingerprint
        return canonicalFingerprint != null && canonicalFingerprint == targetFingerprint
    }

    internal fun managedActions(row: SkillOccurrenceRow, agentId: String): List<SkillRowAction> {
        val target = snapshot()?.targetStatuses?.get(row.skill.identity.id)?.firstOrNull { it.agentId == agentId }
        val inSync = target?.status == SkillTargetStatus.LINKED ||
            (target?.status == SkillTargetStatus.COPIED && copiedInSync(row.skill.identity.id, agentId, target.fingerprint))
        val repair = target?.status == SkillTargetStatus.BROKEN_LINK || target?.status == SkillTargetStatus.MISSING_SOURCE
        return listOf(
            SkillRowAction(if (inSync) "In sync" else if (repair) "Repair" else "Resync",
                if (inSync) "This target already matches the shared source" else if (repair) "Recreate this broken target after reviewing the plan" else "Refresh this target after reviewing the plan",
                ActionGroup.MUTATION, !inSync) { resyncSkill(row, agentId) },
            SkillRowAction("Stop Sharing", "Remove this target (after a backup)", ActionGroup.MUTATION) { stopSharingSkill(row, agentId) },
        )
    }
}
