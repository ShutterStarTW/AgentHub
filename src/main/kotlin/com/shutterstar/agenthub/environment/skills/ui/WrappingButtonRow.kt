package com.shutterstar.agenthub.environment.skills.ui

import com.intellij.util.ui.JBUI
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * A left-aligned button row that wraps onto further lines when it is too narrow. Its wrapped height depends on the
 * width the parent finally gives it, so the parent is asked to re-measure whenever that height changes.
 */
internal class WrappingButtonRow(gap: Int) : JPanel(WrapLayout(FlowLayout.LEFT, JBUI.scale(gap), 0)) {
    private var laidOutHeight = -1

    init {
        addComponentListener(object : ComponentAdapter() {
            override fun componentResized(event: ComponentEvent) {
                val height = preferredSize.height
                if (height != laidOutHeight) {
                    laidOutHeight = height
                    revalidate()
                }
            }
        })
    }

    override fun getMaximumSize() = Dimension(Int.MAX_VALUE, preferredSize.height)

    companion object {
        fun of(gap: Int, build: WrappingButtonRow.() -> Unit): WrappingButtonRow =
            WrappingButtonRow(gap).apply {
                alignmentX = JComponent.LEFT_ALIGNMENT
                build()
            }
    }
}
