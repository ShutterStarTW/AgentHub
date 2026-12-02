package com.shutterstar.agenthub.environment.skills.ui

import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.util.ui.JBUI
import com.shutterstar.agenthub.projects.ui.AgentHubUiComponents
import javax.swing.BoxLayout
import javax.swing.ButtonGroup
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JRadioButton

/**
 * The Filters popup of the Skills tab: radio groups for state, ownership and agent under the Filters button. The
 * current choices are read when the popup opens and again on every click, so each choice keeps the other two as they
 * are at that moment.
 */
internal class SkillFiltersPopup(
    private val state: () -> SkillBrowserFilter,
    private val ownership: () -> SkillOwnershipFilter,
    private val agent: () -> String?,
    private val agentIds: () -> Set<String>,
    private val displayName: (String) -> String,
    private val agentIcon: (String) -> Icon?,
    private val change: (SkillBrowserFilter, SkillOwnershipFilter, String?) -> Unit,
) {
    /**
     * Radio groups (state / ownership / agent) in a popup under the Filters button. Radios rather
     * than combo boxes: a combo's own dropdown opened from inside a popup is a second popup, and
     * clicking into it can dismiss the first. Choices apply immediately and the popup stays open.
     */
    private fun createContent(): JPanel {
        val content = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.empty(AgentHubUiComponents.PANEL_INSET)
        }
        fun <T> addGroup(
            title: String,
            options: List<Triple<T, String, Icon?>>,
            selected: T,
            agentChoices: Boolean = false,
            choose: (T) -> Unit,
        ) {
            content.add(AgentHubUiComponents.filterGroupHeader(title, first = content.componentCount == 0))
            val group = ButtonGroup()
            options.forEach { (value, label, icon) ->
                val radio = JRadioButton(label, value == selected).apply { addActionListener { choose(value) } }
                group.add(radio)
                content.add(if (agentChoices) {
                    AgentHubUiComponents.agentChoiceRow(radio, label, icon)
                } else {
                    AgentHubUiComponents.filterChoiceRow(radio)
                })
            }
        }
        addGroup(
            "State",
            SkillBrowserFilter.entries.map { Triple<SkillBrowserFilter, String, Icon?>(it, it.label, null) },
            state(),
        ) { change(it, ownership(), agent()) }
        addGroup(
            "Ownership",
            SkillOwnershipFilter.entries.map { Triple<SkillOwnershipFilter, String, Icon?>(it, it.label, null) },
            ownership(),
        ) { change(state(), it, agent()) }
        addGroup(
            "Agent",
            listOf(Triple<String?, String, Icon?>(null, "All agents", null)) +
                agentIds().map { Triple<String?, String, Icon?>(it, displayName(it), agentIcon(it)) },
            agent(),
            agentChoices = true,
        ) { change(state(), ownership(), it) }
        return content
    }

    fun show(anchor: JComponent) {
        val content = createContent()
        JBPopupFactory.getInstance()
            .createComponentPopupBuilder(content, null)
            .setRequestFocus(true)
            .setResizable(false)
            .setMovable(false)
            .createPopup()
            .showUnderneathOf(anchor)
    }
}
