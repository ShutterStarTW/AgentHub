package com.shutterstar.agenthub.environment.skills.sync

import com.shutterstar.agenthub.environment.skills.discovery.SharedSkillProvider
import com.shutterstar.agenthub.environment.skills.model.AgentSkill
import com.shutterstar.agenthub.environment.skills.model.SkillConsistency
import com.shutterstar.agenthub.environment.skills.model.SkillIdentity
import com.shutterstar.agenthub.environment.skills.model.SkillScope
import com.shutterstar.agenthub.environment.skills.model.SkillSource
import com.shutterstar.agenthub.environment.skills.sync.model.SkillSyncTarget
import com.shutterstar.agenthub.environment.skills.sync.persistence.SkillOwnershipStateService
import com.shutterstar.agenthub.environment.skills.sync.persistence.SkillSyncAuditStateService
import com.shutterstar.agenthub.environment.skills.sync.persistence.SkillSyncSettingsStateService
import com.shutterstar.agenthub.projects.model.DiscoveredProject
import com.shutterstar.agenthub.writeSkillMd
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class SkillSyncSourceNotesTest {
    @TempDir
    lateinit var root: Path

    private fun service() = SkillSyncApplicationService(
        targets = mapOf("claude" to Target(root.resolve("claude"))),
        backupRoot = root.resolve("backups"),
        ownershipStore = SkillOwnershipStateService(),
        auditTrail = SkillSyncAuditStateService(),
        settings = SkillSyncSettingsStateService(),
        sharedSkillDirectory = SharedSkillProvider(root),
        operationId = { "operation" },
    )

    private fun shared(content: String): AgentSkill {
        val directory = writeSkillMd(root.resolve("shared/review"), content)
        return AgentSkill(
            SkillIdentity("review"), "review", null, SkillScope.GLOBAL,
            listOf(SkillSource(null, directory.toString(), SkillScope.GLOBAL, true, "fixture", "Review")),
            emptySet(), SkillConsistency.SINGLE_SOURCE,
        )
    }

    @Test fun `sharing a skill that points outside its folder carries a note into the preview`() {
        val skill = shared("---\nname: review\ndescription: d\n---\nSee `../references/checklist.md` first.")

        val prepared = service().prepareShare(skill, "claude", SkillScope.GLOBAL, null)

        assertTrue(prepared.planResult.plan.steps.isNotEmpty())
        assertEquals(1, prepared.sourceNotes.size)
        assertTrue(prepared.sourceNotes.single().contains("../references/checklist.md"))
    }

    @Test fun `a self-contained skill carries no note`() {
        val skill = shared("---\nname: review\ndescription: d\n---\nSee references/checklist.md first.")

        val prepared = service().prepareShare(skill, "claude", SkillScope.GLOBAL, null)

        assertTrue(prepared.planResult.plan.steps.isNotEmpty())
        assertTrue(prepared.sourceNotes.isEmpty())
    }

    @Test fun `nothing is noted when the plan writes nothing`() {
        val skill = shared("---\nname: review\ndescription: d\n---\nSee `../references/checklist.md` first.")

        // Freebuff reads the shared folder itself: there is nothing to copy or link.
        val prepared = service().prepareShare(skill, "freebuff", SkillScope.GLOBAL, null)

        assertTrue(prepared.planResult.plan.steps.isEmpty())
        assertTrue(prepared.sourceNotes.isEmpty())
    }

    private class Target(private val root: Path, override val agentId: String = "claude") : SkillSyncTarget {
        override fun globalSkillDirectory(): Path = root

        override fun projectSkillDirectory(project: DiscoveredProject): Path = root

        override fun supportsLinkedSkills(): Boolean = false
    }
}
