package com.shutterstar.agenthub.environment.skills.ui

import com.shutterstar.agenthub.environment.skills.model.AgentSkill
import com.shutterstar.agenthub.environment.skills.model.SkillConsistency
import com.shutterstar.agenthub.environment.skills.model.SkillIdentity
import com.shutterstar.agenthub.environment.skills.model.SkillScope
import com.shutterstar.agenthub.environment.skills.model.SkillSource
import com.shutterstar.agenthub.environment.skills.sync.model.EffectiveSyncMode
import com.shutterstar.agenthub.environment.skills.sync.model.SkillTargetStatus
import com.shutterstar.agenthub.environment.skills.sync.planning.ObservedSkillTarget
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

class SkillActionModelTest {
    private val scope = SkillScope.GLOBAL
    private val shared = SkillSource(null, "/home/user/.agents/skills/humanizer", scope, shared = true, fingerprint = "fp")
    private val claudeCopy = SkillSource("claude", "/home/user/.claude/skills/humanizer", scope, shared = false, fingerprint = "fp")
    private val skill = AgentSkill(
        SkillIdentity("humanizer"), "humanizer", null, scope, listOf(shared, claudeCopy), setOf("claude"), SkillConsistency.IDENTICAL,
    )

    private fun snapshot(backupSkillIds: Set<String> = emptySet()) =
        SkillBrowserSnapshot(SkillBrowserContext(scope), listOf(skill), backupSkillIds = backupSkillIds)

    private fun rows(snapshot: SkillBrowserSnapshot) = SkillBrowserModel.rows(snapshot)

    private fun model(
        snapshot: SkillBrowserSnapshot?,
        startSharing: (SkillOccurrenceRow, String) -> Unit = { _, _ -> },
        syncTargets: Set<String> = emptySet(),
        canLink: Boolean = true,
        manageExisting: Boolean = false,
        hasBackups: Boolean = false,
        hasHistory: Boolean = false,
        failedTargets: Set<String> = emptySet(),
    ) = SkillActionModel(
        snapshot = { snapshot },
        openSkill = {},
        revealSkill = {},
        shareSkill = {},
        startSharingSkill = startSharing,
        promoteSkill = {},
        resyncSkill = { _, _ -> },
        stopSharingSkill = { _, _ -> },
        removeRedundantCopy = { _, _ -> },
        resolveVersions = { _, _ -> },
        owningAgent = { _, candidates, _, _ -> candidates.firstOrNull() },
        owningAgentStrict = { _, candidates, _, _ -> candidates.firstOrNull() },
        hasHistory = { hasHistory },
        restoreBackup = {},
        hasBackups = { hasBackups },
        retryFailedTargetIds = { failedTargets },
        retryFailedTargets = {},
        syncTargetIds = { syncTargets },
        canReplaceCopyWithLink = { canLink },
        displayName = { it },
        manageExistingTargets = { manageExisting },
    )

    private fun action(label: String, group: ActionGroup = ActionGroup.MUTATION) = SkillRowAction(label, label, group) {}

    @Test fun `an identical copy of an agent that cannot read the shared folder offers Remove copy that starts sharing with it`() {
        val snapshot = snapshot()
        val started = mutableListOf<String>()
        val model = model(snapshot, startSharing = { _, agentId -> started += agentId }, syncTargets = setOf("claude"))
        val claudeRow = rows(snapshot).single { it.source.agentId == "claude" }

        model.primaryActions(claudeRow).single { it.label == "Remove copy" }.perform()

        assertEquals(listOf("claude"), started)
    }

    @Test fun `no Remove copy is offered when the agent cannot be given a link`() {
        val snapshot = snapshot()
        val model = model(snapshot, syncTargets = setOf("claude"), canLink = false)
        val claudeRow = rows(snapshot).single { it.source.agentId == "claude" }

        assertTrue(model.primaryActions(claudeRow).none { it.label == "Remove copy" })
    }

    @Test fun `no Remove copy is offered for an agent without a sync adapter`() {
        val snapshot = snapshot()
        val model = model(snapshot, syncTargets = emptySet())
        val claudeRow = rows(snapshot).single { it.source.agentId == "claude" }

        assertTrue(model.primaryActions(claudeRow).none { it.label == "Remove copy" })
    }

