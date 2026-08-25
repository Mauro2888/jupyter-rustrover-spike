package dev.jupyterspike.platform.repository

import com.intellij.openapi.application.writeAction
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import dev.jupyterspike.domain.Notebook
import dev.jupyterspike.domain.NotebookId
import dev.jupyterspike.domain.NotebookRepository
import dev.jupyterspike.domain.dto.NotebookJsonCodec
import dev.jupyterspike.domain.mapper.NotebookMapper
import java.nio.file.Path

/**
 * VFS-backed [NotebookRepository]. [NotebookId.value] is the absolute
 * filesystem path of the .ipynb file -- that convention belongs entirely to
 * this module; jupyter-domain/jupyter-application only ever see an opaque id.
 *
 * KNOWN DEBT: an absolute path as identity is fragile -- rename/move the
 * file, or open the same notebook from a different machine/project, and the
 * id silently stops resolving (resolve() below just throws "no such
 * notebook file"). Fine for this PR's single-repository, single-project
 * scope; will need a real stable id (e.g. VirtualFile.getUrl() tracked
 * through IntelliJ's own file-rename/move eventing, or a project-relative
 * path) once persistence gets more serious or multi-project scenarios show
 * up -- don't rediscover this as "notebook disappeared after rename" three
 * PRs from now.
 *
 * load()/save() cross the DTO <-> domain boundary via
 * [NotebookJsonCodec]/[NotebookMapper] (jupyter-domain), same as
 * jupyter-infrastructure would for any other transport -- this repository's
 * only job is bytes-on-VFS in, bytes-on-VFS out.
 */
class IntellijNotebookRepository : NotebookRepository {

    override suspend fun load(id: NotebookId): Notebook {
        val file = resolve(id)
        val text = String(file.contentsToByteArray(), file.charset)
        return NotebookMapper.toDomain(NotebookJsonCodec.parse(text), id)
    }

    override suspend fun save(notebook: Notebook) {
        val file = resolve(notebook.id)
        val text = NotebookJsonCodec.stringify(NotebookMapper.toDto(notebook))
        // VFS mutation requires the write lock; writeAction is the
        // coroutine-native way to take it without blocking a thread on EDT.
        writeAction {
            VfsUtil.saveText(file, text)
        }
    }

    private fun resolve(id: NotebookId): VirtualFile =
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(Path.of(id.value))
            ?: throw IllegalArgumentException("no such notebook file: ${id.value}")
}
