package com.shutterstar.agenthub.environment.skills.ui

import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.shutterstar.agenthub.projects.ui.AgentHubUiComponents
import com.shutterstar.agenthub.projects.ui.ListHoverTracker
import com.shutterstar.agenthub.projects.ui.RoundedSelectionPanel
import java.awt.Component
import java.awt.FlowLayout
import java.awt.Font
import javax.swing.Icon
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JMenu
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.ListCellRenderer

/** The look of one skill row in the list: title, context, agent icons and state. */
internal class SkillOccurrenceRenderer(
    private val hover: ListHoverTracker,
    private val agentIcon: (String) -> Icon?,
    private val displayName: (String) -> String,
) : ListCellRenderer<SkillOccurrenceRow> {
    override fun getListCellRendererComponent(list: JList<out SkillOccurrenceRow>, value: SkillOccurrenceRow, index: Int, selected: Boolean, focus: Boolean): Component {
        val colors = AgentHubUiComponents.rowTextColors(list.foreground, selected)
        val content = AgentHubUiComponents.verticalBox(opaque = false, border = AgentHubUiComponents.listRowBorder())
        // A vendor-shipped/synced (system) occurrence is muted - same layout, lower contrast
        // and no bold weight - so it reads as second-tier without being hidden outright.
        val muted = value.source.system
        content.add(JBLabel(value.title).apply {
            putClientProperty("html.disable", true)
            font = if (muted) font else font.deriveFont(Font.BOLD)
            foreground = if (muted) colors.secondaryForeground else colors.foreground
        })
        content.add(JBLabel("${value.contextLabel} · ${value.sourceLabel}").apply {
            putClientProperty("html.disable", true)
            foreground = colors.secondaryForeground
        })
        val status = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(AgentHubUiComponents.SMALL_GAP), 0)).apply { isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT }
        // The shared/canonical source's own agentId is null, so it would otherwise be the only
        // row with no icon at all here - a dedicated glyph marks it instead of leaving it blank.
        if (value.source.shared) {
            status.add(JLabel(AgentHubUiComponents.sharedSkillIcon).apply {
                toolTipText = "Shared source"
                accessibleContext.accessibleName = "Shared source"
            })
        }
        value.agentIds.forEach { id -> status.add(JLabel(agentIcon(id)).apply {
            toolTipText = displayName(id)
            accessibleContext.accessibleName = displayName(id)
        }) }
        status.add(JBLabel(value.stateLabel).apply {
            foreground = colors.secondaryForeground
        })
        content.add(status)
        return RoundedSelectionPanel.wrap(content).apply {
            background = list.background
            selectionColor = AgentHubUiComponents.rowHighlight(selected, hover.isHovered(index))
            selectionArc = JBUI.scale(AgentHubUiComponents.SELECTION_ARC)
            selectionInsets = AgentHubUiComponents.listSelectionInsets()
        }
    }
}

/** The right-click menu of a skill row: its actions and, for a shared skill, the managed agents. */
internal class SkillContextMenu(
    private val actionModel: SkillActionModel,
    private val managedTargetIds: (SkillOccurrenceRow) -> Set<String>,
    private val repairAllSkill: (SkillOccurrenceRow) -> Unit,
    private val displayName: (String) -> String,
    private val agentIcon: (String) -> Icon?,
) {
    fun create(row: SkillOccurrenceRow): JPopupMenu = JPopupMenu().apply {
        var previousGroup: ActionGroup? = null
        actionModel.primaryActions(row).forEach { action ->
            if (previousGroup != null && previousGroup != action.group) addSeparator()
            previousGroup = action.group
            add(JMenuItem(action.label).apply {
                isEnabled = action.enabled
                toolTipText = action.tooltip
                addActionListener { action.perform() }
            })
        }
        addSeparator()
        add(JMenuItem("Copy source path").apply {
            addActionListener { com.shutterstar.agenthub.projects.ui.AgentHubFileActions.copyPath(row.source.path) }
        })
        if (row.source.shared) {
            val managed = managedTargetIds(row).sorted()
            if (managed.isNotEmpty()) {
                addSeparator()
                add(JMenu("Managed agents").apply {
                    managed.forEach { agentId ->
                        add(JMenu(displayName(agentId)).apply {
                            icon = agentIcon(agentId)
                            actionModel.managedActions(row, agentId).forEach { action ->
                                add(JMenuItem(action.label).apply {
                                    isEnabled = action.enabled
                                    toolTipText = action.tooltip
                                    addActionListener { action.perform() }
                                })
                            }
                        })
                    }
                    addSeparator()
                    add(JMenuItem("Repair All").apply { addActionListener { repairAllSkill(row) } })
                })
            }
        }
    }
}
