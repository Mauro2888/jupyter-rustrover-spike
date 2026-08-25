package dev.jupyterspike.platform.editor

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.writeAction
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import dev.jupyterspike.application.controller.KernelUiState
import dev.jupyterspike.application.kernel.ExecuteRequest
import dev.jupyterspike.application.kernel.KernelGateway
import dev.jupyterspike.application.kernel.KernelId
import dev.jupyterspike.application.kernel.KernelMessage
import dev.jupyterspike.application.kernel.KernelSpec
import dev.jupyterspike.application.usecase.LoadNotebook
import dev.jupyterspike.domain.CellId
import dev.jupyterspike.domain.CodeCell
import dev.jupyterspike.domain.NotebookId
import dev.jupyterspike.infrastructure.kernel.JupyterKernelGateway
import dev.jupyterspike.infrastructure.kernel.PythonInterpreterResolver
import dev.jupyterspike.platform.repository.IntellijNotebookRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The PR 5/PR 6/PR 3 wiring: this is not a numbered plan PR itself, it's
 * what connects native cell editors, NotebookController, and a real kernel
 * gateway for the first time. See JupyterFileEditor's doc comment.
 */
@TestApplication
class JupyterFileEditorControllerWiringTest {

    private val project by projectFixture()
    private val tempDir by tempPathFixture()

    private fun writeNotebook(json: String): com.intellij.openapi.vfs.VirtualFile {
        val path = tempDir.resolve("notebook.ipynb")
        Files.writeString(path, json)
        return LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
    }

    private fun editorFor(gateway: KernelGateway, json: String = ONE_CODE_CELL_JSON): JupyterFileEditor =
        JupyterFileEditor(project, writeNotebook(json), LoadNotebook(IntellijNotebookRepository()), gateway)

    private fun waitForLoad(editor: JupyterFileEditor) {
        val deadline = System.currentTimeMillis() + 5_000
        while (editor.notebookPanel == null && System.currentTimeMillis() < deadline) Thread.sleep(20)
        checkNotNull(editor.notebookPanel) { "notebook never finished loading" }
    }

    @Test
    fun `opening a notebook does not start the kernel`() {
        val gateway = FakeKernelGateway()
        val editor = editorFor(gateway)
        try {
            waitForLoad(editor)
            assertTrue(gateway.startCalls.isEmpty()) { "opening the file must not eagerly start a kernel" }
        } finally {
            Disposer.dispose(editor)
        }
    }

    @Test
    fun `ExecuteCell shows the running indicator and clears it on Completed`() {
        val gateway = ControllableKernelGateway()
        val editor = editorFor(gateway)
        try {
            waitForLoad(editor)
            val controller = checkNotNull(editor.controller)

            editor.runCell(CELL_ID)
            runBlocking { withTimeout(5_000) { controller.state.first { CELL_ID in it.executingCells } } }

            val view = checkNotNull(editor.notebookPanel?.codeCellViews?.get(CELL_ID))
            waitUntil { view.isRunning }

            gateway.release("1 + 1")
            runBlocking { withTimeout(5_000) { controller.state.first { CELL_ID !in it.executingCells } } }
            waitUntil { !view.isRunning }
        } finally {
            Disposer.dispose(editor)
        }
    }

    @Test
    fun `Run All executes every code cell in order through the full wiring`() {
        val gateway = ControllableKernelGateway()
        val cellB = CellId("c2")
        val editor = editorFor(gateway, json = twoCodeCellsJson())
        try {
            waitForLoad(editor)
            val controller = checkNotNull(editor.controller)

            editor.runAllCells()

            runBlocking { withTimeout(5_000) { controller.state.first { CELL_ID in it.executingCells } } }
            assertTrue(cellB !in controller.state.value.executingCells) {
                "expected only the first cell executing, got: ${controller.state.value.executingCells}"
            }
            gateway.release("1 + 1")

            runBlocking { withTimeout(5_000) { controller.state.first { cellB in it.executingCells } } }
            gateway.release("2 + 2")

            runBlocking { withTimeout(5_000) { controller.state.first { it.executingCells.isEmpty() } } }
        } finally {
            Disposer.dispose(editor)
        }
    }

    private fun twoCodeCellsJson() = """
        {
         "cells": [
          { "cell_type": "code", "id": "${CELL_ID.value}", "metadata": {}, "source": "1 + 1", "outputs": [] },
          { "cell_type": "code", "id": "c2", "metadata": {}, "source": "2 + 2", "outputs": [] }
         ],
         "metadata": {},
         "nbformat": 4,
         "nbformat_minor": 5
        }
    """.trimIndent()

