package dev.jupyterspike.application.usecase

import dev.jupyterspike.application.kernel.KernelGateway
import dev.jupyterspike.application.kernel.KernelId

class ShutdownKernel(private val gateway: KernelGateway) {
    suspend operator fun invoke(id: KernelId) = gateway.shutdown(id)
}
