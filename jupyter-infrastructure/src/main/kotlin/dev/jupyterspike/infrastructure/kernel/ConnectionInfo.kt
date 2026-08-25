package dev.jupyterspike.infrastructure.kernel

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

/**
 * The Jupyter connection file. The kernel reads this on startup to learn which
 * ports to bind and which key to sign messages with.
 *
 * Deliberately a DTO, not a domain type -- infrastructure-only, never leaks
 * upward into jupyter-application or jupyter-domain.
 */
@Serializable
data class ConnectionInfo(
    val transport: String = "tcp",
    val ip: String = "127.0.0.1",
    @SerialName("signature_scheme") val signatureScheme: String = "hmac-sha256",
    val key: String,
    @SerialName("shell_port") val shellPort: Int,
    @SerialName("iopub_port") val iopubPort: Int,
    @SerialName("stdin_port") val stdinPort: Int,
    @SerialName("control_port") val controlPort: Int,
    @SerialName("hb_port") val hbPort: Int,
    @SerialName("kernel_name") val kernelName: String = "python3",
) {
    fun address(port: Int): String = "$transport://$ip:$port"

    companion object {
        private val json = Json { prettyPrint = true; encodeDefaults = true }

        /**
         * Allocates five free ports and writes a connection file to a temp dir.
         *
         * There is an unavoidable race here: we close each socket before the
         * kernel binds it. Standard practice, and what jupyter_client itself
         * does, but worth knowing when debugging a flaky start.
         */
        fun allocate(): Pair<ConnectionInfo, Path> {
            val ports = List(5) { freePort() }
            val info = ConnectionInfo(
                key = UUID.randomUUID().toString(),
                shellPort = ports[0],
                iopubPort = ports[1],
                stdinPort = ports[2],
                controlPort = ports[3],
                hbPort = ports[4],
            )

            val dir = Files.createTempDirectory("jupyter-spike")
            val file = dir.resolve("connection-${UUID.randomUUID()}.json")
            Files.writeString(file, json.encodeToString(info))
            file.toFile().deleteOnExit()
            return info to file
        }

        private fun freePort(): Int = ServerSocket(0).use { it.localPort }
    }
}
