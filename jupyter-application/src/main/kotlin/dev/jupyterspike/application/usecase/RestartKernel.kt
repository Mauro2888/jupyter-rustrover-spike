package dev.jupyterspike.application.usecase

import dev.jupyterspike.application.kernel.KernelGateway
import dev.jupyterspike.application.kernel.KernelId
import dev.jupyterspike.application.kernel.KernelSpec

class RestartKernel(private val gateway: KernelGateway) {
    suspend operator fun invoke(id: KernelId, spec: KernelSpec): KernelId {
        gateway.shutdown(id)
        return gateway.start(spec)
    }
}
