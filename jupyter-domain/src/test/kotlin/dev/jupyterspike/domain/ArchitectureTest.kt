package dev.jupyterspike.domain

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Guards the Persistence/Architecture Boundary from the porting plan:
 * jupyter-domain must have zero IntelliJ Platform or Swing dependency.
 * Deliberately a plain grep, not a dedicated architecture-testing library --
 * this module is meant to stay dependency-light.
 */
class ArchitectureTest {

    @Test
    fun `domain sources do not import IntelliJ Platform or Swing`() {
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
            "jupyter-domain must not depend on IntelliJ Platform or Swing:\n" +
                offenders.joinToString("\n")
        }
    }
}
