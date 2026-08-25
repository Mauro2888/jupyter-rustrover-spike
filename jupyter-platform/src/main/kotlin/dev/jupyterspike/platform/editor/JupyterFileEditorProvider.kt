package dev.jupyterspike.platform.editor

import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import dev.jupyterspike.application.usecase.LoadNotebook
import dev.jupyterspike.platform.repository.IntellijNotebookRepository

/**
 * Registers the .ipynb editor (porting plan, PR 4, with native code cell
 * editors added in PR 5). Accepts only `.ipynb`, and
 * [FileEditorPolicy.HIDE_DEFAULT_EDITOR] so the acceptance criterion
 * "unsupported files use normal editor" holds trivially -- accept() is the
 * only gate, everything else keeps using IntelliJ's default text editor.
 */
class JupyterFileEditorProvider : FileEditorProvider, DumbAware {

    override fun accept(project: Project, file: VirtualFile): Boolean =
        !file.isDirectory && file.extension?.equals(EXTENSION, ignoreCase = true) == true

    override fun createEditor(project: Project, file: VirtualFile): FileEditor =
        JupyterFileEditor(project, file, LoadNotebook(IntellijNotebookRepository()))

    override fun getEditorTypeId(): String = "dev.jupyterspike.notebook.editor"

    override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_DEFAULT_EDITOR

    private companion object {
        const val EXTENSION = "ipynb"
    }
}