    @Test fun `Remove copy goes right before Stop Sharing, or last when there is none`() {
        val model = model(null)
        val resync = action("Resync")
        val stop = action("Stop Sharing")
        val remove = action("Remove copy")

        assertEquals(listOf("Resync", "Remove copy", "Stop Sharing"), model.withRemoveCopy(listOf(resync, stop), remove).map { it.label })
        assertEquals(listOf("Resync", "Remove copy"), model.withRemoveCopy(listOf(resync), remove).map { it.label })
        assertEquals(listOf("Resync", "Stop Sharing"), model.withRemoveCopy(listOf(resync, stop), null).map { it.label })
    }

    @Test fun `a shared skill offers Restore Backup only when a backup exists`() {
        val withBackup = snapshot(backupSkillIds = setOf("humanizer"))
        val sharedRow = rows(withBackup).single { it.source.shared }
        val withoutBackup = snapshot()

        assertTrue(model(withBackup).primaryActions(sharedRow).any { it.label.startsWith("Restore Backup") })
        assertTrue(model(withoutBackup).primaryActions(sharedRow).none { it.label.startsWith("Restore Backup") })
        assertTrue(model(withoutBackup, hasBackups = true).primaryActions(sharedRow).any { it.label.startsWith("Restore Backup") })
    }

    @Test fun `failed targets add a Retry action that shows their count`() {
        val snapshot = snapshot()
        val sharedRow = rows(snapshot).single { it.source.shared }

        val retry = model(snapshot, failedTargets = setOf("claude", "codex")).primaryActions(sharedRow)
            .single { it.group == ActionGroup.RETRY }

        assertEquals("Retry Failed Targets (2)", retry.label)
        assertTrue(model(snapshot).primaryActions(sharedRow).none { it.group == ActionGroup.RETRY })
    }

    @Test fun `the History page exists only with history or a backup to restore`() {
        val snapshot = snapshot()
        val sharedRow = rows(snapshot).single { it.source.shared }

        assertFalse(model(snapshot).hasHistoryPage(sharedRow))
        assertTrue(model(snapshot, hasHistory = true).hasHistoryPage(sharedRow))
        assertTrue(model(snapshot, hasBackups = true).hasHistoryPage(sharedRow))
    }

    @Test fun `a copied target whose content differs from the shared source is labelled out of sync`() {
        val snapshot = snapshot()
        val sharedRow = rows(snapshot).single { it.source.shared }
        val model = model(snapshot)
        val target = ObservedSkillTarget("claude", Path.of(claudeCopy.path), SkillTargetStatus.COPIED, fingerprint = "fp")

        assertEquals("Copied", model.targetStateLabel(sharedRow, target))
        assertEquals("Copied · Out of sync", model.targetStateLabel(sharedRow, target.copy(fingerprint = "changed")))
        assertEquals("Broken link", model.targetStateLabel(sharedRow, target.copy(status = SkillTargetStatus.BROKEN_LINK)))
    }

    @Test fun `copiedInSync compares the target fingerprint with the shared source`() {
        val model = model(snapshot())

        assertTrue(model.copiedInSync("humanizer", "claude", "fp"))
        assertFalse(model.copiedInSync("humanizer", "claude", "changed"))
        assertFalse(model.copiedInSync("unknown-skill", "claude", "fp"))
        assertFalse(model(null).copiedInSync("humanizer", "claude", "fp"))
    }

    @Test fun `an existing target can be stopped only while managing existing targets is on and its ownership is unverified`() {
        val target = ObservedSkillTarget("claude", null, SkillTargetStatus.LINKED, availableLinkMode = EffectiveSyncMode.SYMLINK)

        assertTrue(model(null, manageExisting = true).canStopExisting(target))
        assertFalse(model(null, manageExisting = false).canStopExisting(target))
        assertFalse(model(null, manageExisting = true).canStopExisting(target.copy(ownershipVerified = true)))
        assertFalse(model(null, manageExisting = true).canStopExisting(target.copy(status = SkillTargetStatus.COPIED)))
        assertFalse(model(null, manageExisting = true).canStopExisting(null))
    }

    @Test fun `the redundant section is titled after what it lists`() {
        val model = model(null)
        val link = RedundantEntry("claude", claudeCopy, link = true)
        val copy = RedundantEntry("codex", claudeCopy, link = false)

        assertEquals("Redundant links", model.redundantTitle(listOf(link)))
        assertEquals("Redundant copies", model.redundantTitle(listOf(copy)))
        assertEquals("Redundant links and copies", model.redundantTitle(listOf(link, copy)))
    }
}
