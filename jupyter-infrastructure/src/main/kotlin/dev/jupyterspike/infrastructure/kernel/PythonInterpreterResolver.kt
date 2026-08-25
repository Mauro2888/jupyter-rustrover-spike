package dev.jupyterspike.infrastructure.kernel

import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * Finds a Python interpreter WITHOUT using the IDE's Python SDK model.
 *
 * This is the piece that makes RustRover work. IDEA-with-Python would let us
 * ask the platform for a configured SDK; RustRover has no such concept, so we
 * resolve it ourselves and treat it as plain configuration.
 *
 * Order: explicit override -> project venv -> PATH.
 */
object PythonInterpreterResolver {

    private val isWindows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)

    private val venvDirs = listOf(".venv", "venv", "env")
    private val candidates = if (isWindows) listOf("python.exe", "python3.exe") else listOf("python3", "python")

    /** @param override an explicit path from settings, if the user set one. */
    fun resolve(projectBasePath: String?, override: String? = null): Path? {
        override?.takeIf { it.isNotBlank() }?.let { path ->
            val f = Path.of(path)
            if (Files.isExecutable(f)) return f
        }

        projectBasePath?.let { base ->
            for (venv in venvDirs) {
                val bin = Path.of(base, venv, if (isWindows) "Scripts" else "bin")
                for (name in candidates) {
                    val exe = bin.resolve(name)
                    if (Files.isExecutable(exe)) return exe
                }
            }
        }

        val pathDirs = System.getenv("PATH")?.split(File.pathSeparator).orEmpty()
        for (dir in pathDirs) {
            for (name in candidates) {
                val exe = Path.of(dir, name)
                if (Files.isExecutable(exe)) return exe
            }
        }

        return null
    }

    /**
     * ipykernel is a hard prerequisite. Checking up front turns a confusing
     * hang into a clear error message.
     */
    fun hasIpykernel(python: Path): Boolean = runCatching {
        val p = ProcessBuilder(python.toString(), "-c", "import ipykernel")
            .redirectErrorStream(true)
            .start()
        p.waitFor()
        p.exitValue() == 0
    }.getOrDefault(false)
}