    @Test
    fun `editing a cell's source updates the controller's notebook state`() {
        val gateway = FakeKernelGateway()
        val editor = editorFor(gateway, json = codeCellJson("1 + 1"))
        try {
            waitForLoad(editor)
            val view = checkNotNull(editor.notebookPanel?.codeCellViews?.get(CELL_ID))
            val controller = checkNotNull(editor.controller)

            ApplicationManager.getApplication().invokeAndWait { "0".forEach { view.typeForTest(it) } }

            val state = runBlocking { withTimeout(2_000) { controller.state.first { it.isDirty } } }
            assertEquals("1 + 10", (state.notebook.cells.single { it.id == CELL_ID } as CodeCell).source.text)
        } finally {
            Disposer.dispose(editor)
        }
    }

    @Test
    fun `isModified tracks the controller's dirty state and fires PROP_MODIFIED on transitions`() {
        val gateway = FakeKernelGateway()
        val editor = editorFor(gateway, json = codeCellJson("1 + 1"))
        try {
            waitForLoad(editor)
            assertTrue(!editor.isModified) { "freshly loaded, unedited notebook must not be modified" }

            val fired = CopyOnWriteArrayList<Boolean>()
            editor.addPropertyChangeListener { evt ->
                if (evt.propertyName == FileEditor.getPropModified()) fired += evt.newValue as Boolean
            }

            val view = checkNotNull(editor.notebookPanel?.codeCellViews?.get(CELL_ID))
            ApplicationManager.getApplication().invokeAndWait { "9".forEach { view.typeForTest(it) } }
            waitUntil(timeoutMs = 2_000) { editor.isModified }
            assertTrue(true in fired) { "expected a PROP_MODIFIED(true) event, got: $fired" }

            editor.saveNotebook()
            waitUntil(timeoutMs = 5_000) { !editor.isModified }
            assertTrue(false in fired) { "expected a PROP_MODIFIED(false) event after Save, got: $fired" }
        } finally {
            Disposer.dispose(editor)
        }
    }

    @Test
    fun `Save persists an edit to disk -- an independent re-read sees the new content`() {
        val gateway = FakeKernelGateway()
        val editor = editorFor(gateway, json = codeCellJson("1 + 1"))
        try {
            waitForLoad(editor)
            val view = checkNotNull(editor.notebookPanel?.codeCellViews?.get(CELL_ID))
            val controller = checkNotNull(editor.controller)

            ApplicationManager.getApplication().invokeAndWait { "9".forEach { view.typeForTest(it) } }
            runBlocking { withTimeout(2_000) { controller.state.first { it.isDirty } } }
            assertEquals("1 + 19", view.currentSource)

            editor.saveNotebook()
            runBlocking { withTimeout(5_000) { controller.state.first { !it.isDirty } } }

            // Independent re-read through a brand new repository instance,
            // bypassing this editor/controller entirely -- proves the write
            // actually landed on disk (and that what's there is valid
            // nbformat JSON, since LoadNotebook would throw otherwise), not
            // just that saveNotebook() didn't throw.
            val reopened = runBlocking { LoadNotebook(IntellijNotebookRepository())(NotebookId(editor.file.path)) }
            assertEquals("1 + 19", (reopened.cells.single { it.id == CELL_ID } as CodeCell).source.text)
        } finally {
            Disposer.dispose(editor)
        }
    }

    @Test
    fun `dispose with unsaved changes does not throw and never touches the file on disk`() {
        val gateway = FakeKernelGateway()
        val editor = editorFor(gateway, json = codeCellJson("1 + 1"))
        waitForLoad(editor)
        val view = checkNotNull(editor.notebookPanel?.codeCellViews?.get(CELL_ID))
        val controller = checkNotNull(editor.controller)

        ApplicationManager.getApplication().invokeAndWait { "9".forEach { view.typeForTest(it) } }
        runBlocking { withTimeout(2_000) { controller.state.first { it.isDirty } } }

        // The real assertion: this must not throw, and per the "no VFS
        // writes on every keystroke"/never-silently-persist-unsaved-work
        // design, there is nothing here that would ever write to disk on
        // dispose either.
        Disposer.dispose(editor)

        val onDisk = runBlocking { LoadNotebook(IntellijNotebookRepository())(NotebookId(editor.file.path)) }
        assertEquals("1 + 1", (onDisk.cells.single { it.id == CELL_ID } as CodeCell).source.text)
    }

