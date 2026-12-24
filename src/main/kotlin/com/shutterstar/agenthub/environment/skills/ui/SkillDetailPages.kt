package com.shutterstar.agenthub.environment.skills.ui

import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.shutterstar.agenthub.environment.skills.discovery.SkillLintSeverity
import com.shutterstar.agenthub.environment.skills.model.SkillScope
import com.shutterstar.agenthub.environment.skills.model.SkillSource
import com.shutterstar.agenthub.environment.skills.sync.model.SkillSyncMode
import com.shutterstar.agenthub.environment.skills.sync.model.SkillTargetStatus
import com.shutterstar.agenthub.environment.skills.sync.model.SyncOwner
import com.shutterstar.agenthub.environment.skills.sync.planning.ObservedSkillTarget
import com.shutterstar.agenthub.projects.ui.AgentHubUiComponents
import com.shutterstar.agenthub.projects.ui.AgentHubUiFormat
import java.awt.BorderLayout
import java.awt.Component
import java.awt.FlowLayout
import java.awt.Font
import java.nio.file.Path
import javax.swing.Box
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel

/**
 * The three detail pages of a skill occurrence: Overview (location, files, redundant and additional sources), Agents
 * (who gets the skill and how) and History (what was done to it, with Undo). [snapshot] is read on every call because
 * the panel replaces it on each refresh.
 */
