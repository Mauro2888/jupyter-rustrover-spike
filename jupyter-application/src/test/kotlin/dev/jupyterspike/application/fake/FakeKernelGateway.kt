package dev.jupyterspike.application.fake

import dev.jupyterspike.application.kernel.ExecuteRequest
import dev.jupyterspike.application.kernel.KernelGateway
import dev.jupyterspike.application.kernel.KernelId
import dev.jupyterspike.application.kernel.KernelMessage
import dev.jupyterspike.application.kernel.KernelSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** No process, no ZMQ -- deterministic Flow<KernelMessage> for use-case tests. */
class FakeKernelGateway(
    private val startResult: KernelId = KernelId("fake-kernel"),
    private val startError: Throwable? = null,
    private val messages: List<KernelMessage> = listOf(
        KernelMessage.Stream("stdout", "hello\n"),
        KernelMessage.DisplayData("text/plain", "<Figure>"),
        KernelMessage.ExecuteResult("42", executionCount = 1),
        KernelMessage.Idle,
    ),
) : KernelGateway {

    val startCalls = mutableListOf<KernelSpec>()
    val interruptCalls = mutableListOf<KernelId>()
    val shutdownCalls = mutableListOf<KernelId>()
    val executeCalls = mutableListOf<Pair<KernelId, ExecuteRequest>>()

    override suspend fun start(spec: KernelSpec): KernelId {
        startCalls += spec
        startError?.let { throw it }
        return startResult
    }

    override suspend fun interrupt(id: KernelId) {
        interruptCalls += id
    }

    override suspend fun shutdown(id: KernelId) {
        shutdownCalls += id
    }

    override fun execute(id: KernelId, request: ExecuteRequest): Flow<KernelMessage> {
        executeCalls += id to request
        return flow { messages.forEach { emit(it) } }
    }
}
