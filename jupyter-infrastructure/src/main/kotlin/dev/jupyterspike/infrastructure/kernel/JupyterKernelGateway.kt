package dev.jupyterspike.infrastructure.kernel

import dev.jupyterspike.application.kernel.ExecuteRequest
import dev.jupyterspike.application.kernel.KernelGateway
import dev.jupyterspike.application.kernel.KernelId
import dev.jupyterspike.application.kernel.KernelMessage
import dev.jupyterspike.application.kernel.KernelSpec
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.zeromq.SocketType
import org.zeromq.ZContext
import org.zeromq.ZMQ
import java.io.Closeable
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * ZMQ implementation of [KernelGateway]. One session (process + sockets) per
 * [KernelId]; a gateway instance can own several concurrently.
 *
 * ZMQ sockets are NOT thread-safe: every socket operation for a given session
 * is confined to that session's own single dedicated thread (its
 * [Session.ioDispatcher]). Violating this produces nondeterministic
 * corruption that looks like a protocol bug.
 *
 * control has its OWN dedicated thread ([Session.controlDispatcher]),
 * separate from shell/iopub: execute() parks the ioDispatcher thread for the
 * whole duration of a running cell in a blocking, non-suspending poll loop,
 * so interrupt() must not queue behind it or an infinite-loop cell could
 * never be interrupted (see the fix for the "Interrupt button does nothing"
 * bug). shell and iopub still share one thread -- fine today because only
 * one cell executes at a time per session, so shell is used serially anyway.
 * If/when concurrent cell execution per session is added, shell will need
 * the same treatment (its own thread, or a non-blocking queue drained
 * between polls) to avoid a queued execute_request starving behind another
 * cell's poll loop -- same starvation shape as the interrupt bug, just on a
 * different socket.
 *
 * Not an IntelliJ Platform Disposable -- this module has zero IntelliJ
 * Platform dependency. Callers that need Disposer integration wrap [close] in
 * their own Disposable, same as they'd wrap any other plain resource.
 */
