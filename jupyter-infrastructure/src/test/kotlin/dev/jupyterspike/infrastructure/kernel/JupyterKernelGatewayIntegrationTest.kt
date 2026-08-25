package dev.jupyterspike.infrastructure.kernel

import dev.jupyterspike.application.kernel.ExecuteRequest
import dev.jupyterspike.application.kernel.KernelId
import dev.jupyterspike.application.kernel.KernelMessage
import dev.jupyterspike.application.kernel.KernelSpec
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

/**
 * Talks to a real Python kernel over ZMQ through the KernelGateway port --
 * no FakeKernelGateway. This is the moved-and-adapted version of the former
 * dev.jupyterspike.kernel.KernelClientIntegrationTest (root module), now
 * exercising JupyterKernelGateway instead of the retired KernelClient.
 *
 * Skips (does not fail) when no Python + ipykernel is available, so it runs
 * safely in CI environments without Python configured.
 */
class JupyterKernelGatewayIntegrationTest {

    @Test
    fun `execute_result arrives for a simple expression`() {
        resolvePython()
        val gateway = JupyterKernelGateway(projectBasePath = System.getProperty("user.dir"))
        try {
            runBlocking {
                withTimeout(START_TIMEOUT_MS) {
                    val id = gateway.start(KernelSpec(name = "python3"))
                    val events = withTimeout(EXECUTE_TIMEOUT_MS) {
                        gateway.execute(id, ExecuteRequest(code = "1 + 1")).toList()
                    }

                    val result = events.filterIsInstance<KernelMessage.ExecuteResult>().firstOrNull()
                    assertTrue(result != null && result.text == "2") {
                        "expected an ExecuteResult(text=\"2\") among $events"
                    }
                }
            }
        } finally {
            gateway.close()
        }
    }

    @Test
    fun `stdout stream arrives for a print statement`() {
        resolvePython()
        val gateway = JupyterKernelGateway(projectBasePath = System.getProperty("user.dir"))
        try {
            runBlocking {
                withTimeout(START_TIMEOUT_MS) {
                    val id = gateway.start(KernelSpec(name = "python3"))
                    val events = withTimeout(EXECUTE_TIMEOUT_MS) {
                        gateway.execute(id, ExecuteRequest(code = "print('hello')")).toList()
                    }

                    val stream = events.filterIsInstance<KernelMessage.Stream>()
                        .firstOrNull { it.name == "stdout" }
                    assertTrue(stream != null && "hello" in stream.text) {
                        "expected a Stream(name=\"stdout\") containing \"hello\" among $events"
                    }
                }
            }
        } finally {
            gateway.close()
        }
    }

    @Test
    fun `close terminates the kernel process, not left as a zombie`() {
        resolvePython()
        val gateway = JupyterKernelGateway(projectBasePath = System.getProperty("user.dir"))

        val id = runBlocking { withTimeout(START_TIMEOUT_MS) { gateway.start(KernelSpec(name = "python3")) } }

        // No isAlive() on the port -- prove liveness indirectly: interrupt
        // succeeds against a live kernel, and after close() the session is
        // gone entirely (unknown-id error), which only happens once the
        // process has actually been reaped, not left running as a zombie.
        runBlocking { gateway.interrupt(id) }

        gateway.close()

        val error = runCatching { runBlocking { gateway.interrupt(id) } }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException) { "expected interrupt on a closed session to fail, got $error" }
    }

    @Test
    fun `interrupt stops a busy-looping cell`() {
        resolvePython()
        val gateway = JupyterKernelGateway(projectBasePath = System.getProperty("user.dir"))
        try {
            runBlocking {
                val id = withTimeout(START_TIMEOUT_MS) {
                    gateway.start(KernelSpec(name = "python3"))
                }

                withTimeout(EXECUTE_TIMEOUT_MS) {
                    val events = async {
                        gateway.execute(id, ExecuteRequest(code = "while True:\n    1 + 1\n")).toList()
                    }

                    // Give the shell/iopub thread time to actually be parked
                    // inside the running-cell poll loop before interrupting --
                    // this is the exact condition (control queued behind a
                    // busy shell/iopub dispatcher) that hid the original bug.
                    delay(500)
                    gateway.interrupt(id)

                    val result = events.await()
                    val interrupted = result.filterIsInstance<KernelMessage.KernelError>()
                        .any { it.name == "KeyboardInterrupt" }
                    assertTrue(interrupted) {
                        "expected a KeyboardInterrupt KernelError among $result"
                    }
                }
            }
        } finally {
            gateway.close()
        }
    }

    private companion object {
        const val START_TIMEOUT_MS = 15_000L
        const val EXECUTE_TIMEOUT_MS = 15_000L

        fun resolvePython(): Path {
            val python = PythonInterpreterResolver.resolve(System.getProperty("user.dir"))
            assumeTrue(python != null, "No Python interpreter found (.venv/venv/env/PATH) -- skipping")
            assumeTrue(
                PythonInterpreterResolver.hasIpykernel(python!!),
                "ipykernel not installed on $python -- skipping",
            )
            return python
        }
    }
}
