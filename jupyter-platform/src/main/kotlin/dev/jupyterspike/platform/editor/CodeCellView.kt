package dev.jupyterspike.platform.editor

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import dev.jupyterspike.domain.CodeCell
import javax.swing.JComponent

/**
 * Wraps one real IntelliJ [Editor] for a [CodeCell]'s source -- not a
 * concrete EditorImpl (porting plan, PR 5: "Avoid coupling application code
 * to concrete EditorImpl"). The Document is a plain in-memory document, not
 * tied to any VirtualFile: this cell's content lives in the domain
 * [CodeCell], not on disk, until a save use case is wired (PR 6+).
 *
 * KNOWN SIMPLIFICATION: the file type is hardcoded to "py" -- this spike's
 * kernel is always python3 (see StartKernel/KernelSpec usage in the
 * ToolWindow), and per-cell/per-notebook language detection from
 * kernelspec/language_info metadata is future work, not needed until a
 * non-Python kernel shows up.
 *
 * Must be created on Dispatchers.EDT (EditorFactory is UI-thread-only) and
 * disposed exactly once via [dispose] -- the owning [NotebookEditorPanel]
 * registers this with Disposer, never releases the editor itself.
 */
class CodeCellView(project: Project, cell: CodeCell) : Disposable {

    private val editor: Editor = EditorFactory.getInstance().let { factory ->
        val document = factory.createDocument(cell.source.text)
        val fileType = FileTypeManager.getInstance().getFileTypeByExtension(LANGUAGE_EXTENSION)
        factory.createEditor(document, project, fileType, /* isViewer = */ false)
    }

    val component: JComponent get() = editor.component

    // releaseEditor() asserts EDT. dispose() itself is a plain synchronous
    // Disposable callback (not a suspend fun), and Disposer.dispose() never
    // hops threads on its own -- if whatever triggers disposal (e.g. a test,
    // or a caller that isn't already EDT-safe) runs from a background
    // thread, releasing here directly would fail exactly like this failed
    // the first time this was written, before invokeAndWait was added.
    // invokeAndWait runs immediately in place when already called from EDT,
    // so this is correct from either thread, not just a defensive nicety.
    override fun dispose() {
        ApplicationManager.getApplication().invokeAndWait {
            EditorFactory.getInstance().releaseEditor(editor)
        }
    }

    private companion object {
        const val LANGUAGE_EXTENSION = "py"
    }
}
