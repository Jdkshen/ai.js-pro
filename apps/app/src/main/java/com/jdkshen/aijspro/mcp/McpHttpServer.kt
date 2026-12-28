package com.jdkshen.aijspro.mcp

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.StringReader
import java.math.BigDecimal
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.Semaphore
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Stateless Streamable HTTP: one JSON response per POST, with no SSE/session allocation. */
class McpHttpServer(
    val host: String,
    val port: Int,
    val token: String,
    val allowUnauthenticatedLoopback: Boolean = false,
    val pageProvider: (() -> String)? = null,
    /** 危险选项：局域网(非 loopback)请求也不校验令牌。 */
    val allowUnauthenticatedLan: Boolean = false,
    private val coreHandler: ((JsonObject) -> JsonObject?)? = null,
    private val transfers: McpFileTransfers? = null,
    val handler: (JsonObject) -> JsonObject?
) {
    private val connections = ConcurrentHashMap.newKeySet<Socket>()
    @Volatile private var listener: ServerSocket? = null
    private var workers: ThreadPoolExecutor? = null
    private var waitWorkers: ThreadPoolExecutor? = null
    // Reserve at least half the HTTP pool for control messages, including file_resume.
    private val transferSlots = Semaphore(WORKER_COUNT / 2)
    @Volatile private var transferDeadlines: ScheduledThreadPoolExecutor? = null
    private var acceptThread: Thread? = null

    /**
     * 监听循环是否还在跑（进程内真实状态）：start() 置 true，循环退出/stop() 置 false。
     * get_status.mcp 用它区分「服务实例还在但 accept 循环已死」与真正在监听（W4 task-10 A/B）。
     */
    @Volatile var acceptLoopAlive = false
        private set
    /** 监听侧最近一次失败摘要（accept 抛异常 / 503 写失败，含 Error）；null=本次进程内没失败过。 */
    @Volatile var lastListenerFailure: String? = null
        private set
    /** 监听侧失败次数——用于区分「从没失败」与「失败过但还活着」（不许变静默僵尸）。 */
    @Volatile var listenerFailureCount = 0
        private set

    /** 记录监听侧失败。只记录不抛出：调用方决定是否继续循环（这里一律继续）。 */
    @Synchronized
    private fun noteListenerFailure(where: String, failure: Throwable) {
        lastListenerFailure = where + ": " + failure.javaClass.simpleName + ": " + (failure.message ?: "")
        listenerFailureCount += 1
    }

    /** The bound port; supports port zero for isolated JVM tests. -1 means stopped. */
    val localPort: Int get() = listener?.localPort ?: -1

    init {
        require(port in 0..65535) { "Invalid MCP port" }
        require(token.isNotEmpty() && token.all { it.code in 0x21..0x7e }) { "Invalid MCP token" }
    }

    /** Binding is synchronous so callers can report address/port conflicts immediately. */
    @Synchronized
    fun start() {
        if (listener != null) return
        val server = ServerSocket()
        try {
            server.reuseAddress = true
            // P0-02 T3：listen backlog 必须独立于 worker 排队容量。原值 QUEUED_CONNECTIONS=16，
            // 50/100 并发建连会先被内核 accept 队列拒掉（ConnectException），拿不到约定的 503。
            server.bind(InetSocketAddress(InetAddress.getByName(host), port), ACCEPT_BACKLOG)
        } catch (e: Exception) {
            server.close()
            throw e
        }
        val threadIds = AtomicInteger()
        val executor = ThreadPoolExecutor(
            WORKER_COUNT, WORKER_COUNT, 0L, TimeUnit.MILLISECONDS,
            ArrayBlockingQueue(QUEUED_CONNECTIONS),
            { task -> Thread(task, "mcp-http-${threadIds.incrementAndGet()}").apply { isDaemon = true } },
            ThreadPoolExecutor.AbortPolicy()
        )
        // A wait may outlive several normal requests. Never occupy ordinary request workers.
        val waitThreadIds = AtomicInteger()
        val waiting = ThreadPoolExecutor(
            WAIT_WORKER_COUNT, WAIT_WORKER_COUNT, 0L, TimeUnit.MILLISECONDS,
            SynchronousQueue(),
            { task -> Thread(task, "mcp-http-wait-${waitThreadIds.incrementAndGet()}").apply { isDaemon = true } },
            ThreadPoolExecutor.AbortPolicy()
        )
        listener = server
        workers = executor
        waitWorkers = waiting
        if (transfers != null) {
            transferDeadlines = ScheduledThreadPoolExecutor(1) { task ->
                Thread(task, "mcp-transfer-deadline").apply { isDaemon = true }
            }.apply { removeOnCancelPolicy = true }
        }
        acceptLoopAlive = true
        acceptThread = Thread({ acceptConnections(server, executor, waiting) }, "mcp-http-accept").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized
    fun stop() {
        listener?.let { runCatching { it.close() } }
        listener = null
        acceptLoopAlive = false
        connections.forEach { runCatching { it.close() } }
        workers?.shutdownNow()
        workers = null
        waitWorkers?.shutdownNow()
        waitWorkers = null
        transferDeadlines?.shutdownNow()
        transferDeadlines = null
        connections.clear()
        acceptThread?.interrupt()
        acceptThread = null
    }

    /**
     * 可见性从 private 放宽到 internal：单测需要用一个可替换的 ServerSocket 驱动
     * 「accept() 抛一次瞬时 IOException 之后是否还能继续 accept」（W4 task-5 A 的 seam）。运行时行为不变。
     */
    internal fun acceptConnections(server: ServerSocket, executor: ThreadPoolExecutor, waiting: Executor? = null) {
        // One bounded pool per listener generation. Never run slow drains on the accept thread.
        val rejects = ThreadPoolExecutor(
            REJECT_WORKERS, REJECT_WORKERS, 5L, TimeUnit.SECONDS,
            ArrayBlockingQueue(ACCEPT_BACKLOG),
            { task -> Thread(task, "mcp-http-reject").apply { isDaemon = true } },
            ThreadPoolExecutor.AbortPolicy()
        ).apply { allowCoreThreadTimeOut(true) }
        try {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (failure: IOException) {
                    // W4 task-5 A：这里以前是裸 break。accept() 只要抛一次瞬时 IOException
                    // （EMFILE/ENFILE、ECONNABORTED），循环就永久退出：listener 仍占端口、
                    // McpService.running/listeningPort 仍为真，get_status.mcp 继续报 listening=true，
                    // 但端点再也不 accept；start() 见 listener!=null 直接 return、McpAutoLifecycle
                    // 只在 !running 时拉起 → 没有任何自愈路径。
                    // 保守改法：只有本 socket 已被 close()（stop() 的路径）才退出，否则短退避后重试。
                    if (server.isClosed) break
                    // W4 task-10 A：失败既要重试也必须可见——记录后 get_status.mcp.listener 能查到。
                    noteListenerFailure("accept", failure)
                    try { Thread.sleep(ACCEPT_RETRY_DELAY_MS) } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        break
                    }
                    continue
                }
                connections.add(socket)
                try {
                    if (server.isClosed) {
                        socket.close()
                        connections.remove(socket)
                        break
                    }
                    socket.soTimeout = READ_TIMEOUT_MS
                    executor.execute {
                        var handedOff = false
                        try {
                            handedOff = serve(socket, waiting)
                        } finally {
                            if (!handedOff) finishConnection(socket)
                        }
                    }
                } catch (failure: RejectedExecutionException) {
                    try {
                        rejects.execute {
                            try {
                                respondJson(socket, 503, serviceBusyBody(), null)
                                drainRejectedRequest(socket)
                            } catch (writeFailure: Throwable) {
                                noteListenerFailure("respond_503", writeFailure)
                            } finally {
                                finishConnection(socket)
                            }
                        }
                    } catch (rejected: Throwable) {
                        // Over both capacities: release this socket rather than queueing indefinitely.
                        finishConnection(socket)
                        noteListenerFailure("reject_queue", rejected)
                    }
                } catch (failure: IOException) {
                    noteListenerFailure("prepare_socket", failure)
                    runCatching { socket.close() }
                    connections.remove(socket)
                }
            }
        } finally {
            // stop() also closes all tracked sockets, unblocking active reads.
            rejects.shutdown()
            // 循环真的退出了（stop() 或 break）：get_status.mcp 必须能看出「已不在监听」。
            //
            // task-55（真机 flaky 的根因，产品侧）：这里必须**只在自己仍是当前监听器时**才清标志。
            // 否则 stop()→start() 之后，上一轮循环稍后到达 finally 会把新循环刚置上的 true 清成 false
            // → get_status.mcp 在重启后误报 listening=false（`running = liveListening && listenerAlive` 也跟着翻假），
            // 单测 `acceptLoopAliveTracksStartAndStop` 因此偶发失败（不是测试写错，是产品状态机漏了「换代」）。
            // stop() 已经把 listener 置 null 并同步清了标志，所以「不是当前监听器」时这里什么都不用做。
            if (listener === server) acceptLoopAlive = false
        }
    }

    private fun finishConnection(socket: Socket) {
        try { socket.close() } catch (_: IOException) {}
        finally { connections.remove(socket) }
    }

    /**
     * P0-02 T1：wait 槽的断连探测（每个已受理的 waiter 一个 daemon 线程，最多 WAIT_WORKER_COUNT 个）。
     *
     * 同步等待的 handler 会阻塞在 latch/session 上，等待期间没人读 socket，所以客户端关闭连接
     * 也看不到、槽位要等到 timeout 才释放。探测线程用短 soTimeout 在空闲连接上做 read：
     * - SocketTimeoutException = 连接还在（客户端没关），继续等；
     * - read 返回 -1（EOF）或 IOException = 客户端已断开 → CAS 一次 active 后 interrupt waiter；
     * - handler 正常返回时 complete() 先置 active=false，避免把响应阶段的 EOF 误判为断连。
     * 探测是 best-effort：不占 worker，不改正常等待的 latch 语义；stop() 的 shutdownNow/close 仍会
     * 中断 waiter 并让探测线程退出。
     */
    private class WaiterDisconnectLease(
        private val socket: Socket,
        private val input: BufferedInputStream,
        private val waiter: Thread
    ) {
        private val active = AtomicBoolean(true)
        private val probe = Thread({ probeForDisconnect() }, "mcp-http-wait-probe").apply { isDaemon = true }

        fun start() { probe.start() }

        /** handler 已返回（即将/已经写响应）：不再把对端 EOF 当作断连信号。 */
        fun complete() { active.set(false) }

        private fun probeForDisconnect() {
            try {
                socket.soTimeout = WAIT_DISCONNECT_PROBE_MS
                while (active.get()) {
                    val byte = try {
                        input.read()
                    } catch (_: SocketTimeoutException) {
                        continue
                    } catch (_: IOException) {
                        -1
                    }
                    if (byte < 0 && active.compareAndSet(true, false)) {
                        waiter.interrupt()
                        return
                    }
                }
            } catch (_: Throwable) {
                // 探测是 best-effort：socket 已关闭/服务 stop() 时直接退出；正常等待与 stop() 的中断不受影响。
            }
        }
    }

    /** Returns true only when an admitted waiter now owns the connection's response and close. */
    private fun serve(socket: Socket, waiting: Executor?): Boolean {
        var corsOrigin: String? = null
        try {
            val input = BufferedInputStream(socket.getInputStream())
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(READ_TIMEOUT_MS.toLong())
            val header = readHeader(socket, input, deadline)
            val lines = header.split("\r\n")
            val requestLine = lines.first().split(' ')
            if (requestLine.size != 3 || requestLine[2] != "HTTP/1.1") throw HttpError(400, "Bad Request")
            val headers = linkedMapOf<String, String>()
            for (line in lines.drop(1)) {
                if (line.isEmpty()) continue
                val separator = line.indexOf(':')
                if (separator <= 0 || !line.substring(0, separator).all { it in HEADER_NAME_CHARS }) {
                    throw HttpError(400, "Bad Request")
                }
                val name = line.substring(0, separator).lowercase(Locale.ROOT)
                val value = line.substring(separator + 1).trim(' ', '\t')
                if (value.any { it.code < 0x20 && it != '\t' } || headers.put(name, value) != null) {
                    throw HttpError(400, "Bad Request")
                }
            }
            val path = requestLine[1].substringBefore('?')
            val origin = headers["origin"]
            val binary = path.startsWith(TRANSFER_PREFIX)
            if (!binary) corsOrigin = McpCors.allowedOrigin(origin)
            if ((origin != null && corsOrigin == null) || !validHost(headers["host"], socket)) {
                if (!binary) throw HttpError(403, "Forbidden")
                transferError(socket, 403, "FORBIDDEN")
                return false
            }
            if (binary) {
                serveTransfer(socket, input, requestLine[0], requestLine[1], headers)
                return false
            }
            val requestHandler = when (path) {
                "/mcp" -> handler
                "/mcp/core" -> coreHandler
                else -> null
            }
            if (requestLine[0] == "OPTIONS") {
                // Only a valid browser preflight gets the auth bypass. It never reaches the
                // handler, and an origin-less OPTIONS keeps the legacy 405 response.
                if (requestHandler == null) throw HttpError(404, "Not Found")
                val allowedOrigin = corsOrigin ?: throw HttpError(405, "Method Not Allowed")
                if (headers["access-control-request-method"] != McpCors.ALLOW_METHODS ||
                    !McpCors.allowsRequestHeaders(headers["access-control-request-headers"])) {
                    throw HttpError(405, "Method Not Allowed")
                }
                respondPreflight(socket, allowedOrigin)
                return false
            }
            // dev-1176：用户要求 MCP 完全免令牌（本机 + 局域网一致）。
            // 不再校验 Authorization（客户端可继续带 Bearer，但内容被忽略），
            // 安全边界依赖 MCP 只在本机/可信局域网开启；token 字段仍保留用于兼容配置。
            // 若未来要恢复：改回 MessageDigest.isEqual(tokenDigest, sha256(candidate)) 即可。
            if (requestHandler == null && path != "/") throw HttpError(404, "Not Found")
            if (requestLine[0] == "GET") {
                // MCP Streamable HTTP 客户端会先用 GET (Accept: text/event-stream) 探测 SSE；
                // 本服务无 SSE，必须返回 405 让客户端回退到 POST JSON-only 模式。
                // 仅对浏览器类请求(无 text/event-stream)返回只读状态页。
                if (headers["accept"].orEmpty().contains("text/event-stream", ignoreCase = true)) {
                    throw HttpError(405, "Method Not Allowed")
                }
                respondHtml(socket, pageProvider?.invoke() ?: defaultStatusPage(), corsOrigin)
                return false
            }
            if (requestHandler == null) throw HttpError(404, "Not Found")
            val version = headers["mcp-protocol-version"] ?: "2025-03-26"
            if (version !in SUPPORTED_VERSIONS) throw HttpError(400, "Unsupported Protocol Version")
            if (requestLine[0] != "POST") throw HttpError(405, "Method Not Allowed")
            if (headers.containsKey("expect")) throw HttpError(417, "Expectation Failed")
            if (!validContentType(headers["content-type"])) throw HttpError(415, "Unsupported Media Type")
            if (!acceptsResponse(headers["accept"])) throw HttpError(406, "Not Acceptable")
            val transfer = headers["transfer-encoding"]?.lowercase(Locale.ROOT)
            if (transfer != null && transfer != "chunked") throw HttpError(400, "Unsupported Transfer Encoding")
            if (transfer != null && headers.containsKey("content-length")) throw HttpError(400, "Ambiguous Body Framing")
            val body = if (transfer == "chunked") readChunked(socket, input, deadline) else {
                val lengthText = headers["content-length"] ?: throw HttpError(411, "Length Required")
                if (!lengthText.matches(Regex("[0-9]+"))) throw HttpError(400, "Bad Content Length")
                val length = lengthText.toLongOrNull() ?: throw HttpError(413, "Content Too Large")
                if (length > MAX_BODY_BYTES) throw HttpError(413, "Content Too Large")
                readExact(socket, input, deadline, length.toInt())
            }
            val message = try {
                val text = Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(body)).toString()
                parseJson(text)
            } catch (_: Exception) {
                respondJson(socket, 400, rpcError(null, -32700, "Parse error"), corsOrigin)
                return false
            }
            if (!message.isJsonObject || !validRequest(message.asJsonObject)) {
                respondJson(socket, 400, rpcError(null, -32600, "Invalid Request"), corsOrigin)
                return false
            }
            val request = message.asJsonObject
            if (!request.has("id")) {
                try {
                    requestHandler(request)
                    respond(socket, 202, "Accepted", origin = corsOrigin)
                } catch (_: Exception) {
                    // Notifications never receive a JSON-RPC response, even on handler failure.
                    respond(socket, 500, "Internal Server Error", origin = corsOrigin)
                }
                return false
            }
            if (waiting != null && McpRequestWaits.mayBlock(request)) {
                val responseOrigin = corsOrigin
                try {
                    waiting.execute {
                        // P0-02 T1：等待期间 handler 不读 socket，对端关闭（FIN/RST）要等响应写入才发现。
                        // 给已占用的 wait 槽起只读探测线程：空闲读按 WAIT_DISCONNECT_PROBE_MS 分片，
                        // 读到 EOF/IOException 就认定客户端已断开并 interrupt waiter；waitFor 的
                        // InterruptedException 分支会让它提前收尾并释放槽位。正常等待不经过这条路径。
                        val lease = WaiterDisconnectLease(socket, input, Thread.currentThread())
                        lease.start()
                        try { dispatchRpc(socket, request, requestHandler, responseOrigin, headers.getValue("host")) }
                        catch (_: IOException) { /* Client disconnected or service stopped. */ }
                        finally {
                            lease.complete()
                            finishConnection(socket)
                        }
                    }
                } catch (_: RejectedExecutionException) {
                    respondJson(socket, 503, waiterBusyBody(), responseOrigin)
                    return false
                }
                return true
            }
            dispatchRpc(socket, request, requestHandler, corsOrigin, headers.getValue("host"))
        } catch (e: HttpError) {
            runCatching { respond(socket, e.status, e.reason, origin = corsOrigin) }
        } catch (_: SocketTimeoutException) {
            runCatching { respond(socket, 408, "Request Timeout", origin = corsOrigin) }
        } catch (_: IOException) {
            // The peer may disconnect or the service may stop while a request is active.
        }
        return false
    }

    /** Only an opaque transfer ID crosses this route. Paths and commits go through tools/call. */
    private fun serveTransfer(socket: Socket, input: BufferedInputStream, method: String,
                              target: String, headers: Map<String, String>) {
        val store = transfers ?: return transferError(socket, 404, "NOT_FOUND")
        val suffix = target.substringBefore('?').removePrefix(TRANSFER_PREFIX)
        val stream = suffix.endsWith("/content")
        val id = suffix.removeSuffix("/content")
        if (!HEX_256.matches(id)) return transferError(socket, 404, "NOT_FOUND")
        if (method != "PUT" && method != "GET" && !(stream && method == "HEAD"))
            return transferError(socket, 405, "METHOD_NOT_ALLOWED")
        val timers = transferDeadlines ?: return transferError(socket, 503, "TRANSFER_BUSY")
        if (!transferSlots.tryAcquire()) return transferError(socket, 503, "TRANSFER_BUSY")
        try {
            // SO_TIMEOUT bounds reads only. A client that stops reading a download must
            // not retain the worker, socket and chunk forever.
            val progress = java.util.concurrent.atomic.AtomicLong(System.nanoTime())
            val timeout = timers.scheduleWithFixedDelay({
                if (System.nanoTime() - progress.get() >= TimeUnit.MILLISECONDS.toNanos(TRANSFER_TIMEOUT_MS))
                    runCatching { socket.close() }
            }, TRANSFER_TIMEOUT_MS, 1000, TimeUnit.MILLISECONDS)
            try {
                if (stream) {
                    if ('?' in target) throw HttpError(400, "Unexpected query")
                    socket.soTimeout = TRANSFER_TIMEOUT_MS.toInt()
                    val channel = McpTransferStream(store, socket, id, headers) { progress.set(System.nanoTime()) }
                    if (method == "PUT") {
                        val next = channel.upload(input)
                        respondJson(socket, 200, JsonObject().apply {
                            addProperty("offset", next)
                            addProperty("next", "file_resume(action=finish)")
                        }, null)
                    } else channel.download(head = method == "HEAD")
                    return
                }
                if ("expect" in headers) throw HttpError(417, "Expectation Failed")
                if ("transfer-encoding" in headers || "content-encoding" in headers || "range" in headers)
                    throw HttpError(400, "Unsupported transfer framing")
                val uploading = method == "PUT"
                val query = target.substringAfter('?', "").split('&')
                val fields = mutableMapOf<String, Long>()
                for (field in query) {
                    val key = field.substringBefore('=')
                    val value = field.substringAfter('=', "")
                    if (key in fields || (key != "offset" && (uploading || key != "length")))
                        throw HttpError(400, "Invalid transfer query")
                    fields[key] = unsignedLong(value)
                }
                val offset = fields["offset"] ?: throw HttpError(400, "Missing offset")
                val length = if (uploading) {
                    val type = headers["content-type"]
                    if (type != null && !type.equals("application/octet-stream", ignoreCase = true))
                        throw HttpError(415, "Expected application/octet-stream")
                    unsignedLong(headers["content-length"] ?: throw HttpError(411, "Length Required"))
                } else {
                    if ((headers["content-length"] ?: "0") != "0") throw HttpError(400, "Unexpected body")
                    fields["length"] ?: throw HttpError(400, "Missing length")
                }
                if (length > McpFileTransfers.MAX_CHUNK) throw HttpError(413, "Chunk too large")
                if (length == 0L || offset > Long.MAX_VALUE - length) throw HttpError(400, "Invalid range")
                if (uploading) {
                    val sha = headers["x-chunk-sha256"].orEmpty().lowercase(Locale.ROOT)
                    if (!HEX_256.matches(sha)) throw HttpError(400, "Invalid X-Chunk-SHA256")
                    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TRANSFER_TIMEOUT_MS)
                    val bytes = readExact(socket, input, deadline, length.toInt())
                    val next = store.put(id, offset, bytes, sha)
                    respondJson(socket, 200, JsonObject().apply { addProperty("offset", next) }, null)
                } else {
                    val bytes = store.get(id, offset, length.toInt())
                    respond(socket, 200, "OK", bytes, contentType = "application/octet-stream",
                        extraHeaders = listOf("X-Chunk-SHA256" to ToolkitIo.version(bytes),
                            "Cross-Origin-Resource-Policy" to "same-origin"))
                }
            } catch (e: TransferFailure) {
                transferError(socket, e.status, e.code, e.message ?: e.code)
            } catch (e: HttpError) {
                transferError(socket, e.status, "INVALID_TRANSFER_REQUEST", e.reason)
            } catch (_: SocketTimeoutException) {
                transferError(socket, 408, "TRANSFER_TIMEOUT")
            } catch (_: RuntimeException) {
                transferError(socket, 500, "TRANSFER_FAILED")
            } finally {
                timeout.cancel(false)
            }
        } catch (_: RejectedExecutionException) {
            // Listener stopped between header parsing and timer registration.
        } finally {
            transferSlots.release()
        }
    }

    private fun unsignedLong(value: String): Long {
        if (value.isEmpty() || value.any { it !in '0'..'9' }) throw HttpError(400, "Expected unsigned integer")
        return value.toLongOrNull() ?: throw HttpError(400, "Integer out of range")
    }

    private fun transferError(socket: Socket, status: Int, code: String, message: String = code) {
        val body = JsonObject().apply { addProperty("code", code); addProperty("message", message) }
        respond(socket, status, reasonPhraseFor(status), body.toString().toByteArray(), allow = "GET, PUT")
    }

    private fun dispatchRpc(socket: Socket, request: JsonObject,
                            handler: (JsonObject) -> JsonObject?, origin: String?, authority: String) {
        val response = try {
            handler(request) ?: rpcError(request.get("id"), -32603, "Internal error")
        } catch (_: Exception) {
            rpcError(request.get("id"), -32603, "Internal error")
        }
        if (transfers != null && request["method"].asString == "tools/call" && !response.has("error")) {
            val name = request["params"]?.takeIf { it.isJsonObject }?.asJsonObject
                ?.get("name")?.takeIf { it.isJsonPrimitive }?.asString
            if (name == "file_upload" || name == "file_download" || name == "file_resume")
                response["result"]?.takeIf { it.isJsonObject }?.let { attachStreamUrl(it.asJsonObject, authority) }
        }
        respondJson(socket, 200, response, origin)
    }

    // Host has already passed validHost (IP literal/localhost + optional port).
    // Preserve the incoming port for USB forwarding. Never trust forwarded headers.
    private fun attachStreamUrl(result: JsonObject, authority: String) {
        if (result["isError"]?.asBoolean == true) return
        val data = result.getAsJsonObject("structuredContent")?.getAsJsonObject("data") ?: return
        if (data["state"]?.asString != "active") return
        val id = data["transferId"]?.asString ?: return
        if (!HEX_256.matches(id)) return
        data.addProperty("streamUrl", "http://$authority$TRANSFER_PREFIX$id/content")
        result.getAsJsonArray("content")?.firstOrNull()?.asJsonObject
            ?.addProperty("text", McpFileTransferGuide.statusText(data))
    }

    private fun readHeader(socket: Socket, input: BufferedInputStream, deadline: Long): String {
        val output = ByteArrayOutputStream()
        var tail = 0
        while (output.size() < MAX_HEADER_BYTES) {
            updateTimeout(socket, deadline)
            val byte = input.read()
            if (byte < 0) throw HttpError(400, "Incomplete Header")
            if (byte > 0x7e || (byte < 0x20 && byte != 9 && byte != 10 && byte != 13)) {
                throw HttpError(400, "Bad Header")
            }
            output.write(byte)
            tail = (tail shl 8) or byte
            if (tail == 0x0d0a0d0a) return output.toString("US-ASCII").dropLast(4)
        }
        throw HttpError(431, "Request Header Fields Too Large")
    }

    private fun updateTimeout(socket: Socket, deadline: Long) {
        val remaining = deadline - System.nanoTime()
        if (remaining <= 0) throw SocketTimeoutException()
        socket.soTimeout = TimeUnit.NANOSECONDS.toMillis(remaining).coerceIn(1, READ_TIMEOUT_MS.toLong()).toInt()
    }

    private fun readExact(socket: Socket, input: BufferedInputStream, deadline: Long, size: Int): ByteArray {
        val body = ByteArray(size)
        var read = 0
        while (read < size) {
            updateTimeout(socket, deadline)
            val count = input.read(body, read, size - read)
            if (count < 0) throw HttpError(400, "Incomplete Body")
            read += count
        }
        return body
    }

    private fun readChunked(socket: Socket, input: BufferedInputStream, deadline: Long): ByteArray {
        val output = ByteArrayOutputStream()
        while (true) {
            val line = readAsciiLine(socket, input, deadline, MAX_CHUNK_LINE_BYTES)
            val sizeText = line.substringBefore(';').trim()
            if (!sizeText.matches(Regex("[0-9a-fA-F]+"))) throw HttpError(400, "Bad Chunk Size")
            val size = sizeText.toLongOrNull(16) ?: throw HttpError(413, "Content Too Large")
            if (size > MAX_BODY_BYTES || output.size().toLong() + size > MAX_BODY_BYTES) throw HttpError(413, "Content Too Large")
            if (size == 0L) {
                // Trailers are unnecessary for MCP and rejecting them avoids a second header parser.
                if (readAsciiLine(socket, input, deadline, MAX_CHUNK_LINE_BYTES).isNotEmpty()) throw HttpError(400, "Chunk Trailers Not Supported")
                return output.toByteArray()
            }
            output.write(readExact(socket, input, deadline, size.toInt()))
            if (readAsciiLine(socket, input, deadline, 2).isNotEmpty()) throw HttpError(400, "Bad Chunk Ending")
        }
    }

    private fun readAsciiLine(socket: Socket, input: BufferedInputStream, deadline: Long, max: Int): String {
        val output = ByteArrayOutputStream()
        var previous = -1
        while (output.size() <= max) {
            updateTimeout(socket, deadline)
            val byte = input.read()
            if (byte < 0) throw HttpError(400, "Incomplete Body")
            if (previous == 13 && byte == 10) return output.toString("US-ASCII").dropLast(1)
            if (byte > 0x7e || (byte < 0x20 && byte != 13)) throw HttpError(400, "Bad Chunk Framing")
            output.write(byte); previous = byte
        }
        throw HttpError(400, "Chunk Line Too Long")
    }

    private fun validHost(value: String?, socket: Socket): Boolean {
        if (value.isNullOrEmpty()) return false
        val hostName: String
        val portText: String?
        if (value.startsWith('[')) {
            val bracket = value.indexOf(']')
            if (bracket < 0) return false
            hostName = value.substring(1, bracket)
            if (!hostName.contains(':')) return false
            val suffix = value.substring(bracket + 1)
            if (suffix.isNotEmpty() && !suffix.startsWith(':')) return false
            portText = if (suffix.isEmpty()) null else suffix.substring(1)
        } else {
            if (value.count { it == ':' } > 1) return false
            hostName = value.substringBefore(':')
            portText = if (value.contains(':')) value.substringAfter(':') else null
        }
        // ADB/USB forwarding rewrites the destination port but keeps the original Host header
        // (for example 127.0.0.1:18790 -> device:8788). The host literal is the security
        // boundary here; requiring the forwarded port to equal the device port breaks every
        // normal desktop MCP client without adding DNS-rebinding protection.
        if (portText != null && (!portText.matches(Regex("[0-9]+")) || portText.toIntOrNull() !in 1..65535)) return false
        if (hostName.equals("localhost", ignoreCase = true)) return true
        // Only IP literals enter getByName: incoming Host values must never trigger DNS.
        val ipv4 = hostName.matches(Regex("[0-9]+(?:\\.[0-9]+){3}")) &&
            hostName.split('.').all { part -> part.toIntOrNull()?.let { it in 0..255 } == true }
        val ipv6 = hostName.contains(':') && hostName.matches(Regex("[0-9a-fA-F:]+"))
        if (!ipv4 && !ipv6) return false
        return try {
            val address = InetAddress.getByName(hostName)
            address.isLoopbackAddress || address == socket.localAddress
        } catch (_: Exception) { false }
    }

    private fun validContentType(value: String?): Boolean {
        val pieces = value?.split(';')?.map { it.trim().lowercase(Locale.ROOT) } ?: return false
        return pieces.first() == "application/json" && pieces.drop(1).all {
            it == "charset=utf-8" || it == "charset=\"utf-8\""
        }
    }

    private fun acceptsResponse(value: String?): Boolean {
        val types = value?.split(',')?.mapNotNull { item ->
            val parts = item.trim().lowercase(Locale.ROOT).split(';').map { it.trim() }
            val quality = parts.drop(1).firstOrNull { it.startsWith("q=") }?.substring(2)?.toDoubleOrNull() ?: 1.0
            parts.first().takeIf { quality > 0.0 }
        }.orEmpty()
        // Streamable HTTP clients should advertise JSON and SSE. This server intentionally has
        // no server-initiated SSE stream, so also accept the common JSON-only and wildcard forms
        // used by CLI bridges and older MCP SDKs.
        return types.any { it == "application/json" || it == "application/*" || it == "*/*" }
    }

    private fun validRequest(request: JsonObject): Boolean {
        val version = request.get("jsonrpc")
        val method = request.get("method")
        if (version == null || !version.isJsonPrimitive || !version.asJsonPrimitive.isString || version.asString != "2.0") return false
        if (method == null || !method.isJsonPrimitive || !method.asJsonPrimitive.isString || method.asString.isEmpty()) return false
        if (request.has("result") || request.has("error")) return false
        val params = request.get("params")
        if (params != null && !params.isJsonObject && !params.isJsonArray) return false
        val id = request.get("id") ?: return method.asString.startsWith("notifications/")
        return id.isJsonPrimitive && (id.asJsonPrimitive.isString || id.asJsonPrimitive.isNumber)
    }

    /** Gson 2.8's JsonParser enables lenient syntax, so keep JsonReader strict explicitly. */
    private fun parseJson(text: String): JsonElement = JsonReader(StringReader(text)).use { reader ->
        reader.isLenient = false
        val result = readJsonValue(reader, 0)
        check(reader.peek() == JsonToken.END_DOCUMENT)
        result
    }

    private fun readJsonValue(reader: JsonReader, depth: Int): JsonElement {
        check(depth <= MAX_JSON_DEPTH)
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> JsonObject().apply {
                reader.beginObject()
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    check(!has(name))
                    add(name, readJsonValue(reader, depth + 1))
                }
                reader.endObject()
            }
            JsonToken.BEGIN_ARRAY -> JsonArray().apply {
                reader.beginArray()
                while (reader.hasNext()) add(readJsonValue(reader, depth + 1))
                reader.endArray()
            }
            JsonToken.STRING -> JsonPrimitive(reader.nextString())
            JsonToken.NUMBER -> JsonPrimitive(BigDecimal(reader.nextString()))
            JsonToken.BOOLEAN -> JsonPrimitive(reader.nextBoolean())
            JsonToken.NULL -> { reader.nextNull(); JsonNull.INSTANCE }
            else -> error("Invalid JSON")
        }
    }

    private fun rpcError(id: JsonElement?, code: Int, message: String) = JsonObject().apply {
        addProperty("jsonrpc", "2.0")
        add("id", id ?: JsonNull.INSTANCE)
        add("error", JsonObject().apply { addProperty("code", code); addProperty("message", message) })
    }

    /** HTTP 原因短语：503 之前会被写成 “503 Bad Request”（`.4` 复核 J2）。 */
    private fun reasonPhraseFor(status: Int): String = when (status) {
        200 -> "OK"
        204 -> "No Content"
        400 -> "Bad Request"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        406 -> "Not Acceptable"
        408 -> "Request Timeout"
        409 -> "Conflict"
        410 -> "Gone"
        411 -> "Length Required"
        412 -> "Precondition Failed"
        413 -> "Content Too Large"
        415 -> "Unsupported Media Type"
        416 -> "Range Not Satisfiable"
        417 -> "Expectation Failed"
        422 -> "Unprocessable Content"
        429 -> "Too Many Requests"
        500 -> "Internal Server Error"
        503 -> "Service Unavailable"
        else -> if (status in 200..299) "OK" else "Error"
    }

    /**
     * 503 的结构化 body：字段形状与工具失败信封一致（`error` 是对象 + 顶层 `errorCode`），
     * 这样客户端可以像处理工具失败一样处理它（`.4` 复核 J6）。
     */
    private fun serviceBusyBody() = JsonObject().apply {
        add("error", JsonObject().apply {
            addProperty("code", "service_busy")
            addProperty("message", "MCP 连接队列已满（等待上限 $QUEUED_CONNECTIONS），本次请求未进入处理")
            addProperty("recoverable", true)
            addProperty("retrySameArguments", true)
        })
        addProperty("errorCode", "service_busy")
        addProperty("recovery", "稍后重试；若持续出现，先 get_status.mcp 看服务状态（listening/port/lastError），必要时重开 App 让服务拉起")
        addProperty("retryAfterMs", BUSY_RETRY_AFTER_MS)
    }

    /** Retry-After 的单位是整秒（向上取整），保证不低估退避时间。 */
    private fun waiterBusyBody() = JsonObject().apply {
        addProperty("ok", false)
        addProperty("errorCode", "wait_busy")
        addProperty("retryAfterMs", BUSY_RETRY_AFTER_MS)
        add("error", JsonObject().apply {
            addProperty("code", "wait_busy")
            addProperty("message", "同步等待已满。可非阻塞启动或按任务 ID 查询，然后退避重试。")
            addProperty("retryable", true)
            addProperty("maxWaiters", WAIT_WORKER_COUNT)
        })
    }

    private fun busyRetryAfterSeconds(): Long = (BUSY_RETRY_AFTER_MS + 999L) / 1000L

    /**
     * P0-02 T3：accept 队列已满时还没读请求。respond() 的 shutdownOutput 让客户端能读到 503；
     * 短暂 drain 未读请求直到对端关闭，避免 Linux close() 带未读数据触发 RST（Broken pipe）。
     * 有界等待：没有更多数据就尽早归还拒绝线程，持续发送的客户端有单独的总时限。
     */
    private fun drainRejectedRequest(socket: Socket) {
        try {
            socket.soTimeout = 200
            val input = socket.getInputStream()
            val buffer = ByteArray(1024)
            val deadline = System.nanoTime() + 750_000_000L
            while (System.nanoTime() < deadline) {
                try {
                    if (input.read(buffer) < 0) return
                } catch (_: SocketTimeoutException) {
                    return
                }
            }
        } catch (_: IOException) {
            // 对端已断开/reset：没有可读数据，正常结束。
        }
    }

    private fun respondJson(socket: Socket, status: Int, body: JsonObject, origin: String?) {
        respond(socket, status, reasonPhraseFor(status),
            body.toString().toByteArray(Charsets.UTF_8), origin)
    }

    private fun respondPreflight(socket: Socket, origin: String) {
        respond(socket, 204, "No Content", origin = origin, extraHeaders = listOf(
            "Access-Control-Allow-Methods" to McpCors.ALLOW_METHODS,
            "Access-Control-Allow-Headers" to McpCors.ALLOW_HEADERS,
            "Access-Control-Max-Age" to "600"
        ))
    }

    private fun respondHtml(socket: Socket, body: String, origin: String?) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Length: ${bytes.size}\r\nConnection: close\r\nCache-Control: no-store\r\n")
            if (origin != null) append("Access-Control-Allow-Origin: $origin\r\nVary: Origin\r\n")
            append("Content-Type: text/html; charset=utf-8\r\nX-Content-Type-Options: nosniff\r\n\r\n")
        }.toByteArray(Charsets.US_ASCII)
        socket.getOutputStream().apply { write(header); write(bytes); flush() }
        socket.shutdownOutput()
    }

    private fun defaultStatusPage(): String = """<!doctype html>
<html lang="zh-CN">
<head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>AI.js Pro · 脚本 MCP</title></head>
<body style="font-family:system-ui,-apple-system,'Segoe UI',sans-serif;background:#F7F7F7;color:#1F2328;margin:0;padding:28px 20px;">
<div style="max-width:720px;margin:0 auto;">
<h1 style="font-size:22px;margin:0 0 6px;">AI.js Pro · 脚本 MCP</h1>
<p style="color:#57606A;margin:0 0 20px;">Model Context Protocol 端点 — ${host}:${port}</p>
<div style="background:#fff;border:1px solid #E1E4E8;border-radius:12px;padding:18px 20px;">
<p style="margin:0 0 10px;"><strong>服务运行中</strong> · 完整目录在 <code>/mcp</code>${if (coreHandler != null) "，常用工具在 <code>/mcp/core</code>" else ""}。</p>
<p style="margin:0 0 4px;">浏览器无法直接"对话"，但可用支持 MCP 的客户端（VS Code、Claude、Codex 等）连接；
或复制下面的命令在终端验证：</p>
<pre style="background:#1F2328;color:#E6EDF3;border-radius:8px;padding:12px;overflow-x:auto;font-size:12px;line-height:1.6;">curl -X POST http://127.0.0.1:${port}/mcp \
  -H "Content-Type: application/json" \
  -H "Accept: application/json, text/event-stream" \
  -H "MCP-Protocol-Version: 2025-06-18" \
  -d '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"browser","version":"1.0"}}}'</pre>
<p style="margin:12px 0 0;color:#57606A;">连接配置可保留 <code>Authorization: Bearer &lt;token&gt;</code> 兼容客户端；当前局域网模式不校验令牌。逆向调用先读取 <code>reverse_guide</code>，再查 <code>reverse_capabilities</code> 和 <code>reverse_plan</code>。</p>
</div>
</div>
</body></html>"""

    private fun respond(
        socket: Socket,
        status: Int,
        reason: String,
        body: ByteArray = ByteArray(0),
        origin: String? = null,
        extraHeaders: List<Pair<String, String>> = emptyList(),
        contentType: String = "application/json; charset=utf-8",
        allow: String = "POST"
    ) {
        val header = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            append("Content-Length: ${body.size}\r\nConnection: close\r\nCache-Control: no-store\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            if (origin != null) append("Access-Control-Allow-Origin: $origin\r\nVary: Origin\r\n")
            extraHeaders.forEach { (name, value) -> append("$name: $value\r\n") }
            if (body.isNotEmpty()) append("Content-Type: $contentType\r\n")
            if (status == 401) append("WWW-Authenticate: Bearer realm=\"AI.js Pro MCP\"\r\n")
            if (status == 405) append("Allow: $allow\r\n")
            // W4 task-12 A：503 补标准退避头（Retry-After 单位是秒），与 body.retryAfterMs 同源。
            if (status == 503) append("Retry-After: " + busyRetryAfterSeconds() + "\r\n")
            append("\r\n")
        }.toByteArray(Charsets.US_ASCII)
        socket.getOutputStream().apply { write(header); write(body); flush() }
        socket.shutdownOutput()
    }

    private class HttpError(val status: Int, val reason: String) : IOException()

    companion object {
        private const val MAX_BODY_BYTES = 256 * 1024
        private const val TRANSFER_PREFIX = "/mcp/transfer/"
        private const val TRANSFER_TIMEOUT_MS = 20_000L
        private val HEX_256 = Regex("[0-9a-f]{64}")
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_CHUNK_LINE_BYTES = 128
        private const val MAX_JSON_DEPTH = 64
        private const val READ_TIMEOUT_MS = 5000
        private const val WORKER_COUNT = 4
        private const val REJECT_WORKERS = 4
        private const val WAIT_WORKER_COUNT = 2
        private const val QUEUED_CONNECTIONS = 16
        /** P0-02 T3：ServerSocket listen backlog（与 4 worker + QUEUED_CONNECTIONS 的排队容量无关）。 */
        private const val ACCEPT_BACKLOG = 128
        /** P0-02 T1：等待槽断连探测的单次空闲 read 超时。EOF 最多在一个周期内被发现。 */
        private const val WAIT_DISCONNECT_PROBE_MS = 250
        /** 503 的退避建议（毫秒）：body.retryAfterMs 与 HTTP Retry-After 头同源（W4 task-12 A）。 */
        private const val BUSY_RETRY_AFTER_MS = 1000L
        /** accept() 瞬时失败后的重试间隔；只影响异常路径，正常 accept 不等待。 */
        private const val ACCEPT_RETRY_DELAY_MS = 50L
        private const val HEADER_NAME_CHARS = "!#$%&'*+-.^_`|~0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
        // Some desktop bridges still send the last pre-Streamable-HTTP version while using the
        // modern POST endpoint. The message shapes used here are compatible with all three.
        private val SUPPORTED_VERSIONS = setOf("2024-11-05", "2025-03-26", "2025-06-18")
    }
}

