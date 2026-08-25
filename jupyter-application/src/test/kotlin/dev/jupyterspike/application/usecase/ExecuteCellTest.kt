package dev.jupyterspike.application.usecase

import dev.jupyterspike.application.fake.FakeKernelGateway
import dev.jupyterspike.application.kernel.ExecuteRequest
import dev.jupyterspike.application.kernel.ExecutionEvent
import dev.jupyterspike.application.kernel.KernelId
import dev.jupyterspike.application.kernel.KernelMessage
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ExecuteCellTest {

    @Test
    fun `emits Started, relays the gateway messages, then Completed`() {
        val gateway = FakeKernelGateway()
        val executeCell = ExecuteCell(gateway)

        val events = runBlocking {
            executeCell(KernelId("k1"), ExecuteRequest(code = "1 + 1")).toList()
        }

        assertEquals(
            listOf(
                ExecutionEvent.Started,
                ExecutionEvent.Stream("stdout", "hello\n"),
                ExecutionEvent.DisplayData("text/plain", "<Figure>"),
                ExecutionEvent.Result("42", 1),
                ExecutionEvent.Completed,
            ),
            events,
        )
    }

    @Test
    fun `forwards the kernel id and request to the gateway`() {
        val gateway = FakeKernelGateway()
        val executeCell = ExecuteCell(gateway)
        val id = KernelId("k1")
        val request = ExecuteRequest(code = "print(1)")

        runBlocking { executeCell(id, request).toList() }

        assertEquals(listOf(id to request), gateway.executeCalls)
    }

    @Test
    fun `stops after Idle even if the gateway kept emitting`() {
        val gateway = FakeKernelGateway(
            messages = listOf(
                KernelMessage.Idle,
                KernelMessage.Stream("stdout", "should not appear"),
            ),
        )
        val executeCell = ExecuteCell(gateway)

        val events = runBlocking {
            executeCell(KernelId("k1"), ExecuteRequest(code = "noop")).toList()
        }

        assertEquals(listOf(ExecutionEvent.Started, ExecutionEvent.Completed), events)
    }
}
