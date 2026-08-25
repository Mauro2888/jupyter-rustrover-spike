package dev.jupyterspike.application

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Explicit check for the porting plan's rule: "Notebook does not own
 * KernelSession" -- notebook and kernel lifecycle are separate aggregates.
 * Reads jupyter-domain's sources directly (no code dependency change, just
 * a filesystem check) rather than relying on nobody ever adding a field.
 */
class NotebookKernelDecouplingTest {

    @Test
    fun `jupyter-domain has no reference to Kernel or KernelSession`() {
        val domainSrc = File("../jupyter-domain/src/main/kotlin")
        check(domainSrc.exists()) { "expected $domainSrc to exist -- run from the jupyter-application module dir" }

        val offenders = domainSrc.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { file ->
                file.readLines().mapIndexedNotNull { lineNo, line ->
                    val code = line.trim()
                    // Skip comments/KDoc: a line explaining "we deliberately
                    // don't own KernelSession" is the rule working, not a
                    // violation of it. This is meant to catch real code
                    // references (fields, imports, types), not prose.
                    val isComment = code.startsWith("//") || code.startsWith("*") || code.startsWith("/*")
                    if (!isComment && "Kernel" in line) "${file.path}:${lineNo + 1}: $line" else null
                }
            }
            .toList()

        assertTrue(offenders.isEmpty()) {
            "Notebook must not reference Kernel/KernelSession -- they are separate " +
                "aggregates with independent lifecycles:\n" + offenders.joinToString("\n")
        }
    }
}
