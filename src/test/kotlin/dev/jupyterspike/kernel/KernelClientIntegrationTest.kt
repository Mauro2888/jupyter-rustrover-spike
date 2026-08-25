package dev.jupyterspike.kernel

import dev.jupyterspike.infrastructure.kernel.PythonInterpreterResolver
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.nio.file.Path

/**
 * Talks to a real Python kernel over ZMQ -- no FakeKernelGateway. This spike
 * exists specifically to validate that transport, so the test does too.
 *
 * Skips (does not fail) when no Python + ipykernel is available, so it runs
 * safely in CI environments without Python configured.
 */
class KernelClientIntegrationTest {

    private lateinit var client: KernelClient

    @BeforeEach
    fun setUp() {
        val python = resolvePython()
        client = KernelClient(python)
        client.start()
    }

    @AfterEach
    fun tearDown() {
        if (::client.isInitialized) client.dispose()
    }

    @Test
    fun `execute_result arrives for a simple expression`() {
        val events = runBlocking {
            withTimeout(EXECUTE_TIMEOUT_MS) {
                client.execute("1 + 1").toList()
            }
        }

        val result = events.filterIsInstance<ExecutionEvent.Result>().firstOrNull()
        assertTrue(result != null && result.text == "2") {
            "expected a Result(text=\"2\") among $events"
        }
    }

    @Test
    fun `stdout stream arrives for a print statement`() {
        val events = runBlocking {
            withTimeout(EXECUTE_TIMEOUT_MS) {
                client.execute("print('hello')").toList()
            }
        }

        val stream = events.filterIsInstance<ExecutionEvent.Stream>()
            .firstOrNull { it.name == "stdout" }
        assertTrue(stream != null && "hello" in stream.text) {
            "expected a Stream(name=\"stdout\") containing \"hello\" among $events"
        }
    }

    @Test
    fun `dispose terminates the kernel process, not left as a zombie`() {
        // Prove the process is actually up first, otherwise "not alive after
        // dispose" would be true trivially.
        assertTrue(client.isAlive())

        client.dispose()

        assertFalse(client.isAlive())
    }

    private companion object {
        const val EXECUTE_TIMEOUT_MS = 15_000L

        /**
         * Resolves Python via the real resolver, then skips (JUnit assumption,
         * not a failure) if no interpreter or no ipykernel is found. This is
         * what keeps the test safe to run in a Python-less CI box.
         */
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
