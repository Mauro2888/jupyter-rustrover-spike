package dev.jupyterspike.application.controller

import dev.jupyterspike.application.fake.FakeKernelGateway
import dev.jupyterspike.application.fake.FakeNotebookRepository
import dev.jupyterspike.application.kernel.ExecuteRequest
import dev.jupyterspike.application.kernel.KernelGateway
import dev.jupyterspike.application.kernel.KernelId
import dev.jupyterspike.application.kernel.ExecutionEvent
import dev.jupyterspike.application.kernel.KernelMessage
import dev.jupyterspike.application.kernel.KernelSpec
import dev.jupyterspike.domain.CellId
import dev.jupyterspike.domain.CellMetadata
import dev.jupyterspike.domain.CodeCell
import dev.jupyterspike.domain.Notebook
import dev.jupyterspike.domain.NotebookId
import dev.jupyterspike.domain.NotebookMetadata
import dev.jupyterspike.domain.Source
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NotebookControllerTest {

    private val cellA = CellId("a")
    private val cellB = CellId("b")

    private fun codeCell(id: CellId, source: String) =
        CodeCell(id = id, metadata = CellMetadata(), source = Source(source))

    private fun notebookWith(vararg cells: CodeCell) = Notebook(
        id = NotebookId("n1"),
        metadata = NotebookMetadata(),
        cells = cells.toList(),
    )

    /** Suspends until [predicate] holds, or fails the test -- never a fixed sleep. */
    private suspend fun NotebookController.awaitState(
        timeoutMs: Long = 2_000,
        predicate: (NotebookUiState) -> Boolean,
    ): NotebookUiState = withTimeout(timeoutMs) { state.first(predicate) }

    @Test
    fun `SelectCell updates selectedCell synchronously`() {
        val controller = NotebookController(notebookWith(codeCell(cellA, "1")), FakeKernelGateway(), FakeNotebookRepository())

        controller.dispatch(NotebookIntent.SelectCell(cellA))

        // No await: SelectCell is pure state, dispatch() must apply it before returning.
        assertEquals(cellA, controller.state.value.selectedCell)
    }

    @Test
    fun `UpdateSource updates only the targeted cell, in memory, and marks the notebook dirty`() {
        val notebook = notebookWith(codeCell(cellA, "old-a"), codeCell(cellB, "old-b"))
        val repository = FakeNotebookRepository(seed = listOf(notebook))
        val controller = NotebookController(notebook, FakeKernelGateway(), repository)

        controller.dispatch(NotebookIntent.UpdateSource(cellB, Source("new-b")))

        // Synchronous, like SelectCell -- no await needed, and the point of
        // this test: UpdateSource must never touch the repository (that
        // would be a VFS write on every debounced keystroke, see
        // NotebookController.handleUpdateSource's doc comment).
        val state = controller.state.value
        assertEquals("new-b", state.notebook.cellSource(cellB))
        assertEquals("old-a", state.notebook.cellSource(cellA))
        assertTrue(state.isDirty)
        assertTrue(repository.saveCalls.isEmpty()) { "UpdateSource must not persist -- that's Save's job" }
    }

    @Test
    fun `UpdateSource with the cell's current source is a no-op -- the recursion guard`() {
        // This is the guard the reload-from-disk path depends on: pushing
        // reloaded text into a cell's Editor fires that Editor's own
        // DocumentListener, which schedules this same intent with the text
        // that was just written -- i.e. always identical to what's already
        // here. Without this no-op check that dispatch would still flip
        // isDirty back to true right after a reload that's supposed to leave
        // the notebook clean.
        val notebook = notebookWith(codeCell(cellA, "same"))
        val repository = FakeNotebookRepository(seed = listOf(notebook))
        val controller = NotebookController(notebook, FakeKernelGateway(), repository)
        val stateBefore = controller.state.value

        controller.dispatch(NotebookIntent.UpdateSource(cellA, Source("same")))

        // Reference equality, not just structural: a genuine no-op must never
        // even call _state.update{} -- MutableStateFlow.update{} always
        // installs the block's return value, even if it's structurally
        // equal to the old one (StateFlow's conflation only affects whether
        // *collectors* observe the emission, not whether a fresh instance
        // replaces .value) -- so a `.copy(notebook = current)` without this
        // guard would still be a distinct instance, just not a distinct
        // *value*, and .isDirty could still flip. Asserting identity is what
        // actually proves handleUpdateSource returned before calling update{}.
        assertTrue(stateBefore === controller.state.value) {
            "expected the state instance to be untouched by a no-op UpdateSource"
        }
        assertTrue(repository.saveCalls.isEmpty())
    }

    @Test
    fun `Save persists the current in-memory notebook and clears dirty`() = runBlocking {
        val notebook = notebookWith(codeCell(cellA, "old"))
        val repository = FakeNotebookRepository(seed = listOf(notebook))
        val controller = NotebookController(notebook, FakeKernelGateway(), repository)
        controller.dispatch(NotebookIntent.UpdateSource(cellA, Source("new")))
        assertTrue(controller.state.value.isDirty)

        controller.dispatch(NotebookIntent.Save)

        val state = controller.awaitState { !it.isDirty }
        assertEquals("new", repository.saveCalls.single().cellSource(cellA))
        assertEquals(1, state.saveVersion)
    }

    @Test
    fun `Save with nothing dirty still persists and bumps saveVersion`() = runBlocking {
        val notebook = notebookWith(codeCell(cellA, "1"))
        val repository = FakeNotebookRepository(seed = listOf(notebook))
        val controller = NotebookController(notebook, FakeKernelGateway(), repository)

        controller.dispatch(NotebookIntent.Save)

        controller.awaitState { it.saveVersion == 1 }
        assertEquals(1, repository.saveCalls.size)
    }

    @Test
    fun `ReloadFromDisk replaces the notebook and clears dirty when there is no pending local edit`() {
        val notebook = notebookWith(codeCell(cellA, "old"))
        val controller = NotebookController(notebook, FakeKernelGateway(), FakeNotebookRepository())
        val reloaded = notebookWith(codeCell(cellA, "changed externally"))

        controller.dispatch(NotebookIntent.ReloadFromDisk(reloaded))

        val state = controller.state.value
        assertEquals("changed externally", state.notebook.cellSource(cellA))
        assertTrue(!state.isDirty)
    }

    @Test
    fun `ReloadFromDisk is a no-op when there is a pending local edit -- never silently discards it`() {
        val notebook = notebookWith(codeCell(cellA, "old"))
        val controller = NotebookController(notebook, FakeKernelGateway(), FakeNotebookRepository())
        controller.dispatch(NotebookIntent.UpdateSource(cellA, Source("my unsaved edit")))
        val dirtyState = controller.state.value
        val reloaded = notebookWith(codeCell(cellA, "changed externally"))

        controller.dispatch(NotebookIntent.ReloadFromDisk(reloaded))

        assertTrue(dirtyState === controller.state.value) {
            "expected ReloadFromDisk to leave the dirty state untouched"
        }
        assertEquals("my unsaved edit", controller.state.value.notebook.cellSource(cellA))
    }

    @Test
    fun `ExecuteCell tracks executingCells and clears it on Completed`() = runBlocking {
        // Deliberately a gated fake, not the plain instant FakeKernelGateway:
        // with no suspension point, add-then-remove from executingCells can
        // happen entirely before this test's collector attaches --
        // StateFlow is conflated, it does not guarantee delivering a
        // transient value to a collector that wasn't already listening. The
        // gate gives a real window to observe "executing" before release.
        val gateway = ControllableKernelGateway()
        val controller = readyController(gateway, notebookWith(codeCell(cellA, "1 + 1")))

        controller.dispatch(NotebookIntent.ExecuteCell(cellA))

        controller.awaitState { cellA in it.executingCells }
        gateway.release("1 + 1")
        val finalState = controller.awaitState { cellA !in it.executingCells }
        assertEquals(KernelUiState.Ready(FAKE_KERNEL_ID), finalState.kernelState)
    }

    @Test
    fun `ExecuteCell clears executingCells on Error too, not just Completed`() = runBlocking {
        val gateway = FakeKernelGateway(
            messages = listOf(KernelMessage.KernelError("RuntimeError", "boom", emptyList())),
        )
        val controller = readyController(gateway, notebookWith(codeCell(cellA, "1/0")))

        controller.dispatch(NotebookIntent.ExecuteCell(cellA))

        val finalState = controller.awaitState { cellA !in it.executingCells }
        // A plain error isn't "KernelDied" -- the kernel is still usable.
        assertEquals(KernelUiState.Ready(FAKE_KERNEL_ID), finalState.kernelState)
    }

    @Test
    fun `Interrupt invokes InterruptKernel with the current kernel id`() = runBlocking {
        val gateway = FakeKernelGateway()
        val controller = readyController(gateway, notebookWith(codeCell(cellA, "1")))

        controller.dispatch(NotebookIntent.Interrupt)

        withTimeout(2_000) {
            while (gateway.interruptCalls.isEmpty()) delay(5)
        }
        assertEquals(listOf(FAKE_KERNEL_ID), gateway.interruptCalls)
    }

    @Test
    fun `events emits every raw ExecutionEvent tagged with its cellId`() = runBlocking {
        val gateway = FakeKernelGateway(
            messages = listOf(KernelMessage.Stream("stdout", "hi\n"), KernelMessage.Idle),
        )
        val controller = readyController(gateway, notebookWith(codeCell(cellA, "print('hi')")))

        // events is a plain SharedFlow, no replay -- a collector launched
        // with the default (dispatched) start could still be sitting in its
        // dispatcher's queue when ExecuteCell's events fire on the
        // controller's own scope, and miss all of them. onSubscription{} +
        // UNDISPATCHED guarantees this collector is actually attached before
        // dispatch() below returns, not just "launched".
        val collected = mutableListOf<Pair<CellId, ExecutionEvent>>()
        val subscribed = CompletableDeferred<Unit>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            controller.events.onSubscription { subscribed.complete(Unit) }.collect { collected += it }
        }
        subscribed.await()

        controller.dispatch(NotebookIntent.ExecuteCell(cellA))
        controller.awaitState { cellA !in it.executingCells }
        collector.cancel()

        assertEquals(
            listOf(
                cellA to ExecutionEvent.Started,
                cellA to ExecutionEvent.Stream("stdout", "hi\n"),
                cellA to ExecutionEvent.Completed,
            ),
            collected,
        )
    }

    /**
     * The test this whole PR is really about: does the controller's own
     * logic serialize two ExecuteCell dispatches, independent of the ZMQ
     * dispatcher-starvation issue already fixed/annotated in PR 3? A
     * [ControllableKernelGateway] gate lets each cell's execution hang until
     * this test explicitly releases it, so if dispatch() (or anything
     * downstream) accidentally awaited cellA to completion before even
     * starting cellB, cellB would never reach executingCells and the
     * `awaitState` below would time out instead of failing an assertion --
     * a real hang is a stronger signal here than a wrong value.
     */
    @Test
    fun `two ExecuteCell dispatches run concurrently and resolve independently`() = runBlocking {
        val gateway = ControllableKernelGateway()
        val controller = readyController(gateway, notebookWith(codeCell(cellA, "code-a"), codeCell(cellB, "code-b")))

        controller.dispatch(NotebookIntent.ExecuteCell(cellA))
        controller.dispatch(NotebookIntent.ExecuteCell(cellB))

        // Only reachable if cellB's execution actually started while cellA's
        // is still parked on its gate -- i.e. genuinely concurrent, not
        // "cellB happens to be fast".
        val both = controller.awaitState { it.executingCells == setOf(cellA, cellB) }
        assertEquals(KernelUiState.Busy(FAKE_KERNEL_ID), both.kernelState)

        gateway.release("code-a")
        controller.awaitState { it.executingCells == setOf(cellB) }

        gateway.release("code-b")
        controller.awaitState { it.executingCells.isEmpty() }

        controller.close()
    }

    @Test
    fun `closing the controller mid-execution leaves no stuck executingCells and does not throw`() = runBlocking {
        val gateway = ControllableKernelGateway()
        val controller = readyController(gateway, notebookWith(codeCell(cellA, "code-a")))

        controller.dispatch(NotebookIntent.ExecuteCell(cellA))
        controller.awaitState { cellA in it.executingCells }

        // close() cancels the in-flight collect() and joins it; the
        // executingCells cleanup lives in a `finally` (not tied to
        // Completed/Error), so it must still run under cancellation.
        controller.close()

        assertTrue(controller.state.value.executingCells.isEmpty())
    }

    @Test
    fun `ExecuteAll runs every code cell in order, one at a time`() = runBlocking {
        val gateway = ControllableKernelGateway()
        val cellC = CellId("c")
        val controller = readyController(
            gateway,
            notebookWith(codeCell(cellA, "code-a"), codeCell(cellB, "code-b"), codeCell(cellC, "code-c")),
        )
        val order = mutableListOf<CellId>()
        val states = mutableListOf<Set<CellId>>()
        val collector = launch {
            controller.state.collect { states += it.executingCells }
        }

        controller.dispatch(NotebookIntent.ExecuteAll)

        controller.awaitState { cellA in it.executingCells }
        order += cellA
        gateway.release("code-a")

        controller.awaitState { cellB in it.executingCells }
        order += cellB
        gateway.release("code-b")

        controller.awaitState { cellC in it.executingCells }
        order += cellC
        gateway.release("code-c")

        controller.awaitState { it.executingCells.isEmpty() }
        collector.cancel()

        assertEquals(listOf(cellA, cellB, cellC), order)
        // Never two cells executing at once during Run All.
        assertTrue(states.all { it.size <= 1 }) { "expected at most one executing cell at a time, saw: $states" }
    }

    @Test
    fun `ExecuteAll stops at the first cell that errors and does not run the rest`() = runBlocking {
        val cellC = CellId("c")
        // Per-source outcomes: cellA succeeds, cellB errors, cellC would
        // succeed too -- so the only way to tell "stopped after cellB" from
        // "ran everything" is whether cellC's execute request ever fires.
        val gateway = ScriptedKernelGateway(
            mapOf(
                "1" to listOf(KernelMessage.Idle),
                "1/0" to listOf(KernelMessage.KernelError("RuntimeError", "boom", emptyList())),
                "3" to listOf(KernelMessage.Idle),
            ),
        )
        val controller = readyController(
            gateway,
            notebookWith(codeCell(cellA, "1"), codeCell(cellB, "1/0"), codeCell(cellC, "3")),
        )

        controller.dispatch(NotebookIntent.ExecuteAll)

        controller.awaitState { it.executingCells.isEmpty() }
        assertEquals(listOf("1", "1/0"), gateway.executeCalls.map { it.second.code })
    }

    @Test
    fun `Interrupt during ExecuteAll stops the whole sequence, not just the current cell`() = runBlocking {
        val gateway = ControllableKernelGateway()
        val cellC = CellId("c")
        val controller = readyController(
            gateway,
            notebookWith(codeCell(cellA, "code-a"), codeCell(cellB, "code-b"), codeCell(cellC, "code-c")),
        )

        controller.dispatch(NotebookIntent.ExecuteAll)
        controller.awaitState { cellA in it.executingCells }

        controller.dispatch(NotebookIntent.Interrupt)

        val finalState = controller.awaitState { it.executingCells.isEmpty() }
        assertEquals(emptySet<CellId>(), finalState.executingCells)

        // Give handleExecuteAll a chance to (wrongly) start cellB if
        // Interrupt only cancelled the kernel-side execution instead of the
        // sequence itself -- a real hang/stuck state is a stronger signal
        // than a timing-window false negative here.
        delay(200)
        assertTrue(cellB !in controller.state.value.executingCells)
        assertTrue(cellC !in controller.state.value.executingCells)
    }

    @Test
    fun `InsertCell at head, middle, and tail produces the right order`() {
        val controller = NotebookController(
            notebookWith(codeCell(cellA, "a"), codeCell(cellB, "b")),
            FakeKernelGateway(),
            FakeNotebookRepository(),
        )

        controller.dispatch(NotebookIntent.InsertCell(afterCellId = null, type = CellType.CODE))
        val afterHead = controller.state.value.notebook.cells
        assertEquals(listOf(cellA, cellB), afterHead.drop(1).map { it.id })
        val headId = afterHead.first().id

        controller.dispatch(NotebookIntent.InsertCell(afterCellId = cellA, type = CellType.MARKDOWN))
        val afterMiddle = controller.state.value.notebook.cells
        assertEquals(listOf(headId, cellA), afterMiddle.take(2).map { it.id })
        assertEquals(cellB, afterMiddle.last().id)
        val middleId = afterMiddle[2].id

        controller.dispatch(NotebookIntent.InsertCell(afterCellId = cellB, type = CellType.CODE))
        val afterTail = controller.state.value.notebook.cells
        assertEquals(listOf(headId, cellA, middleId, cellB), afterTail.dropLast(1).map { it.id })

        assertTrue(controller.state.value.isDirty)
        assertEquals(afterTail.last().id, controller.state.value.selectedCell) { "the just-inserted cell should be selected" }
    }

    @Test
    fun `DeleteCell removes only the targeted cell and leaves the rest intact`() {
        val controller = NotebookController(
            notebookWith(codeCell(cellA, "a"), codeCell(cellB, "b")),
            FakeKernelGateway(),
            FakeNotebookRepository(),
        )

        controller.dispatch(NotebookIntent.DeleteCell(cellA))

        val state = controller.state.value
        assertEquals(listOf(cellB), state.notebook.cells.map { it.id })
        assertEquals("b", state.notebook.cellSource(cellB))
        assertTrue(state.isDirty)
    }

    @Test
    fun `deleting the selected cell selects the cell that slides into its place`() {
        val cellC = CellId("c")
        val controller = NotebookController(
            notebookWith(codeCell(cellA, "a"), codeCell(cellB, "b"), codeCell(cellC, "c")),
            FakeKernelGateway(),
            FakeNotebookRepository(),
        )
        controller.dispatch(NotebookIntent.SelectCell(cellB))

        controller.dispatch(NotebookIntent.DeleteCell(cellB))

        assertEquals(cellC, controller.state.value.selectedCell)
    }

    @Test
    fun `deleting the selected last cell selects the new last cell`() {
        val controller = NotebookController(
            notebookWith(codeCell(cellA, "a"), codeCell(cellB, "b")),
            FakeKernelGateway(),
            FakeNotebookRepository(),
        )
        controller.dispatch(NotebookIntent.SelectCell(cellB))

        controller.dispatch(NotebookIntent.DeleteCell(cellB))

        assertEquals(cellA, controller.state.value.selectedCell)
    }

    @Test
    fun `deleting the only remaining selected cell clears selection to null, not a dangling id`() {
        val controller = NotebookController(notebookWith(codeCell(cellA, "a")), FakeKernelGateway(), FakeNotebookRepository())
        controller.dispatch(NotebookIntent.SelectCell(cellA))

        controller.dispatch(NotebookIntent.DeleteCell(cellA))

        assertEquals(null, controller.state.value.selectedCell)
        assertTrue(controller.state.value.notebook.cells.isEmpty())
    }

    @Test
    fun `MoveCell up and down reorders, and is a no-op past either boundary`() {
        val cellC = CellId("c")
        val controller = NotebookController(
            notebookWith(codeCell(cellA, "a"), codeCell(cellB, "b"), codeCell(cellC, "c")),
            FakeKernelGateway(),
            FakeNotebookRepository(),
        )

        controller.dispatch(NotebookIntent.MoveCell(cellA, MoveDirection.UP))
        assertEquals(listOf(cellA, cellB, cellC), controller.state.value.notebook.cells.map { it.id }) {
            "moving the first cell UP must be a no-op"
        }

        controller.dispatch(NotebookIntent.MoveCell(cellB, MoveDirection.UP))
        assertEquals(listOf(cellB, cellA, cellC), controller.state.value.notebook.cells.map { it.id })

        controller.dispatch(NotebookIntent.MoveCell(cellC, MoveDirection.DOWN))
        assertEquals(listOf(cellB, cellA, cellC), controller.state.value.notebook.cells.map { it.id }) {
            "moving the last cell DOWN must be a no-op"
        }

        controller.dispatch(NotebookIntent.MoveCell(cellA, MoveDirection.DOWN))
        assertEquals(listOf(cellB, cellC, cellA), controller.state.value.notebook.cells.map { it.id })
        assertTrue(controller.state.value.isDirty)
    }

    @Test
    fun `DeleteCell and MoveCell on an executing cell are rejected, not applied`() = runBlocking {
        val gateway = ControllableKernelGateway()
        val controller = readyController(gateway, notebookWith(codeCell(cellA, "a"), codeCell(cellB, "b")))
        controller.dispatch(NotebookIntent.ExecuteCell(cellA))
        controller.awaitState { cellA in it.executingCells }
        val stateWhileExecuting = controller.state.value

        controller.dispatch(NotebookIntent.DeleteCell(cellA))
        controller.dispatch(NotebookIntent.MoveCell(cellA, MoveDirection.DOWN))

        assertEquals(listOf(cellA, cellB), controller.state.value.notebook.cells.map { it.id }) {
            "both operations must be rejected while cellA is executing"
        }
        assertTrue(!stateWhileExecuting.isDirty)
        gateway.release("a")
        controller.close()
    }

    private fun Notebook.cellSource(id: CellId): String =
        (cells.single { it.id == id } as CodeCell).source.text

    private suspend fun readyController(gateway: KernelGateway, notebook: Notebook): NotebookController {
        val controller = NotebookController(notebook, gateway, FakeNotebookRepository(seed = listOf(notebook)))
        controller.dispatch(NotebookIntent.StartKernel(KernelSpec(name = "python3")))
        controller.awaitState { it.kernelState is KernelUiState.Ready }
        return controller
    }

    private companion object {
        val FAKE_KERNEL_ID = KernelId("fake-kernel")
    }

    /** Per-cell-source gates so a test can control exactly when each execution "finishes". */
    private class ControllableKernelGateway : KernelGateway {
        private val gates = mutableMapOf<String, CompletableDeferred<Unit>>()

        fun release(code: String) {
            gateFor(code).complete(Unit)
        }

        private fun gateFor(code: String): CompletableDeferred<Unit> =
            gates.getOrPut(code) { CompletableDeferred() }

        override suspend fun start(spec: KernelSpec): KernelId = FAKE_KERNEL_ID
        override suspend fun interrupt(id: KernelId) {}
        override suspend fun shutdown(id: KernelId) {}

        // Never released within the cancellation test on purpose: await()
        // suspends until either release() completes it, or the collecting
        // coroutine is cancelled -- exactly the two paths this fake needs to
        // support.
        override fun execute(id: KernelId, request: ExecuteRequest): Flow<KernelMessage> = flow {
            gateFor(request.code).await()
            emit(KernelMessage.Idle)
        }
    }

    /** Returns a different, fixed message list per cell source -- for tests where different cells must behave differently (e.g. one erroring, others not). */
    private class ScriptedKernelGateway(
        private val outcomes: Map<String, List<KernelMessage>>,
    ) : KernelGateway {
        val executeCalls = mutableListOf<Pair<KernelId, ExecuteRequest>>()

        override suspend fun start(spec: KernelSpec): KernelId = FAKE_KERNEL_ID
        override suspend fun interrupt(id: KernelId) {}
        override suspend fun shutdown(id: KernelId) {}
        override fun execute(id: KernelId, request: ExecuteRequest): Flow<KernelMessage> {
            executeCalls += id to request
            return flow { outcomes.getValue(request.code).forEach { emit(it) } }
        }
    }
}
