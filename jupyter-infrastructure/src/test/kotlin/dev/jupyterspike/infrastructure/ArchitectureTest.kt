package dev.jupyterspike.infrastructure

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Same rule and same plain-grep approach as jupyter-domain's and
 * jupyter-application's ArchitectureTest: jupyter-infrastructure can use real
 * infrastructure libraries (ZMQ, kotlinx-serialization) but must have zero
 * IntelliJ Platform or Swing dependency -- that's still the plugin module's
 * job, not this one's.
 */
class ArchitectureTest {

    @Test
    fun `infrastructure sources do not import IntelliJ Platform or Swing`() {
        val srcRoot = File("src/main/kotlin")
        check(srcRoot.exists()) { "expected $srcRoot to exist" }

        val forbidden = listOf("com.intellij.", "javax.swing.")

        val offenders = srcRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { file ->
                file.readLines().mapIndexedNotNull { lineNo, line ->
                    forbidden.firstOrNull { line.contains(it) }
                        ?.let { "${file.path}:${lineNo + 1}: $line" }
                }
            }
            .toList()

        assertTrue(offenders.isEmpty()) {
            "jupyter-infrastructure must not depend on IntelliJ Platform or Swing:\n" +
                offenders.joinToString("\n")
        }
    }
}
