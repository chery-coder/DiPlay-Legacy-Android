package com.shilapi.xcertplay.carlife

import com.shilapi.xcertplay.adb.AnnexB
import com.shilapi.xcertplay.adb.AnnexBSplitter
import com.shilapi.xcertplay.carlife.CarLifeChannel.CMD
import com.shilapi.xcertplay.carlife.CarLifeChannel.CTRL
import com.shilapi.xcertplay.carlife.CarLifeChannel.VIDEO
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.Executors

/**
 * The head-unit half of the CarLife protocol.
 *
 * Transport-agnostic: operates identically whether over wireless Wi-Fi TCP sockets
 * ([CarLifeSocketTransport]) or over ADB tunnels ([CarLifeAdbTransport]).
 *
 * Compatible with Android 4.2+ (API 17).
 */
open class CarLifeSession(
    private val transport: CarLifeTransport,
    private val log: (String) -> Unit = {},
) : Closeable {

    private var cmdStream: CarLifeStream? = null
    private var videoStream: CarLifeStream? = null
    private var ctrlStream: CarLifeStream? = null

    private var cmdWriter: CarLifeFrameWriter? = null
    private var cmdReader: CarLifeFrameReader? = null
    private var videoReader: CarLifeFrameReader? = null
    private var videoWriter: CarLifeFrameWriter? = null
    private var ctrlWriter: CarLifeFrameWriter? = null

    @Volatile
    private var closed = false
    private val ctrlExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "carlife-ctrl-out") }
    private var heartbeatThread: Thread? = null
    private var cmdPumpThread: Thread? = null

    /** Encoded size the phone agreed to, once `VIDEO_ENCODER_INIT_DONE` has arrived. */
    @Volatile
    var videoWidth = 0
        private set

    @Volatile
    var videoHeight = 0
        private set

    /** True once the phone answered the version exchange with "match". */
    @Volatile
    var versionMatched = false
        private set

    /**
     * Opens the command channel, agrees a protocol version, asks for a video encoder and starts it.
     *
     * Returns false rather than throwing on a refusal: "the CarLife app is not running" is the ordinary
     * first outcome on a phone that has never been used this way, and the caller has to show a hint
     * instead of a stack trace.
     */
    fun handshake(
        deviceInfo: CarLifeDeviceInfo,
        width: Int,
        height: Int,
        frameRate: Int,
        timeoutMillis: Int = HANDSHAKE_TIMEOUT_MS,
    ): Boolean {
        val cmd = openChannel(CMD, timeoutMillis) ?: return false
        cmdStream = cmd
        val writer = CarLifeFrameWriter(CMD, cmd.outputStream())
        val reader = CarLifeFrameReader(CMD, cmd.inputStream())
        cmdWriter = writer
        cmdReader = reader

        // Version first: the phone drops every other message until the pair has been agreed.
        writer.write(CarLifeMessage.HU_PROTOCOL_VERSION, CarLifeProto.encodeProtocolVersion(1, 0))
        if (!awaitVersionMatch(timeoutMillis)) return false

        // Proactively provide statistics info with authorized vehicle channel (prevents unauthorized dialog)
        writer.write(CarLifeMessage.HU_STATISTICAL_INFO, CarLifeProto.encodeStatisticsInfo())
        writer.write(CarLifeMessage.HU_INFO, CarLifeProto.encodeDeviceInfo(deviceInfo))
        writer.write(
            CarLifeMessage.VIDEO_ENCODER_INIT,
            CarLifeProto.encodeVideoEncoderInfo(width, height, frameRate),
        )

        val deadline = System.currentTimeMillis() + timeoutMillis
        var encoderReady = false
        while (System.currentTimeMillis() < deadline && !encoderReady) {
            val frame = reader.read() ?: break
            log("carlife rx ${hex(frame.type)} (payload=${frame.payload.size}b)")
            when (frame.type) {
                CarLifeMessage.MD_INFO -> {
                    writer.write(CarLifeMessage.HU_STATISTICAL_INFO, CarLifeProto.encodeStatisticsInfo())
                    writer.write(CarLifeMessage.HU_INFO, CarLifeProto.encodeDeviceInfo(deviceInfo))
                }
                CarLifeMessage.MD_AUTHEN_RESULT, CarLifeMessage.MD_AUTHEN_RESPONSE -> {
                    writer.write(CarLifeMessage.HU_AUTHEN_RESULT, byteArrayOf())
                    writer.write(
                        CarLifeMessage.VIDEO_ENCODER_INIT,
                        CarLifeProto.encodeVideoEncoderInfo(width, height, frameRate),
                    )
                }
                CarLifeMessage.MD_FEATURE_CONFIG_REQUEST -> {
                    writer.write(CarLifeMessage.HU_FEATURE_CONFIG_RESPONSE)
                }
                CarLifeMessage.MD_FOREGROUND -> {
                    writer.write(CarLifeMessage.VEHICLE_FOREGROUND)
                    writer.write(CarLifeMessage.GO_TO_FOREGROUND)
                }
                CarLifeMessage.VIDEO_ENCODER_INIT_DONE, CarLifeMessage.VIDEO_ENCODER_READY -> {
                    if (frame.payload.isNotEmpty()) {
                        val info = CarLifeProto.decodeVideoEncoderInfo(frame.payload)
                        if (info.width > 0) videoWidth = info.width
                        if (info.height > 0) videoHeight = info.height
                        log("carlife encoder confirmed: ${videoWidth}x${videoHeight} @${info.frameRate}")
                    }
                    writer.write(CarLifeMessage.VIDEO_ENCODER_START)
                    writer.write(CarLifeMessage.GO_TO_FOREGROUND)
                    writer.write(CarLifeMessage.LAUNCH_MODE_NORMAL)
                    writer.write(CarLifeMessage.VEHICLE_FOREGROUND)
                    encoderReady = true
                }
                CarLifeMessage.CONNECT_EXCEPTION, CarLifeMessage.MD_EXIT -> {
                    log("carlife: phone aborted during setup (${hex(frame.type)})")
                    return false
                }
                else -> {
                    log("carlife: unhandled handshake message ${hex(frame.type)}")
                }
            }
        }

        if (!encoderReady) {
            log("carlife: proceeding to open video & start stream (fallback)")
            writer.write(CarLifeMessage.VIDEO_ENCODER_START)
            writer.write(CarLifeMessage.GO_TO_FOREGROUND)
            writer.write(CarLifeMessage.LAUNCH_MODE_NORMAL)
        }

        openVideoAndControl(timeoutMillis)
        return true
    }

    private fun awaitVersionMatch(timeoutMillis: Int): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            val frame = cmdReader!!.read() ?: return false
            if (frame.type == CarLifeMessage.PROTOCOL_VERSION_MATCH_STATUS) {
                val status = CarLifeProto.decodeSingleInt(frame.payload)
                versionMatched = status == CarLifeMessage.VERSION_MATCH_OK || status == 1 || status == 0
                log("carlife version match status=$status (accepted=$versionMatched)")
                return versionMatched
            }
            log("carlife cmd ${hex(frame.type)} before the version match, ignored")
        }
        log("carlife: no version match within ${timeoutMillis}ms")
        return false
    }

    private fun openVideoAndControl(timeoutMillis: Int) {
        openChannel(VIDEO, timeoutMillis)?.let {
            videoStream = it
            videoReader = CarLifeFrameReader(VIDEO, it.inputStream())
            videoWriter = CarLifeFrameWriter(VIDEO, it.outputStream())
        }
        openChannel(CTRL, timeoutMillis)?.let {
            ctrlStream = it
            ctrlWriter = CarLifeFrameWriter(CTRL, it.outputStream())
        }
        if (videoReader == null || ctrlWriter == null) {
            log("carlife: video=${videoReader != null} control=${ctrlWriter != null}")
        }

        cmdPumpThread = Thread({
            val reader = cmdReader ?: return@Thread
            while (!closed) {
                val frame = try {
                    reader.read()
                } catch (e: Exception) {
                    if (!closed) log("carlife cmd ended: ${e.message}")
                    break
                } ?: break
                when (frame.type) {
                    CarLifeMessage.MD_FEATURE_CONFIG_REQUEST -> {
                        cmdWriter?.write(CarLifeMessage.HU_FEATURE_CONFIG_RESPONSE)
                    }
                    CarLifeMessage.MD_FOREGROUND -> {
                        cmdWriter?.write(CarLifeMessage.VEHICLE_FOREGROUND)
                        cmdWriter?.write(CarLifeMessage.GO_TO_FOREGROUND)
                    }
                    CarLifeMessage.CARLIFE_MODULE_STATUS -> {
                        // ignore background status ticks
                    }
                    else -> {
                        log("carlife cmd rx: ${hex(frame.type)} (payload=${frame.payload.size}b)")
                    }
                }
            }
        }, "carlife-cmd-pump").apply { start() }

        heartbeatThread = Thread({
            while (!closed) {
                try {
                    Thread.sleep(2000)
                    if (closed) break
                    cmdWriter?.write(CarLifeMessage.VEHICLE_FOREGROUND)
                    videoWriter?.write(CarLifeMessage.VIDEO_HEARTBEAT, byteArrayOf())
                } catch (e: InterruptedException) {
                    break
                } catch (e: Exception) {
                    if (!closed) log("carlife foreground ping error: ${e.message}")
                    break
                }
            }
        }, "carlife-foreground-ping").apply { start() }
    }

    private fun openChannel(channel: CarLifeChannel, timeoutMillis: Int): CarLifeStream? {
        val stream = try {
            transport.openChannel(channel, timeoutMillis)
        } catch (error: IOException) {
            log("carlife ${channel.name}: ${error.message}")
            null
        }
        if (stream == null && channel == CMD) {
            log("carlife: ${channel.name} channel refused — is the CarLife app running on the phone?")
        }
        return stream
    }

    /**
     * Reads the video channel until it ends, feeding complete NAL units to [onNal].
     */
    fun pumpVideo(onNal: (ByteArray) -> Unit) {
        val reader = videoReader ?: return
        val splitter = AnnexBSplitter()
        while (true) {
            val frame = try {
                reader.read()
            } catch (error: IOException) {
                log("carlife video ended: ${error.message}")
                return
            } ?: return
            if (frame.type != CarLifeMessage.VIDEO_DATA) {
                if (frame.type == CarLifeMessage.VIDEO_HEARTBEAT) {
                    try {
                        videoWriter?.write(CarLifeMessage.VIDEO_HEARTBEAT, byteArrayOf())
                    } catch (_: Exception) {}
                } else {
                    log("carlife video rx non-data: ${hex(frame.type)} len=${frame.payload.size}")
                }
                continue
            }
            for (nal in splitter.feed(frame.payload)) onNal(AnnexB.withStartCode(nal))
        }
    }

    /** Sends one touch gesture, already mapped onto the encoded frame. Safe to call from the UI thread. */
    fun sendTouch(gesture: CarLifeTouchGesture, xInFrame: Int, yInFrame: Int) {
        if (closed) return
        val writer = ctrlWriter ?: return
        val type = CarLifeMessage.TOUCH_BY_GESTURE.getValue(gesture)
        val payload = CarLifeTouch.encode(xInFrame, yInFrame)
        ctrlExecutor.execute {
            if (!closed) {
                try {
                    writer.write(type, payload)
                } catch (e: Exception) {
                    if (!closed) log("carlife touch send error: ${e.message}")
                }
            }
        }
    }

    /** Sends a hard key, e.g. HOME or BACK, when the driver uses the dash buttons. */
    fun sendHardKey(keyCode: Int) {
        if (closed) return
        val writer = ctrlWriter ?: return
        val payload = ByteArray(4)
        payload[0] = (keyCode and 0xff).toByte()
        payload[1] = ((keyCode ushr 8) and 0xff).toByte()
        payload[2] = ((keyCode ushr 16) and 0xff).toByte()
        payload[3] = ((keyCode ushr 24) and 0xff).toByte()
        ctrlExecutor.execute {
            if (!closed) {
                try {
                    writer.write(CarLifeMessage.TOUCH_CAR_HARD_KEY_CODE, payload)
                } catch (e: Exception) {
                    if (!closed) log("carlife hardkey send error: ${e.message}")
                }
            }
        }
    }

    /** Asks the phone to pause its encoder; used when the head unit loses the foreground. */
    fun pauseVideo() {
        cmdWriter?.write(CarLifeMessage.VIDEO_ENCODER_PAUSE)
    }

    override fun close() {
        closed = true
        ctrlExecutor.shutdownNow()
        heartbeatThread?.interrupt()
        cmdPumpThread?.interrupt()
        heartbeatThread = null
        cmdPumpThread = null
        videoWriter = null
        runCatching { cmdStream?.close() }
        runCatching { videoStream?.close() }
        runCatching { ctrlStream?.close() }
        cmdStream = null
        videoStream = null
        ctrlStream = null
        runCatching { transport.close() }
    }

    private fun hex(value: Int) = "0x" + value.toUInt().toString(16).padStart(8, '0')

    private companion object {
        const val HANDSHAKE_TIMEOUT_MS = 8_000
    }
}