class JupyterKernelGateway(
    projectBasePath: String?,
    /** Overridable for tests -- e.g. to launch a non-responsive process instead of a real kernel. */
    private val launchProcess: (KernelSpec, Path) -> Process = KernelProcessLauncher(projectBasePath)::launch,
    /** Overridable for tests probing the handshake timeout path. */
    private val readyTimeoutMs: Long = 5_000L,
) : KernelGateway, Closeable {

    private class Session(
        val process: Process,
        val context: ZContext,
        val shell: ZMQ.Socket,
        val iopub: ZMQ.Socket,
        val control: ZMQ.Socket,
        val codec: MessageCodec,
        val ioDispatcher: kotlinx.coroutines.CoroutineDispatcher,
        val ioExecutor: java.util.concurrent.ExecutorService,
        val controlDispatcher: kotlinx.coroutines.CoroutineDispatcher,
        val controlExecutor: java.util.concurrent.ExecutorService,
    )

    private val sessions = ConcurrentHashMap<KernelId, Session>()

    override suspend fun start(spec: KernelSpec): KernelId {
        val (info, connectionFile) = ConnectionInfo.allocate()
        val codec = MessageCodec(info.key)
        val context = ZContext()

        val ioExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "jupyter-zmq-${spec.name}").apply { isDaemon = true }
        }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()

        // Control gets its own thread, separate from shell/iopub: execute()
        // parks the ioDispatcher thread for the entire duration of a running
        // cell (a blocking poll loop with no suspension points), so an
        // interrupt_request queued onto that same dispatcher would never run
        // until the cell finished on its own -- exactly the case (an
        // infinite loop) interrupt exists to handle. ZMQ only requires each
        // individual socket stay confined to one thread, not that every
        // socket in a session share it.
        val controlExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "jupyter-zmq-control-${spec.name}").apply { isDaemon = true }
        }
        val controlDispatcher = controlExecutor.asCoroutineDispatcher()

        val session = withContext(ioDispatcher) {
            val iopub = context.createSocket(SocketType.SUB).apply {
                subscribe(ByteArray(0))
                connect(info.address(info.iopubPort))
            }
            val shell = context.createSocket(SocketType.DEALER).apply {
                identity = UUID.randomUUID().toString().toByteArray()
                connect(info.address(info.shellPort))
            }

            val control = withContext(controlDispatcher) {
                context.createSocket(SocketType.DEALER).apply {
                    identity = UUID.randomUUID().toString().toByteArray()
                    connect(info.address(info.controlPort))
                }
            }

            val process = launchProcess(spec, connectionFile)

            val newSession = Session(
                process, context, shell, iopub, control, codec,
                ioDispatcher, ioExecutor, controlDispatcher, controlExecutor,
            )

            // Readiness handshake: kernel_info_request/reply on shell, a
            // direct DEALER-ROUTER exchange. Unlike waiting on iopub (a
            // PUB-SUB late joiner -- see the historical Thread.sleep(300) this
            // replaced), request/reply isn't subject to subscription-
            // propagation timing at all: the kernel either answers this
            // specific request or it doesn't.
            awaitKernelInfoReply(newSession)

            newSession
        }

        val id = KernelId(UUID.randomUUID().toString())
        sessions[id] = session
        return id
    }

    /**
     * Shell alone is not enough. A kernel_info_reply on shell (DEALER-ROUTER,
     * point to point) only proves the process is alive and its shell channel
     * is responsive -- it says nothing about whether the iopub SUB
     * subscription has propagated yet, since that's an entirely separate
     * socket pair with its own, independent connection timing. Empirically
     * (see README/AGENTS.md), relying on shell alone still hung waiting for
     * execute() output about 1 run in 3: the shell round trip can complete
     * before the iopub subscription is live.
     *
     * Every kernel request, including kernel_info_request itself, is
     * bracketed on iopub by status:busy / status:idle for that request's
     * msg_id. So the real readiness signal is BOTH: the shell reply, AND the
     * matching status:idle observed on iopub -- the latter is direct proof
     * the subscription actually works, not an inference from a different
     * channel.
     *
     * One request is not enough either: the very status:idle we're using as
     * proof can itself be lost to the same late-joiner race it's supposed to
     * detect (if it's published before the subscription propagates, it's
     * gone, and a single request has no second chance). So this resends
     * kernel_info_request on a short interval until a busy/idle bracket for
     * the *current* attempt is actually observed on iopub -- each resend is
     * a fresh independent roll, and after enough of them the subscription
     * has certainly caught up.
     */
    private fun awaitKernelInfoReply(session: Session) {
        val poller = session.context.createPoller(2)
        val shellIndex = poller.register(session.shell, ZMQ.Poller.POLLIN)
        val iopubIndex = poller.register(session.iopub, ZMQ.Poller.POLLIN)

        var currentRequestId: String? = null
        var shellReplied = false
        var iopubIdleSeen = false

        fun sendRequest() {
            val frames = session.codec.encode("kernel_info_request", JsonObject(emptyMap()))
            currentRequestId = extractMsgId(frames)
            shellReplied = false
            iopubIdleSeen = false
            frames.forEachIndexed { i, f ->
                session.shell.send(f, if (i == frames.lastIndex) 0 else ZMQ.SNDMORE)
            }
        }

        try {
            val deadlineNanos = System.nanoTime() + readyTimeoutMs * 1_000_000
            sendRequest()
            var nextResendNanos = System.nanoTime() + RESEND_INTERVAL_MS * 1_000_000

            while (!(shellReplied && iopubIdleSeen)) {
                val now = System.nanoTime()
                if (now >= deadlineNanos) break

                val waitMs = minOf(deadlineNanos - now, nextResendNanos - now)
                    .coerceAtLeast(0) / 1_000_000

                if (poller.poll(waitMs) <= 0) {
                    if (!session.process.isAlive) {
                        throw KernelStartupException("Kernel process exited before responding to kernel_info_request")
                    }
                    if (System.nanoTime() >= nextResendNanos) {
                        sendRequest()
                        nextResendNanos = System.nanoTime() + RESEND_INTERVAL_MS * 1_000_000
                    }
                    continue
                }

                if (poller.pollin(shellIndex)) {
                    val received = buildList { do { add(session.shell.recv(0)) } while (session.shell.hasReceiveMore()) }
                    val msg = session.codec.decode(received)
                    if (msg != null && msg.type == "kernel_info_reply" && msg.parentMsgId == currentRequestId) {
                        shellReplied = true
                    }
                }

                if (poller.pollin(iopubIndex)) {
                    val received = buildList { do { add(session.iopub.recv(0)) } while (session.iopub.hasReceiveMore()) }
                    val msg = session.codec.decode(received)
                    val idle = msg?.content?.get("execution_state")?.jsonPrimitive?.content == "idle"
                    if (msg != null && msg.type == "status" && idle && msg.parentMsgId == currentRequestId) {
                        iopubIdleSeen = true
                    }
                }
            }
        } finally {
            poller.close()
        }

        if (shellReplied && iopubIdleSeen) return

        val detail = if (!shellReplied) {
            "no kernel_info_reply on shell"
        } else {
            "kernel_info_reply arrived but no matching status:idle on iopub -- subscription may not have propagated"
        }
        throw KernelStartupException("Kernel did not become ready within ${readyTimeoutMs}ms ($detail)")
    }

    override suspend fun interrupt(id: KernelId) {
        val session = sessions[id] ?: throw IllegalArgumentException("no such kernel: $id")
        withContext(session.controlDispatcher) {
            val frames = session.codec.encode("interrupt_request", JsonObject(emptyMap()))
            frames.forEachIndexed { i, f ->
                session.control.send(f, if (i == frames.lastIndex) 0 else ZMQ.SNDMORE)
            }
        }
    }

    override suspend fun shutdown(id: KernelId) {
        val session = sessions.remove(id) ?: return
        withContext(session.ioDispatcher) {
            runCatching { session.process.destroy() }
            runCatching { session.process.waitFor() }
            runCatching { session.context.close() }
        }
        session.ioExecutor.shutdownNow()
        session.controlExecutor.shutdownNow()
    }

    /**
     * Executes code and emits messages until the kernel reports idle for this
     * request. Correlating that to [KernelMessage.Idle] vs.
     * ExecutionEvent.Completed is [dev.jupyterspike.application.usecase.ExecuteCell]'s
     * job, not this gateway's -- this just relays the wire protocol.
     */
    override fun execute(id: KernelId, request: ExecuteRequest): Flow<KernelMessage> = flow {
        val session = sessions[id] ?: throw IllegalArgumentException("no such kernel: $id")
        emitAll(executeOn(session, request))
    }

    private fun executeOn(session: Session, request: ExecuteRequest): Flow<KernelMessage> = callbackFlow {
        val content = buildJsonObject {
            put("code", request.code)
            put("silent", request.silent)
            put("store_history", request.storeHistory)
            put("user_expressions", JsonObject(emptyMap()))
            put("allow_stdin", false)
            put("stop_on_error", true)
        }

        val frames = session.codec.encode("execute_request", content)
        val requestId = extractMsgId(frames)

        frames.forEachIndexed { i, frame ->
            session.shell.send(frame, if (i == frames.lastIndex) 0 else ZMQ.SNDMORE)
        }

        val poller = session.context.createPoller(1)
        poller.register(session.iopub, ZMQ.Poller.POLLIN)

        try {
            while (isActive) {
                if (poller.poll(POLL_INTERVAL_MS) <= 0) {
                    if (!session.process.isAlive) {
                        trySend(KernelMessage.KernelError("KernelDied", "Kernel process exited", emptyList()))
                        break
                    }
                    continue
                }

                val received = buildList { do { add(session.iopub.recv(0)) } while (session.iopub.hasReceiveMore()) }
                val msg = session.codec.decode(received) ?: continue
                if (requestId != null && msg.parentMsgId != null && msg.parentMsgId != requestId) continue

                when (msg.type) {
                    "stream" -> trySend(
                        KernelMessage.Stream(
                            name = msg.content["name"]?.jsonPrimitive?.content ?: "stdout",
                            text = msg.content["text"]?.jsonPrimitive?.content.orEmpty(),
                        ),
                    )

                    "execute_result" -> {
                        val text = msg.content["data"]?.jsonObject
                            ?.get("text/plain")?.jsonPrimitive?.content.orEmpty()
                        val count = msg.content["execution_count"]?.jsonPrimitive?.content?.toIntOrNull()
                        trySend(KernelMessage.ExecuteResult(text, count))
                    }

                    "display_data" -> {
                        val data = msg.content["data"]?.jsonObject
                        // Prefer image, fall back to text. Full renderer set is PR 7.
                        val mime = data?.keys?.firstOrNull { it.startsWith("image/") } ?: "text/plain"
                        val payload = data?.get(mime)?.jsonPrimitive?.content.orEmpty()
                        trySend(KernelMessage.DisplayData(mime, payload))
                    }

                    "error" -> trySend(
                        KernelMessage.KernelError(
                            name = msg.content["ename"]?.jsonPrimitive?.content.orEmpty(),
                            value = msg.content["evalue"]?.jsonPrimitive?.content.orEmpty(),
                            traceback = msg.content["traceback"]?.jsonArray
                                ?.map { it.jsonPrimitive.content } ?: emptyList(),
                        ),
                    )

                    "status" -> {
                        val state = msg.content["execution_state"]?.jsonPrimitive?.content
                        if (state == "idle") {
                            trySend(KernelMessage.Idle)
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
    }.flowOn(session.ioDispatcher)

    /** Synchronous cleanup for non-suspend callers (e.g. an IntelliJ Disposable wrapper). */
    override fun close() {
        sessions.keys.toList().forEach { id ->
            sessions.remove(id)?.let { session ->
                runCatching { session.process.destroy() }
                runCatching { session.process.waitFor() }
                runCatching { session.context.close() }
                session.ioExecutor.shutdownNow()
                session.controlExecutor.shutdownNow()
            }
        }
    }

    private companion object {
        const val POLL_INTERVAL_MS = 200L
        const val RESEND_INTERVAL_MS = 250L

        /** header is frame index 2 (delimiter, signature, header, ...). */
        fun extractMsgId(frames: List<ByteArray>): String? = runCatching {
            Json.parseToJsonElement(frames[2].toString(Charsets.UTF_8))
                .jsonObject["msg_id"]?.jsonPrimitive?.content
        }.getOrNull()
    }
}
