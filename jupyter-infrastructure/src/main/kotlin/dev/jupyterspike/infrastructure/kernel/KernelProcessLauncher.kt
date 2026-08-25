package dev.jupyterspike.infrastructure.kernel

import dev.jupyterspike.application.kernel.KernelSpec
import java.nio.file.Path

/**
 * Isolates ProcessBuilder + PythonInterpreterResolver from the gateway --
 * JupyterKernelGateway shouldn't know how a kernel process actually comes
 * into existence, only that it does.
 */
class KernelProcessLauncher(private val projectBasePath: String?) {

    fun launch(spec: KernelSpec, connectionFile: Path): Process {
        require(spec.language == "python") { "only python kernels are supported (got \"${spec.language}\")" }

        val python = PythonInterpreterResolver.resolve(projectBasePath)
            ?: throw KernelStartupException("No Python interpreter found (.venv/venv/env/PATH)")
        if (!PythonInterpreterResolver.hasIpykernel(python)) {
            throw KernelStartupException("Found $python but ipykernel is missing. Run: $python -m pip install ipykernel")
        }

        return ProcessBuilder(
            python.toString(),
            "-m", "ipykernel_launcher",
            "-f", connectionFile.toString(),
        ).redirectErrorStream(true).start()
    }
}