    @Test
    fun `external file change reloads the cell when there is no pending local edit`() {
        val gateway = FakeKernelGateway()
        val editor = editorFor(gateway, json = codeCellJson("1 + 1"))
        try {
            waitForLoad(editor)
            val view = checkNotNull(editor.notebookPanel?.codeCellViews?.get(CELL_ID))
            val controller = checkNotNull(editor.controller)
            assertTrue(!controller.state.value.isDirty)

            overwriteFileContent(editor.file, codeCellJson("42 + 1"))

            waitUntil(timeoutMs = 5_000) { view.currentSource == "42 + 1" }
            assertEquals(
                "42 + 1",
                (controller.state.value.notebook.cells.single { it.id == CELL_ID } as CodeCell).source.text,
            )

            // The recursion check: setSource() (used to push the reloaded
            // text into the Editor) must not loop back into UpdateSource and
            // re-mark the notebook dirty. A generous margin past the
            // debounce window that a (buggy) round-trip would need.
            Thread.sleep(1_000)
            assertTrue(!controller.state.value.isDirty) {
                "expected the reload to leave the notebook clean, got isDirty=${controller.state.value.isDirty}"
            }
        } finally {
            Disposer.dispose(editor)
        }
    }

    @Test
    fun `external file change is ignored (and warned about) when there is a pending local edit`() {
        val gateway = FakeKernelGateway()
        val editor = editorFor(gateway, json = codeCellJson("1 + 1"))
        try {
            waitForLoad(editor)
            val view = checkNotNull(editor.notebookPanel?.codeCellViews?.get(CELL_ID))
            val controller = checkNotNull(editor.controller)

            ApplicationManager.getApplication().invokeAndWait { "9".forEach { view.typeForTest(it) } }
            runBlocking { withTimeout(2_000) { controller.state.first { it.isDirty } } }
            val localSource = view.currentSource

            overwriteFileContent(editor.file, codeCellJson("999"))

            waitUntil(timeoutMs = 5_000) { editor.externalChangeWarningLabel.isVisible }
            // A margin past what a (buggy) reload would need to actually
            // overwrite the Editor -- the real assertion is what follows.
            Thread.sleep(500)
            assertEquals(localSource, view.currentSource) { "external change must never overwrite an unsaved local edit" }
            assertTrue(controller.state.value.isDirty)
        } finally {
            Disposer.dispose(editor)
        }
    }

    private fun overwriteFileContent(file: VirtualFile, json: String) {
        runBlocking { writeAction { VfsUtil.saveText(file, json) } }
    }

    @Test
    fun `running a real kernel through the full wiring produces output`() {
        val python = resolvePython()
        val gateway = JupyterKernelGateway(projectBasePath = tempDir.toString())
        val editor = editorFor(gateway, json = codeCellJson("1 + 1"))
        try {
            waitForLoad(editor)
            editor.runCell(CELL_ID)

            val view = checkNotNull(editor.notebookPanel?.codeCellViews?.get(CELL_ID))
            waitUntil(timeoutMs = 20_000) { "2" in view.outputText }
            assertTrue("2" in view.outputText) { "expected \"2\" in output, got: ${view.outputText}" }
        } finally {
            Disposer.dispose(editor)
        }
    }

    @Test
    fun `Run All against a real kernel stops at the failing cell, third cell never runs`() {
        resolvePython()
        val gateway = JupyterKernelGateway(projectBasePath = tempDir.toString())
        val cellB = CellId("c2")
        val cellC = CellId("c3")
        val editor = editorFor(gateway, json = threeCellsOneFailingJson())
        try {
            waitForLoad(editor)

            editor.runAllCells()

            val viewA = checkNotNull(editor.notebookPanel?.codeCellViews?.get(CELL_ID))
            val viewB = checkNotNull(editor.notebookPanel?.codeCellViews?.get(cellB))
            val viewC = checkNotNull(editor.notebookPanel?.codeCellViews?.get(cellC))

            // cellB's error is the last output this sequence should ever
            // produce -- waiting for it (rather than for
            // executingCells/kernelState, which are also "idle" before the
            // sequence has even started) is what makes this wait specific to
            // "the sequence actually finished", not just "nothing is running
            // yet".
            waitUntil(timeoutMs = 20_000) { "ZeroDivisionError" in viewB.outputText }

            assertTrue("2" in viewA.outputText) { "expected cellA to have run, output: ${viewA.outputText}" }
            assertTrue(viewC.outputText.isEmpty()) { "expected cellC to never run, output: ${viewC.outputText}" }
        } finally {
            Disposer.dispose(editor)
        }
    }

    private fun threeCellsOneFailingJson() = """
        {
         "cells": [
          { "cell_type": "code", "id": "${CELL_ID.value}", "metadata": {}, "source": "1 + 1", "outputs": [] },
          { "cell_type": "code", "id": "c2", "metadata": {}, "source": "1 / 0", "outputs": [] },
          { "cell_type": "code", "id": "c3", "metadata": {}, "source": "3 + 3", "outputs": [] }
         ],
         "metadata": {},
         "nbformat": 4,
         "nbformat_minor": 5
        }
    """.trimIndent()

