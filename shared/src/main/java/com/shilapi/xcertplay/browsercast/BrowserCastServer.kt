package com.shilapi.xcertplay.browsercast

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Embedded LAN HTTP + RFC 6455 WebSocket server for Browser Cast mode.
 *
 * - Serves `GET /` with the self-contained touch-enabled MSE player ([BrowserCastWebPage]).
 * - Serves `GET /api/status` with live JSON diagnostics.
 * - Upgrades `GET /ws` to WebSocket, pushes fMP4 init/media segments & PCM16LE audio frames, and
 *   receives touch/key reverse-control commands from the head-unit browser.
 *
 * Non-blocking per-client outbound queues drop non-keyframe video frames when a slow browser falls
 * behind so the native head-unit rendering pipeline never stalls.
 */
class BrowserCastServer(
    private val requestedPort: Int = BrowserCastProtocol.DEFAULT_PORT,
    private val listener: Listener,
    private val log: (String) -> Unit = {},
) {

    interface Listener {
        fun onClientCountChanged(count: Int)
        fun onTouchCommand(event: BrowserCastTouchEvent)
        fun onKeyCommand(key: BrowserCastKey)
        fun onRequestKeyframe()
    }

    private val lock = Any()
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val clients = CopyOnWriteArrayList<ClientConnection>()

    @Volatile
    private var currentStatus = BrowserCastStatus(port = requestedPort)

    @Volatile
    private var cachedSps: ByteArray? = null

    @Volatile
    private var cachedPps: ByteArray? = null

    @Volatile
    private var cachedInitFrame: ByteArray? = null

    @Volatile
    private var cachedCodecMime: String = ""

    @Volatile
    private var cachedWidth: Int = 0

    @Volatile
    private var cachedHeight: Int = 0

    private val sequenceNumber = AtomicInteger(1)
    private val decodeTimeTicks = AtomicLong(0L)
    private var lastFrameWallMs = 0L

    /** Starts listening on [requestedPort] (or `requestedPort..requestedPort+10` if busy). */
    @Throws(IOException::class)
    fun start(): Int {
        if (running.get()) return boundPort()
        val socket = bindPort(requestedPort)
        serverSocket = socket
        running.set(true)
        currentStatus = currentStatus.copy(port = socket.localPort)
        acceptThread = Thread({ acceptLoop(socket) }, "browser-cast-accept").apply {
            isDaemon = true
            start()
        }
        log("BrowserCastServer listening on 0.0.0.0:${socket.localPort}")
        return socket.localPort
    }

    fun boundPort(): Int = serverSocket?.localPort ?: currentStatus.port

    fun clientCount(): Int = clients.size

    fun isRunning(): Boolean = running.get()

    fun updateStatus(status: BrowserCastStatus) {
        val normalized = status.copy(
            clientCount = clients.size,
            port = boundPort(),
        )
        currentStatus = normalized
        val text = BrowserCastProtocol.encodeStatusJson(normalized)
        for (client in clients) {
            client.enqueueText(text)
        }
    }

    /** Clears cached SPS/PPS/init segment when the active mirroring session ends or changes. */
    fun resetVideoStream() {
        synchronized(lock) {
            cachedSps = null
            cachedPps = null
            cachedInitFrame = null
            cachedCodecMime = ""
            cachedWidth = 0
            cachedHeight = 0
            sequenceNumber.set(1)
            decodeTimeTicks.set(0L)
            lastFrameWallMs = 0L
        }
        for (client in clients) {
            client.awaitingKeyframe = true
        }
    }

    /** Ingests an AirPlay-style `AVCDecoderConfigurationRecord` (`avcC`). */
    fun publishAvccConfig(avcC: ByteArray, width: Int, height: Int) {
        val pair = Fmp4Muxer.extractSpsPpsFromAvcc(avcC) ?: return
        applySpsPps(pair.first, pair.second, width, height)
    }

    /** Ingests an Annex-B frame (which may include SPS/PPS + IDR/P slices). */
    fun publishAnnexBFrame(annexB: ByteArray, width: Int, height: Int) {
        if (annexB.isEmpty()) return
        val nalus = Fmp4Muxer.splitAnnexBNalus(annexB)
        if (nalus.isEmpty()) return

        var sps: ByteArray? = null
        var pps: ByteArray? = null
        for (nal in nalus) {
            if (nal.isEmpty()) continue
            when (nal[0].toInt() and 0x1f) {
                7 -> sps = nal
                8 -> pps = nal
            }
        }
        if (sps != null && pps != null) {
            applySpsPps(sps, pps, width, height)
        } else if (sps != null) {
            synchronized(lock) { cachedSps = sps }
        } else if (pps != null) {
            val existingSps = cachedSps
            if (existingSps != null) applySpsPps(existingSps, pps, width, height)
        }

        if (cachedInitFrame == null || clients.isEmpty()) return

        val nowMs = System.currentTimeMillis()
        val deltaTicks = synchronized(lock) {
            val elapsedMs = if (lastFrameWallMs <= 0L) 33L else (nowMs - lastFrameWallMs).coerceIn(8L, 120L)
            lastFrameWallMs = nowMs
            ((elapsedMs * Fmp4Muxer.TIMESCALE) / 1000L).toInt().coerceAtLeast(1)
        }
        val pts = decodeTimeTicks.getAndAdd(deltaTicks.toLong())
        val seq = sequenceNumber.getAndIncrement()
        val seg = Fmp4Muxer.buildMediaSegment(
            nalus = nalus,
            sequenceNumber = seq,
            baseDecodeTime = pts,
            durationTicks = deltaTicks,
        ) ?: return

        val packet = BrowserCastProtocol.packMediaFrame(seg.bytes)
        for (client in clients) {
            if (client.awaitingKeyframe) {
                if (!seg.isKeyframe) continue
                client.awaitingKeyframe = false
            }
            client.enqueueBinary(packet, droppable = !seg.isKeyframe)
        }
    }

    fun publishPcmAudio(
        sampleRate: Int,
        channels: Int,
        pcm: ByteArray,
        offset: Int = 0,
        length: Int = pcm.size - offset,
    ) {
        if (length <= 0 || clients.isEmpty()) return
        val anyAudio = clients.any { it.audioEnabled }
        if (!anyAudio) return
        val packet = BrowserCastProtocol.packAudioPcmFrame(sampleRate, channels, pcm, offset, length)
        for (client in clients) {
            if (client.audioEnabled) {
                client.enqueueBinary(packet, droppable = true)
            }
        }
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptThread?.interrupt()
        acceptThread = null
        for (client in clients) {
            client.close()
        }
        clients.clear()
        resetVideoStream()
        listener.onClientCountChanged(0)
    }

    private fun applySpsPps(sps: ByteArray, pps: ByteArray, width: Int, height: Int) {
        val safeW = if (width > 0) width else cachedWidth.coerceAtLeast(1280)
        val safeH = if (height > 0) height else cachedHeight.coerceAtLeast(720)
        val newInitPacket: ByteArray?
        val mime: String
        synchronized(lock) {
            val sameConfig = cachedSps != null && cachedPps != null &&
                cachedSps.contentEquals(sps) && cachedPps.contentEquals(pps) &&
                cachedWidth == safeW && cachedHeight == safeH
            if (sameConfig && cachedInitFrame != null) return

            cachedSps = sps
            cachedPps = pps
            cachedWidth = safeW
            cachedHeight = safeH
            mime = Fmp4Muxer.codecMime(sps)
            cachedCodecMime = mime
            val initSeg = Fmp4Muxer.buildInitSegment(sps, pps, safeW, safeH)
            newInitPacket = BrowserCastProtocol.packInitFrame(mime, initSeg)
            cachedInitFrame = newInitPacket
            sequenceNumber.set(1)
            decodeTimeTicks.set(0L)
        }
        if (newInitPacket != null) {
            val updated = currentStatus.copy(
                videoWidth = safeW,
                videoHeight = safeH,
                codec = mime,
                clientCount = clients.size,
                port = boundPort(),
            )
            currentStatus = updated
            val statusJson = BrowserCastProtocol.encodeStatusJson(updated)
            for (client in clients) {
                client.awaitingKeyframe = true
                client.enqueueText(statusJson)
                client.enqueueBinary(newInitPacket, droppable = false)
            }
        }
    }

    private fun bindPort(startPort: Int): ServerSocket {
        if (startPort == 0) {
            return ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(0))
            }
        }
        var lastError: IOException? = null
        for (candidate in startPort..(startPort + 10)) {
            val s = ServerSocket()
            try {
                s.reuseAddress = true
                s.bind(InetSocketAddress(candidate))
                return s
            } catch (e: IOException) {
                lastError = e
                runCatching { s.close() }
            }
        }
        throw lastError ?: IOException("Unable to bind BrowserCastServer port $startPort")
    }

    private fun acceptLoop(server: ServerSocket) {
        while (running.get() && !server.isClosed) {
            val socket = try {
                server.accept()
            } catch (_: IOException) {
                if (!running.get()) break
                continue
            }
            Thread({ handleSocket(socket) }, "browser-cast-conn").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun handleSocket(socket: Socket) {
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = 10_000
            val input = BufferedInputStream(socket.getInputStream(), 8192)
            val output = socket.getOutputStream()

            val requestLine = readHttpLine(input) ?: run {
                socket.close()
                return
            }
            val parts = requestLine.split(' ')
            if (parts.size < 2) {
                writeHttp(output, 400, "text/plain; charset=utf-8", "Bad Request".toByteArray())
                socket.close()
                return
            }
            val path = parts[1].substringBefore('?')
            val headers = HashMap<String, String>()
            while (true) {
                val line = readHttpLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] =
                        line.substring(colon + 1).trim()
                }
            }

            val upgrade = headers["upgrade"]
            val wsKey = headers["sec-websocket-key"]
            if (path == "/ws" && upgrade.equals("websocket", ignoreCase = true) && !wsKey.isNullOrBlank()) {
                val accept = BrowserCastWebSocket.computeAcceptKey(wsKey)
                val handshake = buildString {
                    append("HTTP/1.1 101 Switching Protocols\r\n")
                    append("Upgrade: websocket\r\n")
                    append("Connection: Upgrade\r\n")
                    append("Sec-WebSocket-Accept: ").append(accept).append("\r\n\r\n")
                }
                output.write(handshake.toByteArray(Charsets.US_ASCII))
                output.flush()
                socket.soTimeout = 0
                serveWebSocket(socket, input, output)
                return
            }

            when (path) {
                "/", "/index.html" -> {
                    val body = BrowserCastWebPage.html().toByteArray(Charsets.UTF_8)
                    writeHttp(output, 200, "text/html; charset=utf-8", body)
                }
                "/api/status" -> {
                    val status = currentStatus.copy(clientCount = clients.size, port = boundPort())
                    val body = BrowserCastProtocol.encodeStatusJson(status).toByteArray(Charsets.UTF_8)
                    writeHttp(output, 200, "application/json; charset=utf-8", body)
                }
                else -> {
                    writeHttp(output, 404, "text/plain; charset=utf-8", "Not Found".toByteArray())
                }
            }
            socket.close()
        } catch (_: Exception) {
            runCatching { socket.close() }
        }
    }

    private fun serveWebSocket(socket: Socket, input: InputStream, output: OutputStream) {
        val conn = ClientConnection(socket, output)
        clients.add(conn)
        conn.startWriter()

        val statusNow = currentStatus.copy(clientCount = clients.size, port = boundPort())
        currentStatus = statusNow
        conn.enqueueText(BrowserCastProtocol.encodeStatusJson(statusNow))
        cachedInitFrame?.let { conn.enqueueBinary(it, droppable = false) }
        listener.onClientCountChanged(clients.size)
        listener.onRequestKeyframe()

        try {
            while (running.get() && !conn.closed) {
                val frame = BrowserCastWebSocket.readFrame(input) ?: break
                when (frame.opcode) {
                    BrowserCastWebSocket.OPCODE_CLOSE -> break
                    BrowserCastWebSocket.OPCODE_PING -> conn.enqueuePong(frame.payload)
                    BrowserCastWebSocket.OPCODE_TEXT -> {
                        val text = String(frame.payload, Charsets.UTF_8)
                        when (val cmd = BrowserCastProtocol.parseClientCommand(text)) {
                            is BrowserCastClientCommand.Touch -> listener.onTouchCommand(cmd.event)
                            is BrowserCastClientCommand.Key -> listener.onKeyCommand(cmd.key)
                            BrowserCastClientCommand.RequestKeyframe -> listener.onRequestKeyframe()
                            is BrowserCastClientCommand.AudioToggle -> conn.audioEnabled = cmd.enabled
                            null -> Unit
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Client disconnected or network closed.
        } finally {
            clients.remove(conn)
            conn.close()
            currentStatus = currentStatus.copy(clientCount = clients.size, port = boundPort())
            listener.onClientCountChanged(clients.size)
        }
    }

    private fun readHttpLine(input: InputStream): String? {
        val out = ByteArrayOutputStream(128)
        while (true) {
            val b = input.read()
            if (b < 0) return if (out.size() == 0) null else out.toString("US-ASCII")
            if (b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
            if (out.size() > 8192) throw IOException("HTTP header line too long")
        }
        return out.toString("US-ASCII")
    }

    private fun writeHttp(output: OutputStream, status: Int, contentType: String, body: ByteArray) {
        val statusText = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            else -> "Not Found"
        }
        val headers = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(statusText).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(Charsets.US_ASCII))
        output.write(body)
        output.flush()
    }

    private class ClientConnection(
        private val socket: Socket,
        private val output: OutputStream,
    ) {
        private data class OutboundItem(val opcode: Int, val payload: ByteArray, val droppable: Boolean)

        private val queue = ArrayBlockingQueue<OutboundItem>(28)
        @Volatile var closed = false
        @Volatile var awaitingKeyframe = true
        @Volatile var audioEnabled = false
        private var writerThread: Thread? = null

        fun startWriter() {
            writerThread = Thread({
                try {
                    while (!closed) {
                        val item = queue.take()
                        if (closed) break
                        BrowserCastWebSocket.writeFrame(output, item.opcode, item.payload)
                    }
                } catch (_: Exception) {
                    close()
                }
            }, "browser-cast-ws-out").apply {
                isDaemon = true
                start()
            }
        }

        fun enqueueText(text: String) {
            if (closed) return
            enqueue(OutboundItem(BrowserCastWebSocket.OPCODE_TEXT, text.toByteArray(Charsets.UTF_8), droppable = false))
        }

        fun enqueueBinary(payload: ByteArray, droppable: Boolean) {
            if (closed) return
            enqueue(OutboundItem(BrowserCastWebSocket.OPCODE_BINARY, payload, droppable = droppable))
        }

        fun enqueuePong(payload: ByteArray) {
            if (closed) return
            enqueue(OutboundItem(BrowserCastWebSocket.OPCODE_PONG, payload, droppable = true))
        }

        private fun enqueue(item: OutboundItem) {
            if (queue.offer(item)) return
            if (item.droppable) return
            // Drop oldest queued item to make room for status or init/keyframe packets.
            queue.poll()
            queue.offer(item)
        }

        fun close() {
            if (closed) return
            closed = true
            writerThread?.interrupt()
            runCatching { socket.close() }
        }
    }
}
