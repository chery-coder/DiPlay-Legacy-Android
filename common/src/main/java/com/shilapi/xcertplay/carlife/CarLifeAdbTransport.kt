package com.shilapi.xcertplay.carlife

import com.shilapi.xcertplay.adb.AdbSession
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * CarLife transport using an ADB connection tunnel (for wired USB or ADB-over-TCP).
 */
class CarLifeAdbTransport(
    private val session: AdbSession,
    private val log: (String) -> Unit = {},
) : CarLifeTransport {

    private val streams = ConcurrentHashMap<CarLifeChannel, AdbSession.AdbStream>()

    override fun openChannel(channel: CarLifeChannel, timeoutMillis: Int): CarLifeStream? {
        val stream = try {
            session.open(channel.adbService, timeoutMillis)
        } catch (e: Exception) {
            log("carlife-adb: ${channel.name}: ${e.message}")
            null
        } ?: return null

        streams[channel] = stream
        return object : CarLifeStream {
            override fun inputStream(): InputStream = stream.inputStream()
            override fun outputStream(): OutputStream = stream.outputStream()
            override fun close() {
                runCatching { stream.close() }
                streams.remove(channel)
            }
        }
    }

    override fun close() {
        for ((_, stream) in streams) {
            runCatching { stream.close() }
        }
        streams.clear()
        runCatching { session.close() }
    }
}
