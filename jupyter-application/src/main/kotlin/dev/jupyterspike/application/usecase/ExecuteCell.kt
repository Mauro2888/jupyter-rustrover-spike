package dev.jupyterspike.application.usecase

import dev.jupyterspike.application.kernel.ExecuteRequest
import dev.jupyterspike.application.kernel.ExecutionEvent
import dev.jupyterspike.application.kernel.KernelGateway
import dev.jupyterspike.application.kernel.KernelId
import dev.jupyterspike.application.kernel.KernelMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformWhile

/**
 * Correlates the gateway's raw, un-scoped [KernelMessage] stream to this
 * specific request: emits [ExecutionEvent.Started] itself (the gateway
 * doesn't know about "start" as a concept), relays everything else 1:1, and
 * turns the kernel's [KernelMessage.Idle] into [ExecutionEvent.Completed] --
 * then stops collecting, since idle-for-this-request is exactly what "done"
 * means here.
 */
class ExecuteCell(private val gateway: KernelGateway) {

    operator fun invoke(id: KernelId, request: ExecuteRequest): Flow<ExecutionEvent> = flow {
        emit(ExecutionEvent.Started)
        emitAll(
            gateway.execute(id, request).transformWhile { message ->
                when (message) {
                    is KernelMessage.Stream ->
                        emit(ExecutionEvent.Stream(message.name, message.text))

                    is KernelMessage.DisplayData ->
                        emit(ExecutionEvent.DisplayData(message.mimeType, message.data))

                    is KernelMessage.ExecuteResult ->
                        emit(ExecutionEvent.Result(message.text, message.executionCount))

                    is KernelMessage.KernelError ->
                        emit(ExecutionEvent.Error(message.name, message.value, message.traceback))

                    KernelMessage.Idle ->
                        emit(ExecutionEvent.Completed)
                }
                message != KernelMessage.Idle
            },
        )
    }
}
