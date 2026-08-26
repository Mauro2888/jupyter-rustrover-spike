package dev.jupyterspike.platform.editor

import com.intellij.icons.AllIcons
import com.intellij.util.ui.JBUI
import dev.jupyterspike.application.controller.MoveDirection
import dev.jupyterspike.domain.Cell
import dev.jupyterspike.domain.CellId
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTextArea

/**
 * Plain-text view for markdown/raw cells -- rich Markdown rendering is JCEF
 * (porting plan, PR 7), out of scope here. Holds no native platform
 * resource, so unlike [CodeCellView] there is nothing to release/dispose.
 *
 * Delete/Up/Down (roadmap (c)/(e2)): structural editing applies to any cell,
 * not just [dev.jupyterspike.domain.CodeCell] -- [onDelete]/[onMove] are the
 * same callbacks [CodeCellView] takes, threaded through by
 * [NotebookEditorPanel] the same way, and hidden by default behind the same
 * [HoverReveal]/selection logic (see that class's doc comment) so this cell
 * isn't visual noise either. No Run button here -- markdown/raw cells aren't
 * executable.
 *
 * [onSelect] fires from a click OR from Tab-focusing into the (non-editable,
 * but still focusable) text area -- same reasoning as [CodeCellView]'s
 * FocusListener: this is how a keyboard-only user reaches this cell's
 * hidden-by-default toolbar at all.
 */
class MarkdownCellView(
    cell: Cell,
    private val onDelete: (CellId) -> Unit = {},
    private val onMove: (CellId, MoveDirection) -> Unit = { _, _ -> },
    private val onSelect: (CellId) -> Unit = {},
) {

    private val cellId: CellId = cell.id

    private val cellToolbar = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
        isVisible = false
        // Icon-only (roadmap (f)) -- same choice/reasoning as CodeCellView's
        // cellToolbar (plain JButton, not ActionButton: no real AnAction
        // behind these).
        add(JButton(AllIcons.General.Remove).apply { toolTipText = "Delete cell"; addActionListener { onDelete(cellId) } })
        add(JButton(AllIcons.Actions.MoveUp).apply { toolTipText = "Move cell up"; addActionListener { onMove(cellId, MoveDirection.UP) } })
        add(JButton(AllIcons.Actions.MoveDown).apply { toolTipText = "Move cell down"; addActionListener { onMove(cellId, MoveDirection.DOWN) } })
    }

    private val hoverReveal = HoverReveal(cellToolbar) { isSelected }
    private var isSelected: Boolean = false

    private val textArea = JTextArea(cell.source.text).apply {
        isEditable = false
        isFocusable = true
        lineWrap = true
        wrapStyleWord = true
        border = JBUI.Borders.empty(4)
        addFocusListener(object : FocusAdapter() {
            override fun focusGained(e: FocusEvent) = onSelect(cellId)
        })
    }

    val component: JComponent = JPanel(BorderLayout()).apply {
        add(cellToolbar, BorderLayout.NORTH)
        add(textArea, BorderLayout.CENTER)
        addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) = onSelect(cellId)
        })
    }

    init {
        hoverReveal.watch(component, cellToolbar, textArea)
    }

    /** See [CodeCellView.setSelected] -- same contract, driven by [NotebookEditorPanel]. */
    fun setSelected(selected: Boolean) {
        isSelected = selected
        hoverReveal.refresh()
    }
}
