package dev.jupyterspike.application.usecase

import dev.jupyterspike.application.fake.FakeKernelGateway
import dev.jupyterspike.application.kernel.KernelId
import dev.jupyterspike.application.kernel.KernelSpec
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class KernelLifecycleUseCasesTest {

    @Test
    fun `StartKernel passes the spec through and returns the gateway's id`() {
        val gateway = FakeKernelGateway(startResult = KernelId("k42"))
        val spec = KernelSpec(name = "python3")

        val id = runBlocking { StartKernel(gateway)(spec) }

        assertEquals(KernelId("k42"), id)
        assertEquals(listOf(spec), gateway.startCalls)
    }

    @Test
    fun `StartKernel propagates gateway failures instead of swallowing them`() {
        val failure = IllegalStateException("no python interpreter found")
        val gateway = FakeKernelGateway(startError = failure)

        val thrown = assertThrows(IllegalStateException::class.java) {
            runBlocking { StartKernel(gateway)(KernelSpec(name = "python3")) }
        }
        assertEquals(failure, thrown)
    }

    @Test
    fun `ShutdownKernel passes the id through`() {
        val gateway = FakeKernelGateway()
        val id = KernelId("k1")

        runBlocking { ShutdownKernel(gateway)(id) }

        assertEquals(listOf(id), gateway.shutdownCalls)
    }

    @Test
    fun `InterruptKernel passes the id through`() {
        val gateway = FakeKernelGateway()
        val id = KernelId("k1")

        runBlocking { InterruptKernel(gateway)(id) }

        assertEquals(listOf(id), gateway.interruptCalls)
    }

    @Test
    fun `RestartKernel shuts down the old id then starts a fresh one`() {
        val gateway = FakeKernelGateway(startResult = KernelId("k2"))
        val oldId = KernelId("k1")
        val spec = KernelSpec(name = "python3")

        val newId = runBlocking { RestartKernel(gateway)(oldId, spec) }

        assertEquals(KernelId("k2"), newId)
        assertEquals(listOf(oldId), gateway.shutdownCalls)
        assertEquals(listOf(spec), gateway.startCalls)
    }
}
