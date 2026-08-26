package dev.jupyterspike.platform.editor

import com.intellij.util.ui.JBUI
import dev.jupyterspike.application.controller.MoveDirection
import dev.jupyterspike.domain.Cell
import dev.jupyterspike.domain.CellId
import java.awt.BorderLayout
import java.awt.FlowLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTextArea

/**
 * Plain-text view for markdown/raw cells -- rich Markdown rendering is JCEF
 * (porting plan, PR 7), out of scope here. Holds no native platform
 * resource, so unlike [CodeCellView] there is nothing to release/dispose.
 *
 * Delete/Up/Down (roadmap (c)): structural editing applies to any cell, not
 * just [dev.jupyterspike.domain.CodeCell] -- [onDelete]/[onMove] are the
 * same callbacks [CodeCellView] takes, threaded through by
 * [NotebookEditorPanel] the same way. No Run button here -- markdown/raw
 * cells aren't executable.
 */
class MarkdownCellView(
    cell: Cell,
    private val onDelete: (CellId) -> Unit = {},
    private val onMove: (CellId, MoveDirection) -> Unit = { _, _ -> },
) {

    private val cellId: CellId = cell.id

    private val cellToolbar = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
        add(JButton("Delete").apply { addActionListener { onDelete(cellId) } })
        add(JButton("Up").apply { addActionListener { onMove(cellId, MoveDirection.UP) } })
        add(JButton("Down").apply { addActionListener { onMove(cellId, MoveDirection.DOWN) } })
    }

    val component: JComponent = JPanel(BorderLayout()).apply {
        add(cellToolbar, BorderLayout.NORTH)
        add(
            JTextArea(cell.source.text).apply {
                isEditable = false
                lineWrap = true
                wrapStyleWord = true
                border = JBUI.Borders.empty(4)
            },
            BorderLayout.CENTER,
        )
    }
}
