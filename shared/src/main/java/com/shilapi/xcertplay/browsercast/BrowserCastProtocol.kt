package com.shilapi.xcertplay.browsercast

/**
 * Wire protocol constants and pure-Kotlin JSON parser/serializer shared between the embedded
 * LAN HTTP/WebSocket server and all phone-link adapters (iOS CarPlay + Android links).
 */
enum class BrowserCastPlatform(val id: String) {
    IDLE("idle"),
    IOS("ios"),
    ANDROID("android"),
}

enum class BrowserCastTouchAction(val wireName: String) {
    DOWN("down"),
    MOVE("move"),
    UP("up"),
    CANCEL("cancel"),
    ;

    companion object {
        fun fromWire(value: String?): BrowserCastTouchAction? =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) }
    }
}

data class BrowserCastTouchPointer(
    val id: Int,
    val x: Double,
    val y: Double,
    val down: Boolean,
)

data class BrowserCastTouchEvent(
    val action: BrowserCastTouchAction,
    val pointers: List<BrowserCastTouchPointer>,
)

enum class BrowserCastKey(val wireName: String) {
    HOME("home"),
    BACK("back"),
    VOICE("voice"),
    PLAY_PAUSE("play_pause"),
    NEXT("next"),
    PREV("prev"),
    NAV("nav"),
    MUSIC("music"),
    ;

    companion object {
        fun fromWire(value: String?): BrowserCastKey? =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) }
    }
}

data class BrowserCastStatus(
    val active: Boolean = false,
    val protocolId: String = "idle",
    val protocolLabel: String = "等待车联会话",
    val platform: BrowserCastPlatform = BrowserCastPlatform.IDLE,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val codec: String = "",
    val videoSupported: Boolean = true,
    val audioAvailable: Boolean = true,
    val clientCount: Int = 0,
    val port: Int = BrowserCastProtocol.DEFAULT_PORT,
    val hint: String = "",
)

sealed class BrowserCastClientCommand {
    data class Touch(val event: BrowserCastTouchEvent) : BrowserCastClientCommand()
    data class Key(val key: BrowserCastKey) : BrowserCastClientCommand()
    data object RequestKeyframe : BrowserCastClientCommand()
    data class AudioToggle(val enabled: Boolean) : BrowserCastClientCommand()
}

object BrowserCastProtocol {
    const val DEFAULT_PORT = 8899
    const val BIN_VIDEO_INIT: Byte = 0x01
    const val BIN_VIDEO_MEDIA: Byte = 0x02
    const val BIN_AUDIO_PCM: Byte = 0x03

    fun encodeStatusJson(status: BrowserCastStatus): String = buildString {
        append('{')
        append("\"t\":\"status\",")
        append("\"active\":").append(status.active).append(',')
        append("\"protocolId\":\"").append(escapeJson(status.protocolId)).append("\",")
        append("\"protocolLabel\":\"").append(escapeJson(status.protocolLabel)).append("\",")
        append("\"platform\":\"").append(status.platform.id).append("\",")
        append("\"videoWidth\":").append(status.videoWidth).append(',')
        append("\"videoHeight\":").append(status.videoHeight).append(',')
        append("\"codec\":\"").append(escapeJson(status.codec)).append("\",")
        append("\"videoSupported\":").append(status.videoSupported).append(',')
        append("\"audioAvailable\":").append(status.audioAvailable).append(',')
        append("\"clientCount\":").append(status.clientCount).append(',')
        append("\"port\":").append(status.port).append(',')
        append("\"hint\":\"").append(escapeJson(status.hint)).append('"')
        append('}')
    }

