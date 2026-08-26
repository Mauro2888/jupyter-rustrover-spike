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
import java.awt.BorderLayout
import java.awt.Dimension
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.border.Border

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
 * snapshot instead. [JupyterFileEditor] calls it on every [NotebookController]
 * state emission; it is cheap to call when nothing structural changed (see
 * [updateCells]'s own doc comment for the guard).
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
 * [onRunCell]/[onSourceChanged]/[onDeleteCell]/[onMoveCell]/[onSelectCell]
 * are threaded straight through to every cell view's toolbar/click handling
 * (roadmap (c)/(e2) -- Delete/Up/Down/select apply to [MarkdownCellView]
 * cells too, not just [CodeCellView]'s) -- this panel doesn't interpret any
 * of them, JupyterFileEditor does (that's where the NotebookController
 * lives). [codeCellViews] lets the caller push execution state (running
 * indicator, output text) and reload-from-disk text back onto the right
 * cell by [CellId] without this panel needing to know anything about
 * NotebookController/StateFlow itself.
 *
 * CELL FRAMES (roadmap (e2), point 2 -- visual structure): each cell's
 * content (from [CodeCellView.component]/[MarkdownCellView.component]) is
 * wrapped in a per-cell "frame" ([frameFor]) that this panel owns and never
 * hands to the cell view classes -- selection/running/default chrome is a
 * property of "this cell's position in the notebook", which only this panel
 * knows about (a cell view has no idea whether IT is selected, only that
 * [CodeCellView.setSelected] was called). [setSelectedCell]/
 * [setExecutingCells] restyle frame borders without touching [updateCells]'s
 * no-op guard -- selection/execution changes alone never add/remove/reorder
 * cells, so they must not pay for a full `removeAll`/`add` pass either.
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
    private val onSelectCell: (CellId) -> Unit = {},
    // Roadmap (f): only CodeCell has a Run concept at all, so these two
    // (unlike onDeleteCell/onMoveCell/onSelectCell above) are threaded to
    // CodeCellView only, not MarkdownCellView -- see CodeCellView's own doc
    // comment for what each one does.
    private val onRunAndSelectNext: (CellId) -> Unit = {},
    private val onRunAndInsertBelow: (CellId) -> Unit = {},
) : JPanel(), Disposable {

    var preferredFocusedComponent: JComponent? = null
        private set

    private val mutableCodeCellViews = mutableMapOf<CellId, CodeCellView>()

    /** [MarkdownCellView] for markdown/raw cells, kept across [updateCells] calls for the same reuse-not-recreate reason [mutableCodeCellViews] is -- these hold no native resource, but recreating them on every unrelated state emission would still lose scroll position/selection wiring for nothing. */
    private val markdownCellViews = mutableMapOf<CellId, MarkdownCellView>()

    /** The per-cell wrapper actually added to this panel's [BoxLayout] -- see the class doc comment's CELL FRAMES section. Reused across [updateCells] calls the same way the inner views are. */
    private val cellFrames = mutableMapOf<CellId, JComponent>()

    /** The [CellId] order this panel is currently showing -- [updateCells]'s no-op guard compares against this. */
    private var renderedCellIds: List<CellId> = emptyList()

    private var selectedCellId: CellId? = null
    private var executingCellIds: Set<CellId> = emptySet()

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
        markdownCellViews.keys.retainAll(allIds)
        cellFrames.keys.retainAll(allIds)

        removeAll()
        var firstFocusable: JComponent? = null
        notebook.cells.forEach { cell ->
            val innerComponent: JComponent = when (cell) {
                is CodeCell -> {
                    markdownCellViews.remove(cell.id)
                    val view = mutableCodeCellViews.getOrPut(cell.id) {
                        CodeCellView(
                            project,
                            cell,
                            onRun = onRunCell,
                            onSourceChanged = onSourceChanged,
                            onDelete = onDeleteCell,
                            onMove = onMoveCell,
                            onSelect = onSelectCell,
                            onRunAndSelectNext = onRunAndSelectNext,
                            onRunAndInsertBelow = onRunAndInsertBelow,
                        ).also { Disposer.register(this, it) }
                    }
                    view.component
                }

                is MarkdownCell -> markdownCellViews.getOrPut(cell.id) {
                    MarkdownCellView(cell, onDelete = onDeleteCell, onMove = onMoveCell, onSelect = onSelectCell)
                }.component

                is RawCell -> markdownCellViews.getOrPut(cell.id) {
                    MarkdownCellView(cell, onDelete = onDeleteCell, onMove = onMoveCell, onSelect = onSelectCell)
                }.component
            }
            val frame = frameFor(cell.id, innerComponent)
            frame.alignmentX = LEFT_ALIGNMENT
            add(frame)
            add(Box.createVerticalStrut(JBUI.scale(CELL_SPACING)))

            if (firstFocusable == null) firstFocusable = frame
        }
        preferredFocusedComponent = firstFocusable
        renderedCellIds = newIds
        refreshFrameBorders()

        revalidate()
        repaint()
    }

    /**
     * Roadmap (e2), point 4: [JupyterFileEditor] calls this on every
     * [NotebookController] state emission with
     * [dev.jupyterspike.application.controller.NotebookUiState.selectedCell]
     * -- restyles the selected cell's frame border and forwards the flag to
     * that cell's view (see [CodeCellView.setSelected]/
     * [MarkdownCellView.setSelected], which use it to pin their hidden-by-
     * default toolbar visible). Independent of [updateCells]'s no-op guard
     * -- selecting a cell never changes the cell list.
     */
    fun setSelectedCell(cellId: CellId?) {
        if (cellId == selectedCellId) return
        val previous = selectedCellId
        selectedCellId = cellId
        previous?.let { setViewSelected(it, false) }
        cellId?.let { setViewSelected(it, true) }
        refreshFrameBorders()
    }

    /**
     * Roadmap (e2), point 2: [JupyterFileEditor] calls this on every
     * [NotebookController] state emission with
     * [dev.jupyterspike.application.controller.NotebookUiState.executingCells]
     * -- restyles the running cell(s)' frame border. Independent of
     * [updateCells]'s no-op guard, same reasoning as [setSelectedCell].
     */
    fun setExecutingCells(cellIds: Set<CellId>) {
        if (cellIds == executingCellIds) return
        executingCellIds = cellIds
        refreshFrameBorders()
    }

    private fun setViewSelected(cellId: CellId, selected: Boolean) {
        mutableCodeCellViews[cellId]?.setSelected(selected)
        markdownCellViews[cellId]?.setSelected(selected)
    }

    /**
     * Re-parents [inner] into the cached frame if it isn't already there --
     * covers the same same-id-changes-type edge case [updateCells]'s own doc
     * comment already calls out as unhandled by the guard (not something any
     * current [dev.jupyterspike.application.controller.NotebookIntent]
     * produces): without this check, a cached frame from before the type
     * change would keep showing a stale, already-disposed [CodeCellView]'s
     * orphaned Swing component instead of the freshly built one for the new
     * type. Cheap identity check, no-op in the common case where [inner] is
     * the same cached view instance call after call.
     */
    private fun frameFor(cellId: CellId, inner: JComponent): JComponent {
        val frame = cellFrames.getOrPut(cellId) {
            // getMaximumSize() reads preferredSize live on every BoxLayout
            // pass, not a Dimension snapshot captured once -- CodeCellView's
            // own preferredSize now changes as the user types (see its
            // SCROLL doc comment); a captured snapshot would freeze the cell
            // at whatever height it had the moment it was first added.
            object : JPanel(BorderLayout()) {
                override fun getMaximumSize(): Dimension = Dimension(Int.MAX_VALUE, preferredSize.height)
            }
        }
        if (frame.componentCount == 0 || frame.getComponent(0) !== inner) {
            frame.removeAll()
            frame.add(inner, BorderLayout.CENTER)
        }
        return frame
    }

    /**
     * Running takes visual priority over selected -- if a cell is somehow
     * both (nothing in this codebase prevents selecting a cell mid-execution),
     * "this is executing right now" is the more urgent fact for the user to
     * see at a glance than "this is also the one I last clicked".
     */
    private fun refreshFrameBorders() {
        cellFrames.forEach { (id, frame) ->
            frame.border = when {
                id in executingCellIds -> runningCellBorder()
                id == selectedCellId -> selectedCellBorder()
                else -> defaultCellBorder()
            }
        }
    }

    private fun defaultCellBorder(): Border =
        JBUI.Borders.customLine(JBUI.CurrentTheme.Editor.BORDER_COLOR, 1)

    private fun selectedCellBorder(): Border =
        JBUI.Borders.customLine(JBUI.CurrentTheme.Component.FOCUSED_BORDER_COLOR, 2)

    private fun runningCellBorder(): Border =
        JBUI.Borders.customLine(JBUI.CurrentTheme.RunWidget.RUNNING_ICON_COLOR, 2)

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
