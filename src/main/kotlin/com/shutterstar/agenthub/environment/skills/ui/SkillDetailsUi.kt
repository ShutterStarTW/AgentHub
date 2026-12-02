package com.shutterstar.agenthub.environment.skills.ui

import com.intellij.icons.AllIcons
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import com.shutterstar.agenthub.projects.ui.AgentHubUiComponents
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Font
import java.awt.Rectangle
import java.awt.event.ActionEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.nio.file.Path
import javax.swing.AbstractAction
import javax.swing.BoxLayout
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.KeyStroke
import javax.swing.Scrollable
import javax.swing.SwingUtilities
import javax.swing.UIManager
import javax.swing.text.DefaultCaret

/**
 * The Swing building blocks of the detail pages: a scrolling page, text rows, file links, section titles and action
 * button rows. Nothing here reads the skill list or the snapshot.
 */
internal class SkillDetailsUi(
    private val openSkill: (Path) -> Unit,
    private val revealSkill: (Path) -> Unit,
) {
    fun scrollPage(content: JComponent): JComponent =
        JBScrollPane(object : JPanel(BorderLayout()), Scrollable {
            override fun getPreferredScrollableViewportSize(): Dimension = preferredSize

            override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int =
                JBUI.scale(16)

            override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int =
                visibleRect.height - JBUI.scale(16)

            override fun getScrollableTracksViewportWidth(): Boolean = true

            override fun getScrollableTracksViewportHeight(): Boolean = false
        }.apply { add(content, BorderLayout.NORTH) }).apply {
            border = JBUI.Borders.empty()
            viewportBorder = JBUI.Borders.empty()
        }

    fun pageColumn(): JPanel = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        border = JBUI.Borders.empty(
            AgentHubUiComponents.CONTROL_GAP,
            AgentHubUiComponents.TEXT_LEFT_INSET,
            AgentHubUiComponents.PANEL_INSET,
            AgentHubUiComponents.PANEL_INSET,
        )
    }

    fun addText(column: JPanel, value: String, muted: Boolean = false) {
        column.add(textArea(value).apply {
            if (muted) foreground = JBColor.GRAY
            border = JBUI.Borders.emptyBottom(AgentHubUiComponents.CONTROL_GAP)
            alignmentX = Component.LEFT_ALIGNMENT
        })
    }

    fun addSingleLineText(column: JPanel, value: String, muted: Boolean = false) {
        column.add(AgentHubUiComponents.singleLineText(value).apply {
            if (muted) foreground = JBColor.GRAY
            border = JBUI.Borders.emptyBottom(AgentHubUiComponents.CONTROL_GAP)
        })
    }

    fun addFile(column: JPanel, sourcePath: String, relativePath: String) {
        val root = runCatching { Path.of(sourcePath).normalize() }.getOrNull() ?: return
        val file = runCatching { root.resolve(relativePath).normalize() }.getOrNull() ?: return
        if (!file.startsWith(root) || file == root) return
        column.add(com.shutterstar.agenthub.projects.ui.FocusableFileLink(".\\${relativePath.replace('/', '\\')}").apply {
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            isFocusable = true
            foreground = JBUI.CurrentTheme.Link.Foreground.ENABLED
            accessibleContext.accessibleName = "Open $file"
            com.shutterstar.agenthub.projects.ui.RowContextMenus.install(this,
                selectedBounds = { java.awt.Rectangle(0, 0, width, height) }, selectAt = { true },
                menu = { JPopupMenu().apply {
                    add(JMenuItem("Open").apply { addActionListener { openSkill(file) } })
                    add(JMenuItem("Reveal in Files").apply { addActionListener { revealSkill(file) } })
                    add(JMenuItem("Copy Path").apply { addActionListener { com.shutterstar.agenthub.projects.ui.AgentHubFileActions.copyPath(file.toString()) } })
                } },
            )
            toolTipText = "Double-click to open $file"
            border = JBUI.Borders.emptyBottom(AgentHubUiComponents.CONTROL_GAP)
            alignmentX = Component.LEFT_ALIGNMENT
            inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "open-skill-file")
            actionMap.put("open-skill-file", object : AbstractAction() {
                override fun actionPerformed(event: ActionEvent) = openSkill(file)
            })
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(event: MouseEvent) {
                    if (SwingUtilities.isLeftMouseButton(event) && event.clickCount == 2) openSkill(file)
                }
            })
        })
    }

    fun addSection(column: JPanel, title: String, topGap: Int = AgentHubUiComponents.CONTROL_GAP) {
        column.add(JBLabel(title).apply {
            font = font.deriveFont(Font.BOLD)
            alignmentX = Component.LEFT_ALIGNMENT
            border = JBUI.Borders.empty(topGap, 0, AgentHubUiComponents.CONTROL_GAP, 0)
        })
    }

    fun addDetailDivider(column: JPanel, dotted: Boolean = false) {
        column.add(AgentHubUiComponents.detailDivider(dotted))
    }

    /** Buttons whose label already says everything get no hover. */
    private fun hoverText(action: SkillRowAction): String? =
        action.tooltip.takeUnless { action.label in SELF_EXPLAINING_ACTIONS }

    /** File actions stay compact at every width; tooltips and accessible names retain their labels. */
    fun buttonRow(actions: List<SkillRowAction>): JPanel =
        WrappingButtonRow.of(AgentHubUiComponents.SMALL_GAP) {
            actions.forEach { action ->
                val button = JButton(action.label).apply {
                    isEnabled = action.enabled
                    toolTipText = hoverText(action)
                    addActionListener { action.perform() }
                }
                val icon = if (action.group == ActionGroup.FILE) fileActionIcon(action.label) else null
                if (icon != null) {
                    button.text = ""
                    button.icon = icon
                    button.toolTipText = "${action.label}: ${action.tooltip}"
                    button.accessibleContext.accessibleName = action.label
                }
                add(button)
            }
        }

    private fun fileActionIcon(label: String): Icon? = when (label) {
        "Open SKILL.md" -> AllIcons.Actions.EditSource
        "Reveal in Files" -> AllIcons.Nodes.Folder
        else -> null
    }

    companion object {
        private val SELF_EXPLAINING_ACTIONS = setOf("Go to skill", "Share with agents…", "Start Sharing", "Stop Sharing")

        fun textArea(value: String) = com.shutterstar.agenthub.projects.ui.WidthAwareTextArea().apply {
            // Static detail text must not scroll its page to the end when it is populated.
            (caret as DefaultCaret).updatePolicy = DefaultCaret.NEVER_UPDATE
            text = value
            isEditable = false
            lineWrap = true
            wrapStyleWord = true
            isOpaque = false
            font = UIManager.getFont("Label.font")
            foreground = JBColor.foreground()
        }
    }
}
