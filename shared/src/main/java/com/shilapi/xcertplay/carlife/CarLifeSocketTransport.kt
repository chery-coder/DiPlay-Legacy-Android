package com.shilapi.xcertplay.carlife

import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

/**
 * Direct TCP socket transport for Wireless CarLife.
 *
 * Connects directly to the Baidu CarLife App services running on the phone over Wi-Fi / Hotspot LAN.
 * Standard CarLife phone ports (CMD: 7240, VIDEO: 8240, CTRL: 9340, MEDIA: 9240, TTS: 9241, VR: 9242).
 *
 * Compatible with Android 4.2+ (API 17).
 */
class CarLifeSocketTransport(
    val host: String,
    private val log: (String) -> Unit = {},
) : CarLifeTransport {

    private val sockets = ConcurrentHashMap<CarLifeChannel, Socket>()
    private val auxSockets = ConcurrentHashMap<Int, Socket>()

    override fun openChannel(channel: CarLifeChannel, timeoutMillis: Int): CarLifeStream? {
        val port = channel.mdPort
        log("carlife-socket: connecting to $host:$port for ${channel.name}…")
        val socket = Socket()
        return try {
            socket.tcpNoDelay = true
            socket.keepAlive = true
            if (channel == CarLifeChannel.VIDEO) {
                socket.receiveBufferSize = 512 * 1024
            }
            val address = java.net.InetAddress.getByName(host)
            socket.connect(InetSocketAddress(address, port), timeoutMillis)
            sockets[channel] = socket
            log("carlife-socket: connected ${channel.name} to $host:$port")
            object : CarLifeStream {
                override fun inputStream(): InputStream = socket.getInputStream()
                override fun outputStream(): OutputStream = socket.getOutputStream()
                override fun setReadTimeout(timeoutMillis: Int) {
                    runCatching { socket.soTimeout = timeoutMillis.coerceAtLeast(0) }
                }
                override fun close() {
                    runCatching { socket.close() }
                    sockets.remove(channel)
                }
            }
        } catch (e: Exception) {
            runCatching { socket.close() }
            log("carlife-socket: failed connecting ${channel.name} to $host:$port: ${e.message}")
            null
        }
    }

    /**
     * Opens an auxiliary CarLife TCP port (e.g. port 9440 DATA channel required by OPPO Car+
     * and CarLife 2.0 loopback services) without altering the 6 standard [CarLifeChannel] entries.
     */
    fun openAuxiliaryPort(port: Int, timeoutMillis: Int = 1_500): CarLifeStream? {
        val socket = Socket()
        return try {
            socket.tcpNoDelay = true
            socket.keepAlive = true
            val address = java.net.InetAddress.getByName(host)
            socket.connect(InetSocketAddress(address, port), timeoutMillis)
            auxSockets[port] = socket
            log("carlife-socket: connected AUX port $host:$port")
            object : CarLifeStream {
                override fun inputStream(): InputStream = socket.getInputStream()
                override fun outputStream(): OutputStream = socket.getOutputStream()
                override fun setReadTimeout(timeoutMillis: Int) {
                    runCatching { socket.soTimeout = timeoutMillis.coerceAtLeast(0) }
                }
                override fun close() {
                    runCatching { socket.close() }
                    auxSockets.remove(port)
                }
            }
        } catch (e: Exception) {
            runCatching { socket.close() }
            log("carlife-socket: aux port $host:$port skipped (${e.message})")
            null
        }
    }

    override fun close() {
        for ((_, socket) in sockets) {
            runCatching { socket.close() }
        }
        sockets.clear()
        for ((_, socket) in auxSockets) {
            runCatching { socket.close() }
        }
        auxSockets.clear()
    }
}
