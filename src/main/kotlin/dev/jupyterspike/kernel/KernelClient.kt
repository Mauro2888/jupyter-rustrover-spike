package dev.jupyterspike.kernel

import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.logger
import dev.jupyterspike.infrastructure.kernel.ConnectionInfo
import dev.jupyterspike.infrastructure.kernel.MessageCodec
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.isActive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.zeromq.SocketType
import org.zeromq.ZContext
import org.zeromq.ZMQ
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns one Python kernel process and its ZMQ sockets.
 *
 * ZMQ sockets are NOT thread-safe. Every socket operation is confined to a
 * single dedicated thread; that is what [ioDispatcher] is for. Violating this
 * produces nondeterministic corruption that looks like a protocol bug.
 *
 * Implements [Disposable] so it slots into the IntelliJ ownership tree.
 */
class KernelClient(
    private val python: Path,
    /** Overridable for tests probing the SUB late-joiner race; see [start]. */
    private val subscribeSettleMs: Long = SUBSCRIBE_SETTLE_MS,
) : Disposable {

    private val log = logger<KernelClient>()

    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "jupyter-spike-zmq").apply { isDaemon = true }
    }
    private val ioDispatcher = ioExecutor.asCoroutineDispatcher()

    private val disposed = AtomicBoolean(false)

    private lateinit var context: ZContext
    private lateinit var shell: ZMQ.Socket
    private lateinit var iopub: ZMQ.Socket
    private lateinit var control: ZMQ.Socket
    private lateinit var codec: MessageCodec
    private var process: Process? = null

    fun start() {
        val (info, connectionFile) = ConnectionInfo.allocate()
        codec = MessageCodec(info.key)

        context = ZContext()

        iopub = context.createSocket(SocketType.SUB).apply {
            subscribe(ByteArray(0))
            connect(info.address(info.iopubPort))
        }
        shell = context.createSocket(SocketType.DEALER).apply {
            identity = java.util.UUID.randomUUID().toString().toByteArray()
            connect(info.address(info.shellPort))
        }
        control = context.createSocket(SocketType.DEALER).apply {
            identity = java.util.UUID.randomUUID().toString().toByteArray()
            connect(info.address(info.controlPort))
        }

        process = ProcessBuilder(
            python.toString(),
            "-m", "ipykernel_launcher",
            "-f", connectionFile.toString(),
        ).redirectErrorStream(true).start()

        log.info("Started kernel: $python (pid=${process?.pid()})")

        // iopub is a late joiner: ZMQ SUB drops messages published before the
        // subscription propagates. A short settle beats losing the first output.
        //
        // Measured (KernelClientIntegrationTest / SettleInvestigationScratch,
        // 20 real-kernel runs each): settle=0ms lost the first stdout event
        // 7/20 times (35%), settle=300ms lost it 2/20 times (10%). So the
        // sleep helps a lot but does not eliminate the race -- it's a fixed
        // delay racing a variable-latency subscription handshake. A more
        // robust fix would replace this with waiting for a real readiness
        // signal instead of a magic number: send a kernel_info_request on the
        // shell (DEALER-ROUTER) channel and block until kernel_info_reply
        // arrives. That path isn't subject to the SUB late-joiner problem at
        // all, since it's a direct request/reply, not a pub/sub subscription.
        Thread.sleep(subscribeSettleMs)
    }

    fun isAlive(): Boolean = process?.isAlive == true

    /**
     * Executes code and emits events until the kernel reports idle for this
     * request. Cancelling the flow stops collection but does not interrupt the
     * kernel -- call [interrupt] for that.
     */
    fun execute(code: String): Flow<ExecutionEvent> = callbackFlow {
        val content = buildJsonObject {
            put("code", code)
            put("silent", false)
            put("store_history", true)
            put("user_expressions", JsonObject(emptyMap()))
            put("allow_stdin", false)
            put("stop_on_error", true)
        }

        val frames = codec.encode("execute_request", content)
        val requestId = frames.let {
            // header is frame index 2 (delimiter, signature, header, ...)
            runCatching {
                kotlinx.serialization.json.Json
                    .parseToJsonElement(it[2].toString(Charsets.UTF_8))
                    .jsonObject["msg_id"]?.jsonPrimitive?.content
            }.getOrNull()
        }

        frames.forEachIndexed { i, frame ->
            shell.send(frame, if (i == frames.lastIndex) 0 else ZMQ.SNDMORE)
        }

        trySend(ExecutionEvent.Started)

        val poller = context.createPoller(1)
        poller.register(iopub, ZMQ.Poller.POLLIN)

        try {
            while (isActive) {
                if (poller.poll(POLL_INTERVAL_MS) <= 0) {
                    if (process?.isAlive != true) {
                        trySend(ExecutionEvent.Error("KernelDied", "Kernel process exited", emptyList()))
                        break
                    }
                    continue
                }

                val received = buildList {
                    do { add(iopub.recv(0)) } while (iopub.hasReceiveMore())
                }

                val msg = codec.decode(received) ?: continue
                if (requestId != null && msg.parentMsgId != null && msg.parentMsgId != requestId) continue

                when (msg.type) {
                    "stream" -> trySend(
                        ExecutionEvent.Stream(
                            name = msg.content["name"]?.jsonPrimitive?.content ?: "stdout",
                            text = msg.content["text"]?.jsonPrimitive?.content.orEmpty(),
                        )
                    )

                    "execute_result" -> {
                        val text = msg.content["data"]?.jsonObject
                            ?.get("text/plain")?.jsonPrimitive?.content.orEmpty()
                        val count = msg.content["execution_count"]?.jsonPrimitive?.content?.toIntOrNull()
                        trySend(ExecutionEvent.Result(text, count))
                    }

                    "display_data" -> {
                        val data = msg.content["data"]?.jsonObject
                        // Prefer image, fall back to text. Full renderer set is PR 7.
                        val mime = data?.keys?.firstOrNull { it.startsWith("image/") }
                            ?: "text/plain"
                        val payload = data?.get(mime)?.jsonPrimitive?.content.orEmpty()
                        trySend(ExecutionEvent.DisplayData(mime, payload))
                    }

                    "error" -> trySend(
                        ExecutionEvent.Error(
                            name = msg.content["ename"]?.jsonPrimitive?.content.orEmpty(),
                            value = msg.content["evalue"]?.jsonPrimitive?.content.orEmpty(),
                            traceback = msg.content["traceback"]?.jsonArray
                                ?.map { it.jsonPrimitive.content } ?: emptyList(),
                        )
                    )

                    "status" -> {
                        val state = msg.content["execution_state"]?.jsonPrimitive?.content
                        if (state == "idle") {
                            trySend(ExecutionEvent.Completed)
                            break
                        }
                    }
                }
            }
        } finally {
            poller.close()
        }

        close()
        awaitClose { }
    }.flowOn(ioDispatcher)

    /** Interrupt goes on the control channel, not shell. */
    fun interrupt() {
        val frames = codec.encode("interrupt_request", JsonObject(emptyMap()))
        frames.forEachIndexed { i, f ->
            control.send(f, if (i == frames.lastIndex) 0 else ZMQ.SNDMORE)
        }
    }

    override fun dispose() {
        if (!disposed.compareAndSet(false, true)) return
        runCatching { process?.destroy() }
        runCatching { process?.waitFor() }
        runCatching { context.close() }
        ioExecutor.shutdownNow()
        log.info("Kernel disposed")
    }

    private companion object {
        const val SUBSCRIBE_SETTLE_MS = 300L
        const val POLL_INTERVAL_MS = 200L
    }
}
