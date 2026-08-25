package dev.jupyterspike.platform.editor

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.util.ui.JBUI
import dev.jupyterspike.domain.CellId
import dev.jupyterspike.domain.CodeCell
import dev.jupyterspike.domain.MarkdownCell
import dev.jupyterspike.domain.Notebook
import dev.jupyterspike.domain.RawCell
import java.awt.Dimension
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * Lists a notebook's cells top to bottom (porting plan, PR 5 UI structure):
 * [MarkdownCellView] for markdown/raw, [CodeCellView] wrapping a native
 * [com.intellij.openapi.editor.Editor] for code, plus a Run button and a
 * minimal temporary output area (see [CodeCellView]'s doc comment) -- the
 * PR 5/PR 6/PR 3 wiring in [JupyterFileEditor] drives both through
 * [onRunCell] and [codeCellViews].
 *
 * Cell insertion/deletion/reordering is explicitly OUT OF SCOPE for this PR
 * (the plan's Scope section for PR 5 is "render code cells using native
 * editors", not structural editing -- there is also no use case yet in
 * jupyter-application for mutating notebook structure). This panel builds
 * once, from the [Notebook] snapshot it's given, and stays fixed.
 *
 * Ownership: every [CodeCellView] created here is registered with Disposer
 * against this panel, so disposing the panel cascades to release every
 * native Editor -- callers must never call [CodeCellView.dispose] directly.
 * Must be built on Dispatchers.EDT (Editor/Document creation is UI-thread
 * work).
 *
 * [onRunCell]/[onSourceChanged] are threaded straight through to every
 * [CodeCellView]'s Run button/debounced edit callback -- this panel doesn't
 * interpret either, JupyterFileEditor does (that's where the
 * NotebookController lives). [codeCellViews] lets the caller push execution
 * state (running indicator, output text) and reload-from-disk text back onto
 * the right cell by [CellId] without this panel needing to know anything
 * about NotebookController/StateFlow itself.
 *
 * EDITING SCOPE: only [CodeCell] source is editable this PR --
 * [MarkdownCellView] (markdown/raw) stays plain text, per this PR's explicit
 * scope (editing those isn't wired up here).
 */
class NotebookEditorPanel(
    project: Project,
    notebook: Notebook,
    onRunCell: (CellId) -> Unit,
    onSourceChanged: (CellId, String) -> Unit = { _, _ -> },
) : JPanel(), Disposable {

    val preferredFocusedComponent: JComponent?
    val codeCellViews: Map<CellId, CodeCellView>

    init {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        border = JBUI.Borders.empty(8)

        var firstFocusable: JComponent? = null
        val views = mutableMapOf<CellId, CodeCellView>()
        notebook.cells.forEach { cell ->
            val cellComponent: JComponent = when (cell) {
                is CodeCell -> {
                    val view = CodeCellView(project, cell, onRun = onRunCell, onSourceChanged = onSourceChanged)
                    Disposer.register(this, view)
                    views[cell.id] = view
                    view.component
                }

                is MarkdownCell -> MarkdownCellView(cell).component
                is RawCell -> MarkdownCellView(cell).component
            }
            cellComponent.alignmentX = LEFT_ALIGNMENT
            cellComponent.maximumSize = Dimension(Int.MAX_VALUE, cellComponent.preferredSize.height)
            add(cellComponent)
            add(Box.createVerticalStrut(CELL_SPACING))

            if (firstFocusable == null) firstFocusable = cellComponent
        }
        preferredFocusedComponent = firstFocusable
        codeCellViews = views
    }

    // Nothing of our own to release. Every CodeCellView is registered with
    // Disposer against `this` above -- when something further up the tree
    // disposes this panel (Disposer.dispose(this) or a cascade from a
    // registered parent), Disposer disposes those children on its own,
    // independent of this method's body. This override only exists to
    // satisfy the Disposable contract.
    override fun dispose() {}

    private companion object {
        const val CELL_SPACING = 8
    }
}
