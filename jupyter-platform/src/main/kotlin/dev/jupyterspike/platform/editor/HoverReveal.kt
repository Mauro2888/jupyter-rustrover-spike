package dev.jupyterspike.platform.editor

import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.Timer

/**
 * Shows [controls] while the mouse is over any component passed to [watch],
 * or while [isPinned] returns true (roadmap (e2), point 5: with many cells,
 * always-visible per-cell controls -- Run/Delete/Up/Down -- are noise, but
 * they must stay reachable without a mouse. [isPinned] is driven by cell
 * selection -- clicking a cell, or Tab-focusing into it, pins its controls
 * visible independent of hover, which is how a keyboard-only user reaches
 * them: Tab into the cell's editor selects it (see CodeCellView's
 * FocusListener), which pins the toolbar visible, and the next Tab continues
 * into it).
 *
 * [HIDE_DELAY_MS] exists because Swing delivers "the mouse is still over
 * this cell" as a `mouseExited` on one component immediately followed by a
 * `mouseEntered` on a sibling -- moving from the toolbar's empty space onto
 * a button, from the editor onto the output area, and so on -- never as one
 * continuous signal. Hiding on every `mouseExited` would flicker [controls]
 * off and back on at each such internal boundary; scheduling the hide and
 * letting the very next `mouseEntered` on ANY watched component cancel it
 * bridges that gap. [watch] must be called with every component whose
 * bounds the user would consider "still hovering this cell" -- missing one
 * reintroduces the flicker for that specific boundary (verified manually in
 * the sandbox for this cell's own toolbar/editor/output split, not just
 * assumed).
 */
internal class HoverReveal(
    private val controls: JComponent,
    private val isPinned: () -> Boolean,
) {
    private var hideTimer: Timer? = null

    private val listener = object : MouseAdapter() {
        override fun mouseEntered(e: MouseEvent) {
            hideTimer?.stop()
            controls.isVisible = true
        }

        override fun mouseExited(e: MouseEvent) {
            hideTimer?.stop()
            hideTimer = Timer(HIDE_DELAY_MS) { if (!isPinned()) controls.isVisible = false }.apply {
                isRepeats = false
                start()
            }
        }
    }

    fun watch(vararg components: JComponent) {
        components.forEach { it.addMouseListener(listener) }
    }

    /** Call whenever [isPinned]'s underlying condition changes (selection) -- re-evaluates visibility without waiting for a mouse event. */
    fun refresh() {
        if (isPinned()) {
            hideTimer?.stop()
            controls.isVisible = true
        } else if (hideTimer?.isRunning != true) {
            controls.isVisible = false
        }
    }

    private companion object {
        const val HIDE_DELAY_MS = 150
    }
}
