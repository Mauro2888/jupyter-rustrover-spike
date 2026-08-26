package dev.jupyterspike.platform.editor

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.util.ui.JBUI
import dev.jupyterspike.application.controller.MoveDirection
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
 * RECONSTRUCTABLE (roadmap (e1), closes the PR 5 debt this class used to
 * document -- "builds once, from the Notebook snapshot it's given, and stays
 * fixed"): [updateCells] re-syncs this panel against a new [Notebook]
 * snapshot instead. There is still no UI action that calls it -- that's (c)
 * -- but the panel itself now supports being told "the cell list changed".
 * [JupyterFileEditor] calls it on every [NotebookController] state emission;
 * it is cheap to call when nothing structural changed (see [updateCells]'s
 * own doc comment for the guard).
 *
 * Ownership: every [CodeCellView] created here (in the constructor or later
 * via [updateCells]) is registered with Disposer against this panel, so
 * disposing the panel cascades to release every native Editor still live at
 * that point -- callers must never call [CodeCellView.dispose] directly.
 * [updateCells] disposes a [CodeCellView] the moment its cell is no longer in
 * the notebook (or changes away from [CodeCell]), rather than waiting for the
 * panel itself to be disposed -- that's the whole point of this class no
 * longer being fixed. Must be built/updated on Dispatchers.EDT (Editor/
 * Document creation is UI-thread work).
 *
 * [onRunCell]/[onSourceChanged]/[onDeleteCell]/[onMoveCell] are threaded
 * straight through to every cell view's toolbar (roadmap (c) -- Delete/Up/
 * Down apply to [MarkdownCellView] cells too, not just [CodeCellView]'s) --
 * this panel doesn't interpret any of them, JupyterFileEditor does (that's
 * where the NotebookController lives). [codeCellViews] lets the caller push execution
 * state (running indicator, output text) and reload-from-disk text back onto
 * the right cell by [CellId] without this panel needing to know anything
 * about NotebookController/StateFlow itself.
 *
 * EDITING SCOPE: only [CodeCell] source is editable this PR --
 * [MarkdownCellView] (markdown/raw) stays plain text, per this PR's explicit
 * scope (editing those isn't wired up here).
 */
class NotebookEditorPanel(
    private val project: Project,
    notebook: Notebook,
    private val onRunCell: (CellId) -> Unit,
    private val onSourceChanged: (CellId, String) -> Unit = { _, _ -> },
    private val onDeleteCell: (CellId) -> Unit = {},
    private val onMoveCell: (CellId, MoveDirection) -> Unit = { _, _ -> },
) : JPanel(), Disposable {

    var preferredFocusedComponent: JComponent? = null
        private set

    private val mutableCodeCellViews = mutableMapOf<CellId, CodeCellView>()

    /** [MarkdownCellView.component] for markdown/raw cells, kept across [updateCells] calls for the same reuse-not-recreate reason [mutableCodeCellViews] is -- these hold no native resource, but recreating them on every unrelated state emission would still lose scroll position for nothing. */
    private val markdownComponents = mutableMapOf<CellId, JComponent>()

    /** The [CellId] order this panel is currently showing -- [updateCells]'s no-op guard compares against this. */
    private var renderedCellIds: List<CellId> = emptyList()

    val codeCellViews: Map<CellId, CodeCellView> get() = mutableCodeCellViews

    init {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        border = JBUI.Borders.empty(8)
        updateCells(notebook)
    }

    /**
     * Re-syncs this panel's Swing tree against [notebook]'s current cell
     * list. Incremental, not a full rebuild: a [CodeCellView] (native
     * Editor + its edit state/cursor/selection) is only created for a
     * [CellId] this panel hasn't seen yet, and only disposed for a
     * [CellId] that's no longer in [notebook] (or that changed away from
     * [CodeCell] with the same id -- an edge case no current
     * [dev.jupyterspike.application.controller.NotebookIntent] produces,
     * handled anyway since it's nearly free to get right here). Every
     * still-present cell's existing component (native Editor included) is
     * reused as-is, not recreated -- only the Swing containment
     * (`removeAll`/`add` in the new order below) is redone every call,
     * which is cheap and does not touch any Editor/Document.
     *
     * No-op if [notebook]'s cell-id order is identical to what's already
     * rendered ([renderedCellIds]) -- callers (see [JupyterFileEditor])
     * call this on every [NotebookController] state emission, most of which
     * (a keystroke settling, a cell starting/finishing execution) don't
     * change the cell list at all; without this guard every such emission
     * would still pay for a full `removeAll`/`add` pass. This does NOT catch
     * a same-id cell changing type (e.g. code -> markdown) with the id list
     * otherwise unchanged -- see the class doc comment, not a case any
     * current intent can produce.
     */
    fun updateCells(notebook: Notebook) {
        val newIds = notebook.cells.map { it.id }
        if (newIds == renderedCellIds) return

        val codeCellIds = notebook.cells.filterIsInstance<CodeCell>().map { it.id }.toSet()
        val allIds = newIds.toSet()

        // Release every CodeCellView whose cell is gone, or whose id now
        // belongs to a non-CodeCell -- see the doc comment above.
        (mutableCodeCellViews.keys - codeCellIds).forEach { id ->
            mutableCodeCellViews.remove(id)?.let(Disposer::dispose)
        }
        markdownComponents.keys.retainAll(allIds)

        removeAll()
        var firstFocusable: JComponent? = null
        notebook.cells.forEach { cell ->
            val cellComponent: JComponent = when (cell) {
                is CodeCell -> {
                    markdownComponents.remove(cell.id)
                    val view = mutableCodeCellViews.getOrPut(cell.id) {
                        CodeCellView(
                            project,
                            cell,
                            onRun = onRunCell,
                            onSourceChanged = onSourceChanged,
                            onDelete = onDeleteCell,
                            onMove = onMoveCell,
                        ).also { Disposer.register(this, it) }
                    }
                    view.component
                }

                is MarkdownCell -> markdownComponents.getOrPut(cell.id) {
                    MarkdownCellView(cell, onDelete = onDeleteCell, onMove = onMoveCell).component
                }

                is RawCell -> markdownComponents.getOrPut(cell.id) {
                    MarkdownCellView(cell, onDelete = onDeleteCell, onMove = onMoveCell).component
                }
            }
            cellComponent.alignmentX = LEFT_ALIGNMENT
            cellComponent.maximumSize = Dimension(Int.MAX_VALUE, cellComponent.preferredSize.height)
            add(cellComponent)
            add(Box.createVerticalStrut(CELL_SPACING))

            if (firstFocusable == null) firstFocusable = cellComponent
        }
        preferredFocusedComponent = firstFocusable
        renderedCellIds = newIds

        revalidate()
        repaint()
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