    @Test
    fun `disposing mid-execution does not throw and does not orphan the kernel process`() {
        resolvePython()
        val gateway = JupyterKernelGateway(projectBasePath = tempDir.toString())
        val editor = editorFor(gateway, json = codeCellJson("import time\ntime.sleep(5)"))

        waitForLoad(editor)
        editor.runCell(CELL_ID)

        val controller = checkNotNull(editor.controller)
        val kernelId = runBlocking {
            withTimeout(20_000) {
                controller.state.first { CELL_ID in it.executingCells }
            }
        }.let { state ->
            (state.kernelState as? KernelUiState.Busy)?.kernelId
                ?: (state.kernelState as? KernelUiState.Ready)?.kernelId
        }
        checkNotNull(kernelId) { "expected a kernel id once the cell is executing" }

        // The real assertion: no exception escapes dispose() even though an
        // execute is genuinely still running against a real process.
        Disposer.dispose(editor)

        // Concrete proof the kernel is actually gone, not just "dispose
        // didn't throw" -- same idiom as JupyterKernelGatewayIntegrationTest
        // (jupyter-infrastructure): interrupt on a torn-down session fails
        // with "no such kernel", which only happens once the session is
        // truly gone, not merely orphaned in the background.
        val deadline = System.currentTimeMillis() + 10_000
        var lastError: Throwable? = null
        while (System.currentTimeMillis() < deadline) {
            lastError = runCatching { runBlocking { gateway.interrupt(kernelId) } }.exceptionOrNull()
            if (lastError is IllegalArgumentException) break
            Thread.sleep(100)
        }
        assertTrue(lastError is IllegalArgumentException) {
            "expected the kernel session to be gone after dispose, got: $lastError"
        }
    }

    private fun waitUntil(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertTrue(condition()) { "condition not met within ${timeoutMs}ms" }
    }

    private fun resolvePython(): Path {
        val python = PythonInterpreterResolver.resolve(tempDir.toString())
        assumeTrue(python != null, "No Python interpreter found -- skipping")
        assumeTrue(PythonInterpreterResolver.hasIpykernel(python!!), "ipykernel not installed -- skipping")
        return python
    }

    private fun codeCellJson(source: String) = """
        {
         "cells": [
          { "cell_type": "code", "id": "${CELL_ID.value}", "metadata": {}, "source": ${source.toJsonString()}, "outputs": [] }
         ],
         "metadata": {},
         "nbformat": 4,
         "nbformat_minor": 5
        }
    """.trimIndent()

    private fun String.toJsonString(): String =
        "\"" + replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

    private companion object {
        val CELL_ID = CellId("c1")
        val ONE_CODE_CELL_JSON = """
            {
             "cells": [
              { "cell_type": "code", "id": "c1", "metadata": {}, "source": "1 + 1", "outputs": [] }
             ],
             "metadata": {},
             "nbformat": 4,
             "nbformat_minor": 5
            }
        """.trimIndent()
    }

    /** No process, no ZMQ -- deterministic Flow<KernelMessage> for wiring tests. Local copy of the jupyter-application test fake: cross-module test-sourceset sharing isn't set up for one small class. */
    private class FakeKernelGateway(
        private val messages: List<KernelMessage> = listOf(KernelMessage.Idle),
    ) : KernelGateway {
        val startCalls = mutableListOf<KernelSpec>()

        override suspend fun start(spec: KernelSpec): KernelId {
            startCalls += spec
            return KernelId("fake-kernel")
        }

        override suspend fun interrupt(id: KernelId) {}
        override suspend fun shutdown(id: KernelId) {}
        override fun execute(id: KernelId, request: ExecuteRequest): Flow<KernelMessage> = flow {
            messages.forEach { emit(it) }
        }
    }

    /** Per-cell-source gates, same shape as the jupyter-application NotebookControllerTest fake. */
    private class ControllableKernelGateway : KernelGateway {
        private val gates = mutableMapOf<String, CompletableDeferred<Unit>>()

        fun release(code: String) {
            gateFor(code).complete(Unit)
        }

        private fun gateFor(code: String): CompletableDeferred<Unit> =
            gates.getOrPut(code) { CompletableDeferred() }

        override suspend fun start(spec: KernelSpec): KernelId = KernelId("fake-kernel")
        override suspend fun interrupt(id: KernelId) {}
        override suspend fun shutdown(id: KernelId) {}
        override fun execute(id: KernelId, request: ExecuteRequest): Flow<KernelMessage> = flow {
            gateFor(request.code).await()
            emit(KernelMessage.Idle)
        }
    }
}