/**
 * Strict, stateless CORS policy for the Streamable HTTP endpoint.
 *
 * Only browser Origins whose host is literally a loopback name/address are accepted. The
 * original header value is echoed unchanged, so no wildcard or arbitrary reflection is possible.
 */
internal object McpCors {
    val ALLOW_METHODS = "POST"
    val ALLOW_HEADERS = "Authorization, Content-Type, Accept, MCP-Protocol-Version, MCP-Session-Id"
    private val allowedHeaderNames = ALLOW_HEADERS.split(',').map { it.trim().lowercase(Locale.ROOT) }.toSet()
    private const val MAX_ORIGIN_LENGTH = 256

    fun allowedOrigin(value: String?): String? {
        if (value.isNullOrEmpty() || value.length > MAX_ORIGIN_LENGTH) return null
        // Origin is a serialized ASCII tuple. Reject whitespace, controls and non-ASCII instead
        // of trying to repair malformed values.
        if (value.any { it.code < 0x21 || it.code > 0x7e }) return null
        val schemeEnd = value.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = value.substring(0, schemeEnd).lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return null
        val authority = value.substring(schemeEnd + 3)
        if (authority.isEmpty()) return null
        if (authority.any { it == '/' || it == '\\' || it == '?' || it == '#' || it == '@' || it == ',' || it == ';' }) return null

        val host: String
        val port: String?
        if (authority.startsWith('[')) {
            val close = authority.indexOf(']')
            if (close < 0) return null
            host = authority.substring(1, close)
            if (host != "::1") return null
            val suffix = authority.substring(close + 1)
            if (suffix.isEmpty()) {
                port = null
            } else {
                if (!suffix.startsWith(':')) return null
                port = suffix.substring(1)
            }
        } else {
            if (authority.count { it == ':' } > 1) return null
            val separator = authority.indexOf(':')
            host = if (separator >= 0) authority.substring(0, separator) else authority
            port = if (separator >= 0) authority.substring(separator + 1) else null
            if (!host.equals("localhost", ignoreCase = true) && !isLoopbackIpv4(host)) return null
        }
        if (port != null && (!port.matches(Regex("[1-9][0-9]{0,4}")) || port.toInt() !in 1..65535)) return null
        return value
    }

    /** Requested headers are optional in a preflight, but every requested name must be allowed. */
    fun allowsRequestHeaders(value: String?): Boolean {
        if (value == null) return true
        val names = value.split(',').map { it.trim().lowercase(Locale.ROOT) }
        return names.isNotEmpty() && names.all { it.isNotEmpty() && it in allowedHeaderNames }
    }

    private fun isLoopbackIpv4(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4 || parts[0].toIntOrNull() != 127) return false
        return parts.all { part ->
            part.matches(Regex("[0-9]{1,3}")) && part.toIntOrNull()?.let { it in 0..255 } == true
        }
    }
}