    /**
     * Parses a small client command JSON payload sent by the head-unit browser over WebSocket:
     * - `{"t":"touch","action":"down|move|up|cancel","pointers":[{"id":0,"x":0.5,"y":0.5,"down":true}]}`
     * - `{"t":"key","code":"home|back|voice|play_pause|next|prev|nav|music"}`
     * - `{"t":"req_idr"}`
     * - `{"t":"audio","enabled":true}`
     */
    fun parseClientCommand(json: String): BrowserCastClientCommand? {
        val trimmed = json.trim()
        if (trimmed.length < 2 || !trimmed.startsWith("{") || !trimmed.endsWith("}")) return null
        val type = extractString(trimmed, "t") ?: return null
        return when (type) {
            "req_idr" -> BrowserCastClientCommand.RequestKeyframe
            "key" -> {
                val code = BrowserCastKey.fromWire(extractString(trimmed, "code")) ?: return null
                BrowserCastClientCommand.Key(code)
            }
            "audio" -> {
                val enabled = extractBoolean(trimmed, "enabled") ?: return null
                BrowserCastClientCommand.AudioToggle(enabled)
            }
            "touch" -> {
                val action = BrowserCastTouchAction.fromWire(extractString(trimmed, "action")) ?: return null
                val pointers = extractPointers(trimmed)
                if (pointers.isEmpty()) return null
                BrowserCastClientCommand.Touch(BrowserCastTouchEvent(action, pointers))
            }
            else -> null
        }
    }

    fun packInitFrame(codecMime: String, initSegment: ByteArray): ByteArray {
        val codecBytes = codecMime.toByteArray(Charsets.UTF_8)
        val codecLen = codecBytes.size.coerceAtMost(255)
        val out = ByteArray(2 + codecLen + initSegment.size)
        out[0] = BIN_VIDEO_INIT
        out[1] = codecLen.toByte()
        System.arraycopy(codecBytes, 0, out, 2, codecLen)
        System.arraycopy(initSegment, 0, out, 2 + codecLen, initSegment.size)
        return out
    }

    fun packMediaFrame(mediaSegment: ByteArray): ByteArray {
        val out = ByteArray(1 + mediaSegment.size)
        out[0] = BIN_VIDEO_MEDIA
        System.arraycopy(mediaSegment, 0, out, 1, mediaSegment.size)
        return out
    }

    fun packAudioPcmFrame(
        sampleRate: Int,
        channels: Int,
        pcm: ByteArray,
        offset: Int,
        length: Int,
    ): ByteArray {
        val out = ByteArray(6 + length)
        out[0] = BIN_AUDIO_PCM
        out[1] = ((sampleRate ushr 24) and 0xff).toByte()
        out[2] = ((sampleRate ushr 16) and 0xff).toByte()
        out[3] = ((sampleRate ushr 8) and 0xff).toByte()
        out[4] = (sampleRate and 0xff).toByte()
        out[5] = channels.coerceIn(1, 2).toByte()
        System.arraycopy(pcm, offset, out, 6, length)
        return out
    }

    private fun extractPointers(json: String): List<BrowserCastTouchPointer> {
        val arrayMatch = Regex("\"pointers\"\\s*:\\s*\\[(.*?)\\]", RegexOption.DOT_MATCHES_ALL)
            .find(json) ?: return emptyList()
        val objMatches = Regex("\\{([^}]*)\\}").findAll(arrayMatch.groupValues[1])
        val result = ArrayList<BrowserCastTouchPointer>(4)
        for (obj in objMatches) {
            val body = obj.groupValues[1]
            val id = extractNumber(body, "id")?.toInt() ?: result.size
            val rawX = extractNumber(body, "x") ?: continue
            val rawY = extractNumber(body, "y") ?: continue
            if (!rawX.isFinite() || !rawY.isFinite()) continue
            val down = extractBoolean(body, "down") ?: true
            result.add(
                BrowserCastTouchPointer(
                    id = id.coerceIn(0, 9),
                    x = rawX.coerceIn(0.0, 1.0),
                    y = rawY.coerceIn(0.0, 1.0),
                    down = down,
                ),
            )
            if (result.size >= 5) break
        }
        return result
    }

    private fun extractString(json: String, key: String): String? {
        val regex = Regex("\"${Regex.escape(key)}\"\\s*:\\s*\"([^\"]*)\"")
        return regex.find(json)?.groupValues?.get(1)
    }

    private fun extractBoolean(json: String, key: String): Boolean? {
        val regex = Regex("\"${Regex.escape(key)}\"\\s*:\\s*(true|false)", RegexOption.IGNORE_CASE)
        return regex.find(json)?.groupValues?.get(1)?.lowercase()?.toBooleanStrictOrNull()
    }

    private fun extractNumber(json: String, key: String): Double? {
        val regex = Regex("\"${Regex.escape(key)}\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?)")
        return regex.find(json)?.groupValues?.get(1)?.toDoubleOrNull()
    }

    private fun escapeJson(s: String): String = buildString(s.length) {
        for (ch in s) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }
}
