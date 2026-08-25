package dev.jupyterspike.application.kernel

import kotlinx.coroutines.flow.Flow

/** Port. No implementation here -- ZMQ/process infrastructure is PR 3. */
interface KernelGateway {
    suspend fun start(spec: KernelSpec): KernelId
    suspend fun interrupt(id: KernelId)
    suspend fun shutdown(id: KernelId)
    fun execute(id: KernelId, request: ExecuteRequest): Flow<KernelMessage>
}
