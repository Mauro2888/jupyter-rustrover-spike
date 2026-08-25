package dev.jupyterspike.infrastructure.kernel

import dev.jupyterspike.application.kernel.KernelSpec
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

/**
 * Dedicated coverage for the debt this PR closes: JupyterKernelGateway must
 * not consider a kernel ready until it has actually received a
 * kernel_info_reply, and a kernel that never answers must fail with a clear,
 * bounded-time error instead of hanging forever.
 *
 * Both processes launched here speak no Jupyter wire protocol at all (they
 * are plain `python -c ...` one-liners, not `ipykernel_launcher`), which is
 * exactly what "start() must not return before the handshake completes"
 * requires proving: if it did return early, these tests would hang instead
 * of failing fast on the timeout.
 */
class KernelReadinessHandshakeTest {

    @Test
    fun `start fails with a clear error if the kernel never responds, instead of hanging`() {
        val python = resolvePython()
        val neverResponds: (KernelSpec, Path) -> Process = { _, _ ->
            ProcessBuilder(python.toString(), "-c", "import time; time.sleep(30)")
                .redirectErrorStream(true)
                .start()
        }
        val gateway = JupyterKernelGateway(
            projectBasePath = null,
            launchProcess = neverResponds,
            readyTimeoutMs = 50L,
        )

        try {
            val error = assertThrowsWithin(2_000L) {
                gateway.start(KernelSpec(name = "python3"))
            }
            assertTrue(error is KernelStartupException) { "expected KernelStartupException, got $error" }
            assertTrue(error!!.message!!.contains("did not become ready")) {
                "expected a clear timeout message, got: ${error.message}"
            }
        } finally {
            gateway.close()
        }
    }

    @Test
    fun `start fails with a clear error if the process exits before responding`() {
        val python = resolvePython()
        val exitsImmediately: (KernelSpec, Path) -> Process = { _, _ ->
            ProcessBuilder(python.toString(), "-c", "pass")
                .redirectErrorStream(true)
                .start()
        }
        val gateway = JupyterKernelGateway(
            projectBasePath = null,
            launchProcess = exitsImmediately,
            readyTimeoutMs = 500L,
        )

        try {
            val error = assertThrowsWithin(2_000L) {
                gateway.start(KernelSpec(name = "python3"))
            }
            assertTrue(error is KernelStartupException) { "expected KernelStartupException, got $error" }
            assertTrue(error!!.message!!.contains("exited before responding")) {
                "expected a clear exit message, got: ${error.message}"
            }
        } finally {
            gateway.close()
        }
    }

    // "Ready only after a real reply, not before" is proven end to end by
    // JupyterKernelGatewayIntegrationTest: start() returning at all, followed
    // by a successful execute(), is only reachable once kernel_info_reply has
    // actually arrived -- there is no other path that produces a usable
    // KernelId. The two tests above prove the failure side of that same
    // claim: no reply (ever, or because the process died) means start()
    // fails within a bounded time instead of returning early or hanging.

    /** Runs [block] and returns the exception it threw, or null, within [timeoutMs]. */
    private fun assertThrowsWithin(timeoutMs: Long, block: suspend () -> Unit): Throwable? =
        runBlocking {
            runCatching {
                withTimeout(timeoutMs) { block() }
            }.exceptionOrNull()
        }

    private companion object {
        fun resolvePython(): Path {
            val python = PythonInterpreterResolver.resolve(System.getProperty("user.dir"))
            assumeTrue(python != null, "No Python interpreter found (.venv/venv/env/PATH) -- skipping")
            return python!!
        }
    }
}
