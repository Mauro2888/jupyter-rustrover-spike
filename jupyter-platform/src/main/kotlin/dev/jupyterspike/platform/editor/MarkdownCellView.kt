package dev.jupyterspike.platform.editor

import com.intellij.util.ui.JBUI
import dev.jupyterspike.domain.Cell
import javax.swing.JComponent
import javax.swing.JTextArea

/**
 * Plain-text view for markdown/raw cells -- rich Markdown rendering is JCEF
 * (porting plan, PR 7), out of scope here. Holds no native platform
 * resource, so unlike [CodeCellView] there is nothing to release/dispose.
 */
class MarkdownCellView(cell: Cell) {

    val component: JComponent = JTextArea(cell.source.text).apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
        border = JBUI.Borders.empty(4)
    }
}
