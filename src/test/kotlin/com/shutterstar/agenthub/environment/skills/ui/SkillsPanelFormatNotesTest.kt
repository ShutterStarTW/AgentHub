package com.shutterstar.agenthub.environment.skills.ui

import com.intellij.ui.components.JBLabel
import com.intellij.ui.scale.JBUIScale
import com.shutterstar.agenthub.descendants
import com.shutterstar.agenthub.environment.skills.discovery.SkillLintFinding
import com.shutterstar.agenthub.environment.skills.discovery.SkillLintSeverity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import javax.swing.JTextArea
import javax.swing.SwingUtilities

class SkillsPanelFormatNotesTest {
    private val warning = SkillLintFinding(SkillLintSeverity.WARNING, "The description is 1100 characters; the specification allows 1024.")
    private val note = SkillLintFinding(SkillLintSeverity.INFO, "Non-standard frontmatter keys (other agents may ignore them): model.")

    private fun overviewTexts(panel: SkillsPanel) = descendants(panel).filterIsInstance<JTextArea>().map { it.text }

    @Test fun `the Overview page lists the format notes of the opened source with their severity`() {
        SwingUtilities.invokeAndWait {
            val panel = SkillsPanel({}, {}, {}, agentIcon = { null })
            val base = SkillBrowserTest.sampleSnapshot()
            val lint = base.skills.single().sources.associate { it.path to listOf(warning, note) }
            val snapshot = base.copy(sourceLint = lint)

            panel.showState(SkillBrowserState(snapshot.context, snapshot))

            assertTrue(descendants(panel).filterIsInstance<JBLabel>().any { it.text == "Format notes" })
            assertTrue("Warning: ${warning.message}" in overviewTexts(panel))
            assertTrue("Note: ${note.message}" in overviewTexts(panel))
        }
    }

    @Test fun `a skill without format notes shows no such section`() {
        SwingUtilities.invokeAndWait {
            val panel = SkillsPanel({}, {}, {}, agentIcon = { null })
            val snapshot = SkillBrowserTest.sampleSnapshot()

            panel.showState(SkillBrowserState(snapshot.context, snapshot))

            assertFalse(descendants(panel).filterIsInstance<JBLabel>().any { it.text == "Format notes" })
            assertEquals(0, overviewTexts(panel).count { it.startsWith("Warning: ") || it.startsWith("Note: ") })
        }
    }

    companion object {
        @JvmStatic @BeforeAll fun setupScaling() { JBUIScale.setSystemScaleFactor(1.0f) }
    }
}