internal class SkillDetailPages(
    private val ui: SkillDetailsUi,
    private val actionModel: SkillActionModel,
    private val snapshot: () -> SkillBrowserSnapshot?,
    private val goToSource: (SkillOccurrenceRow, SkillSource) -> Unit,
    private val openSkill: (Path) -> Unit,
    private val revealSkill: (Path) -> Unit,
    private val startSharingSkill: (SkillOccurrenceRow, String) -> Unit,
    private val historyEntries: (SkillOccurrenceRow) -> List<SkillHistoryItem>,
    private val undoOperation: (String) -> Unit,
    private val managedTargetIds: (SkillOccurrenceRow) -> Set<String>,
    private val repairAllSkill: (SkillOccurrenceRow) -> Unit,
    private val syncTargetIds: () -> Set<String>,
    private val displayName: (String) -> String,
    private val agentIcon: (String) -> Icon?,
) {
    /** What the skill is, where it lives, and the two or three things you can do with it. */
    fun overviewPage(row: SkillOccurrenceRow): JComponent {
        val column = ui.pageColumn()
        row.skill.description?.takeIf(String::isNotBlank)?.let {
            ui.addText(column, it.take(2000))
            ui.addDetailDivider(column)
        }
        if (row.skill.disabledAgents.isNotEmpty()) {
            ui.addText(column, "Disabled for: ${row.skill.disabledAgents.map { displayName(it) }.sorted().joinToString()}")
        }
        ui.addSection(column, "Location", topGap = 0)
        ui.addSingleLineText(column, row.source.path)
        val actions = ui.buttonRow(actionModel.primaryActions(row).filter { it.group == ActionGroup.FILE || it.group == ActionGroup.MUTATION })
        if (!row.source.shared && row.source.agentId != null && row.source.agentId !in syncTargetIds()) {
            actions.add(JBLabel("Sync adapter not available").apply {
                foreground = JBColor.GRAY
                toolTipText = "This source remains read-only until a sync adapter is available"
            })
        }
        column.add(actions)
        val notes = snapshot()?.sourceLint?.get(row.source.path).orEmpty()
        if (notes.isNotEmpty()) {
            ui.addDetailDivider(column)
            ui.addSection(column, "Format notes", topGap = 0)
            notes.forEach { note ->
                val prefix = if (note.severity == SkillLintSeverity.WARNING) "Warning: " else "Note: "
                ui.addText(column, prefix + note.message, muted = note.severity == SkillLintSeverity.INFO)
            }
        }
        val files = snapshot()?.sourceFiles?.get(row.source.path).orEmpty()
        val sourceStat = snapshot()?.sourceStats?.get(row.source.path)
        if (files.isNotEmpty() || sourceStat != null) {
            ui.addDetailDivider(column)
            ui.addSection(column, "Files (scripts are never run by AgentHub)", topGap = 0)
            files.forEach { ui.addFile(column, row.source.path, it) }
            sourceStat?.let { stat ->
                ui.addText(column, statSuffix(stat).trimStart('\n'))
                if (stat.fileCount > files.size || files.size >= 200 || stat.truncated) {
                    ui.addText(column, "File list shows up to 200 files within 4 levels; the count includes up to 12 levels.")
                }
            }
        }
        // A linked location (junction/symlink into the shared source) isn't itself content - it's
        // just where an agent finds the real source. Listing all of them here for a skill shared
        // with many agents would just repeat the canonical source's own file count/size N times;
        // that per-agent coverage already belongs to the Agents page. Only a stat computation that
        // couldn't run (null) stays visible rather than risk hiding a genuine source. The source
        // already shown above under "Location" is excluded too - this section is for whatever
        // *else* exists, not a second listing of the skill the user is already looking at.
        // Redundant links/copies get their own section (with a way to remove them), above the sources.
        val redundant = actionModel.redundantEntries(row)
        if (redundant.isNotEmpty()) {
            ui.addDetailDivider(column)
            ui.addSection(column, actionModel.redundantTitle(redundant), topGap = 0)
            redundant.forEachIndexed { index, entry ->
                if (index > 0) ui.addDetailDivider(column, dotted = true)
                addRedundantEntry(column, row, entry)
            }
        }
        val redundantPaths = redundant.mapTo(mutableSetOf()) { it.source.path }
        val additionalSources = row.skill.sources.filter { it.scope == row.source.scope }.distinctBy { it.path }
            .filterNot { it.path == row.source.path || it.path in redundantPaths }
            .filterNot { source -> snapshot()?.sourceStats?.get(source.path)?.isLink == true }
        if (additionalSources.isNotEmpty()) {
            ui.addDetailDivider(column)
            ui.addSection(column, "Additional sources", topGap = 0)
            additionalSources.forEachIndexed { index, source ->
                if (index > 0) ui.addDetailDivider(column, dotted = true)
                val stat = snapshot()?.sourceStats?.get(source.path)
                val label = when {
                    source.system -> "System"
                    source.shared -> "Shared source"
                    else -> "Agent-specific"
                }
                column.add(JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
                    isOpaque = false
                    alignmentX = Component.LEFT_ALIGNMENT
                    actionModel.ownerOf(row, source)?.let { agentId ->
                        add(JBLabel(displayName(agentId), agentIcon(agentId), JLabel.LEADING).apply {
                            accessibleContext.accessibleName = displayName(agentId)
                        })
                    }
                    add(JBLabel(if (source.agentId == null) label else "· $label"))
                })
                ui.addSingleLineText(column, source.path, muted = true)
                statSuffix(stat).trimStart('\n').takeIf(String::isNotEmpty)?.let { ui.addText(column, it, muted = true) }
                val sourcePath = runCatching { Path.of(source.path) }.getOrNull()
                val sourceActions = mutableListOf(
                    SkillRowAction("Open SKILL.md", "Open this source's instructions", ActionGroup.FILE, sourcePath != null) {
                        sourcePath?.resolve("SKILL.md")?.let(openSkill)
                    },
                    SkillRowAction("Reveal in Files", "Reveal this source directory", ActionGroup.FILE, sourcePath != null) {
                        sourcePath?.let(revealSkill)
                    },
                    SkillRowAction("Go to skill", "Select this copy in the skills list", ActionGroup.FILE) { goToSource(row, source) },
                )
                // Any other copy that the opened skill is compared with gets its own way in.
                val sourceSide = actionModel.sideOf(row, source)
                if (sourceSide != null) {
                    actionModel.versionSides(row, sourceSide.agentId)?.takeIf { sides -> sides.others.any { it.path == sourceSide.path } }?.let { sides ->
                        sourceActions.add(actionModel.versionAction(row, sides))
                    }
                }
                // The counterpart of Resolve Conflict: a copy identical to the shared skill (of an agent that cannot
                // read the shared folder itself) is replaced by a link to it.
                if (row.source.shared) actionModel.identicalCopyAction(row, source)?.let(sourceActions::add)
                column.add(ui.buttonRow(sourceActions))
            }
        }
        return column
    }

    /** ", 3 files, 21.3 KB" appended to a Sources entry (link sources never reach this - see above). */
    private fun statSuffix(stat: SourceStat?): String {
        if (stat == null) return ""
        val countLabel = "${if (stat.truncated) "${stat.fileCount}+" else stat.fileCount.toString()} file${if (stat.fileCount == 1) "" else "s"}"
        return "\n$countLabel, ${AgentHubUiFormat.formatSize(stat.totalSizeBytes)}"
    }

    /** Groups agents that read the canonical directory directly; other targets retain their own status and actions. */
    fun agentsPage(row: SkillOccurrenceRow): JComponent {
        val column = ui.pageColumn()
        val observed = snapshot()?.targetStatuses?.get(row.skill.identity.id).orEmpty()
        val managedIds = managedTargetIds(row)
        // An agent that reads the shared folder yet keeps its own link/copy is observed as NATIVE, but is not
        // "nothing to manage": it gets its own block with the removal instead of joining the direct readers.
        val redundantIds = actionModel.redundantEntries(row).mapTo(mutableSetOf()) { it.agentId }
        val agentIds = (observed.map { it.agentId } + managedIds.sorted() + redundantIds.sorted()).distinct()
        val nativeIds = agentIds.filter { agentId ->
            agentId !in redundantIds && observed.any { it.agentId == agentId && it.status == SkillTargetStatus.NATIVE }
        }
        val targetIds = agentIds - nativeIds.toSet()
        if (nativeIds.isNotEmpty()) {
            ui.addSection(column, if (row.source.scope == SkillScope.GLOBAL) "Global shared skills" else "Project shared skills", topGap = 0)
            val sharedDirectory = runCatching { Path.of(row.source.path).parent?.toString() }.getOrNull()
            if (sharedDirectory != null) ui.addSingleLineText(column, sharedDirectory, muted = true)
            column.add(AgentHubUiComponents.verticalBox(opaque = false, leftAligned = true).apply {
                nativeIds.forEach { agentId ->
                    add(JLabel(displayName(agentId), agentIcon(agentId), JLabel.LEADING).apply {
                        alignmentX = Component.LEFT_ALIGNMENT
                        border = JBUI.Borders.emptyBottom(AgentHubUiComponents.SMALL_GAP)
                        accessibleContext.accessibleName = displayName(agentId)
                        toolTipText = "Reads the shared skill directly"
                    })
                }
            })
            ui.addDetailDivider(column)
        }

        // The coverage title and its actions wrap together on a narrow panel.
        val gap = JBUI.scale(AgentHubUiComponents.SMALL_GAP)
        val header = WrappingButtonRow.of(0) {
            border = JBUI.Borders.emptyBottom(AgentHubUiComponents.CONTROL_GAP)
            add(JBLabel("Agent coverage").apply { font = font.deriveFont(Font.BOLD) })
            actionModel.primaryActions(row).filter { it.group == ActionGroup.RETRY }.forEach { action ->
                add(Box.createHorizontalStrut(gap))
                add(JButton(action.label).apply {
                    toolTipText = action.tooltip
                    addActionListener { action.perform() }
                })
            }
            if (managedIds.isNotEmpty()) {
                add(Box.createHorizontalStrut(gap))
                add(JButton("Repair All").apply {
                    toolTipText = "Repair every managed agent for this skill in one pass"
                    addActionListener { repairAllSkill(row) }
                })
            }
        }
        column.add(header)
        when {
            agentIds.isEmpty() -> ui.addText(column, "No agents observed for this skill yet. Use Share with agents\u2026 to add some.")
            targetIds.isEmpty() -> ui.addText(column, "No links or copies to manage. The agents above read the shared skills directly.")
            else -> targetIds.forEachIndexed { index, agentId ->
                if (index > 0) ui.addDetailDivider(column, dotted = true)
                column.add(agentBlock(row, agentId, observed.firstOrNull { it.agentId == agentId }, agentId in managedIds))
            }
        }
        return column
    }

    private fun agentBlock(row: SkillOccurrenceRow, agentId: String, target: ObservedSkillTarget?, managed: Boolean): JComponent {
        val block = AgentHubUiComponents.verticalBox(leftAligned = true)
        fun secondary(text: String) {
            block.add(JBLabel(text).apply {
                putClientProperty("html.disable", true)
                foreground = JBColor.GRAY
                alignmentX = Component.LEFT_ALIGNMENT
                toolTipText = text
            })
        }
        val redundant = actionModel.redundantEntries(row).firstOrNull { it.agentId == agentId }
        val identicalCopy = target != null && (
            target.status == SkillTargetStatus.IDENTICAL_UNMANAGED ||
                (target.status == SkillTargetStatus.COPIED && actionModel.copiedInSync(row.skill.identity.id, agentId, target.fingerprint))
            )
        val removeCopy = actionModel.replaceCopyAction(row, agentId, target, identicalCopy)
        block.add(JPanel(BorderLayout()).apply {
            alignmentX = Component.LEFT_ALIGNMENT
            isOpaque = false
            add(JLabel(agentIcon(agentId)).apply {
                text = displayName(agentId)
                font = font.deriveFont(Font.BOLD)
            }, BorderLayout.WEST)
            val state = redundant?.let { "Redundant ${it.noun}" } ?: target?.let { actionModel.targetStateLabel(row, it) }
            state?.let { add(JBLabel(it).apply { foreground = JBColor.GRAY }, BorderLayout.EAST) }
        })
        if (redundant != null) {
            secondary("Reads the shared folder directly")
            secondary(redundant.source.path)
        } else if (target != null) {
            val ownership = when (target.owner) {
                SyncOwner.AGENTHUB -> "AgentHub-managed"
                SyncOwner.EXTERNAL -> "Externally managed"
                SyncOwner.MANUAL -> "Manual / unmanaged"
                SyncOwner.NATIVE -> "Reads shared source directly – nothing to manage"
                SyncOwner.UNKNOWN -> "Unknown ownership"
            }
            val fallback = if (target.requestedMode == SkillSyncMode.SYMLINK && target.availableLinkMode == null) {
                "Link unavailable; reviewed Copy fallback"
            } else {
                null
            }
            secondary(
                listOfNotNull(
                    target.managedMode?.name?.lowercase()?.replaceFirstChar(Char::uppercase),
                    ownership,
                    fallback,
                ).joinToString(" \u00b7 "),
            )
            target.renameCandidatePath?.let { secondary("Rename candidate: $it (review only)") }
            target.targetPath?.toString()?.let(::secondary)
        } else {
            secondary("AgentHub-managed")
        }
        if (redundant != null) {
            block.add(ui.buttonRow(listOf(actionModel.removeRedundantAction(row, redundant))).apply {
                border = JBUI.Borders.emptyTop(AgentHubUiComponents.SMALL_GAP)
            })
        } else if (managed) {
            block.add(ui.buttonRow(actionModel.withRemoveCopy(actionModel.managedActions(row, agentId), removeCopy)).apply {
                border = JBUI.Borders.emptyTop(AgentHubUiComponents.SMALL_GAP)
            })
        } else if (actionModel.canStopExisting(target)) {
            // Not created by AgentHub, but the setting lets it take the sharing away (after a backup).
            block.add(ui.buttonRow(actionModel.withRemoveCopy(actionModel.managedActions(row, agentId).filter { it.label == "Stop Sharing" }, removeCopy)).apply {
                border = JBUI.Borders.emptyTop(AgentHubUiComponents.SMALL_GAP)
            })
        } else if (removeCopy != null) {
            block.add(ui.buttonRow(listOf(removeCopy)).apply {
                border = JBUI.Borders.emptyTop(AgentHubUiComponents.SMALL_GAP)
            })
        } else if (target?.status in setOf(SkillTargetStatus.NOT_AVAILABLE, SkillTargetStatus.DIFFERENT, SkillTargetStatus.BROKEN_LINK) &&
            agentId in syncTargetIds()
        ) {
            block.add(ui.buttonRow(listOf(SkillRowAction(
                "Start Sharing",
                "Share this skill with ${displayName(agentId)}",
                ActionGroup.MUTATION,
            ) { startSharingSkill(row, agentId) })).apply {
                border = JBUI.Borders.emptyTop(AgentHubUiComponents.SMALL_GAP)
            })
        }
        return block
    }

    fun historyPage(row: SkillOccurrenceRow): JComponent {
        val column = ui.pageColumn()
        val items = historyEntries(row)
        // Restore Backup sits above the (up to 50) entries so it never needs a scroll to find.
        val actions = actionModel.primaryActions(row).filter { it.group == ActionGroup.HISTORY }
        if (actions.isNotEmpty()) {
            column.add(ui.buttonRow(actions))
            if (items.isNotEmpty()) ui.addDetailDivider(column)
        }
        if (items.isEmpty()) ui.addText(column, "No recorded changes.", muted = true)
        items.forEachIndexed { index, item ->
            if (index > 0) ui.addDetailDivider(column)
            column.add(historyEntry(item))
        }
        return column
    }

    /** One recorded operation: when / what / result, the agents it touched, and Undo while it is still reversible. */
    private fun historyEntry(item: SkillHistoryItem): JComponent {
        val entry = item.entry
        return AgentHubUiComponents.detailBlock().apply {
            add(JBLabel("${AgentHubUiFormat.dateTime.format(entry.timestamp)} · ${entry.action.label()} · ${entry.result.label()}").apply {
                font = font.deriveFont(Font.BOLD)
                alignmentX = Component.LEFT_ALIGNMENT
                border = JBUI.Borders.emptyBottom(AgentHubUiComponents.SMALL_GAP)
            })
            if (entry.affectedAgents.isNotEmpty()) {
                add(JPanel(WrapLayout(FlowLayout.LEFT, JBUI.scale(AgentHubUiComponents.CONTROL_GAP), 0, JBUI.scale(520))).apply {
                    alignmentX = Component.LEFT_ALIGNMENT
                    isOpaque = false
                    entry.affectedAgents.sorted().forEach { agentId ->
                        add(JLabel(displayName(agentId), agentIcon(agentId), JLabel.LEADING))
                    }
                })
            }
            if (item.undoable) {
                add(JButton("Undo").apply {
                    alignmentX = Component.LEFT_ALIGNMENT
                    addActionListener { undoOperation(entry.operationId) }
                })
            } else if (item.backupRemoved) {
                add(JBLabel("Undo unavailable: a backup this change needs was removed.").apply {
                    alignmentX = Component.LEFT_ALIGNMENT
                    foreground = JBColor.GRAY
                })
            }
        }
    }

    /** One redundant entry: who, what kind, where it is, and the way to remove it. */
    private fun addRedundantEntry(column: JPanel, row: SkillOccurrenceRow, entry: RedundantEntry) {
        column.add(JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
            isOpaque = false
            alignmentX = Component.LEFT_ALIGNMENT
            add(JBLabel(displayName(entry.agentId), agentIcon(entry.agentId), JLabel.LEADING).apply {
                accessibleContext.accessibleName = displayName(entry.agentId)
            })
            add(JBLabel("· Redundant ${entry.noun}"))
        })
        ui.addSingleLineText(column, entry.source.path, muted = true)
        column.add(ui.buttonRow(listOf(actionModel.removeRedundantAction(row, entry))))
    }
}
