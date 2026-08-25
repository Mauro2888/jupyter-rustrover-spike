package dev.jupyterspike.application.usecase

import dev.jupyterspike.application.kernel.KernelGateway
import dev.jupyterspike.application.kernel.KernelId
import dev.jupyterspike.application.kernel.KernelSpec

class StartKernel(private val gateway: KernelGateway) {
    suspend operator fun invoke(spec: KernelSpec): KernelId = gateway.start(spec)
}
