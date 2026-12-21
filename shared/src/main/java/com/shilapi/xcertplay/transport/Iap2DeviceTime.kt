package com.shilapi.xcertplay.transport

import com.shilapi.xcertplay.airplay.TrustedWallClock
import com.shilapi.xcertplay.iap2.body.Iap2BodyReader
import com.shilapi.xcertplay.iap2.wire.Iap2Frame
import com.shilapi.xcertplay.iap2.wire.Iap2WireCodec
import java.util.Calendar
import java.util.Locale
import java.util.SimpleTimeZone

/**
 * Decodes iAP2 DeviceTimeUpdate (0x4E0B) sent by the iPhone and feeds it into [TrustedWallClock].
 *
 * Parameter layout from Iap2Endpoints.DEVICE_TIME_UPDATE:
 * - param 0: secondsSinceReferenceDate (U64, seconds since 1970-01-01 UTC or 2001-01-01 UTC)
 * - param 1: timeZoneOffsetMinutes (I16, signed minutes from UTC)
 * - param 2: daylightSavingsOffsetMinutes (I8, signed DST minutes)
 */
object Iap2DeviceTime {
    const val DEVICE_TIME_UPDATE = 0x4e0b
    const val APPLE_REFERENCE_EPOCH_OFFSET_SECONDS = 978_307_200L
    private const val MIN_UNIX_SECONDS = TrustedWallClock.MIN_PLAUSIBLE_EPOCH_MILLIS / 1_000L
    private const val MAX_UNIX_SECONDS = TrustedWallClock.MAX_PLAUSIBLE_EPOCH_MILLIS / 1_000L
    private const val MIN_APPLE_SECONDS = MIN_UNIX_SECONDS - APPLE_REFERENCE_EPOCH_OFFSET_SECONDS
    private const val MIN_UTC_OFFSET_MINUTES = -12 * 60
    private const val MAX_UTC_OFFSET_MINUTES = 14 * 60
    private const val MIN_DST_OFFSET_MINUTES = -60
    private const val MAX_DST_OFFSET_MINUTES = 120

    data class Decoded(
        val rawTimestamp: Long,
        val epochMillis: Long,
        val epochKind: String,
        val timeZoneOffsetMinutes: Int?,
        val daylightSavingsOffsetMinutes: Int?,
        val totalUtcOffsetMinutes: Int?,
    )

    fun decode(frame: Iap2Frame): Decoded? {
        if (frame.messageId != DEVICE_TIME_UPDATE) return null
        val body = Iap2BodyReader.of(frame)
        val rawParam = body.optionalRaw(0) ?: return null
        val raw = when (rawParam.size) {
            8 -> Iap2WireCodec.readU64(rawParam)
            4 -> Iap2WireCodec.readU32(rawParam)
            else -> return null
        }
        val (epochMillis, epochKind) = when {
            raw in MIN_UNIX_SECONDS..MAX_UNIX_SECONDS -> raw * 1_000L to "unix-sec"
            raw in MIN_APPLE_SECONDS until MIN_UNIX_SECONDS ->
                (raw + APPLE_REFERENCE_EPOCH_OFFSET_SECONDS) * 1_000L to "apple-2001-sec"
            TrustedWallClock.isPlausibleEpochMillis(raw) -> raw to "unix-ms"
            else -> return null
        }
        val tzMin = body.optionalRaw(1)
            ?.takeIf { it.size == 2 }
            ?.let { Iap2WireCodec.readI16(it) }
            ?.takeIf { it in MIN_UTC_OFFSET_MINUTES..MAX_UTC_OFFSET_MINUTES }
        val dstMin = body.optionalRaw(2)
            ?.takeIf { it.size == 1 }
            ?.let { Iap2WireCodec.readI8(it) }
            ?.takeIf { it in MIN_DST_OFFSET_MINUTES..MAX_DST_OFFSET_MINUTES }
        val totalOffset = tzMin?.let { tz ->
            (tz + (dstMin ?: 0)).coerceIn(MIN_UTC_OFFSET_MINUTES, MAX_UTC_OFFSET_MINUTES)
        }
        return Decoded(
            rawTimestamp = raw,
            epochMillis = epochMillis,
            epochKind = epochKind,
            timeZoneOffsetMinutes = tzMin,
            daylightSavingsOffsetMinutes = dstMin,
            totalUtcOffsetMinutes = totalOffset,
        )
    }

    /** Safely decodes 0x4E0B and records it into [TrustedWallClock]; never throws on unexpected payloads. */
    fun recordFrame(frame: Iap2Frame, onProgress: (String) -> Unit = {}): Boolean {
        if (frame.messageId != DEVICE_TIME_UPDATE) return false
        return runCatching {
            val decoded = decode(frame)
            if (decoded == null) {
                val summary = runCatching {
                    Iap2BodyReader.of(frame).list().joinToString(",") { "${it.id}:${it.payload.size}B" }
                }.getOrDefault("unparseable")
                onProgress("iap2 rx=0x4e0b device-time-update skipped params=[$summary]")
                return false
            }
            val accepted = TrustedWallClock.recordExternalEpochMillis(
                epochMillis = decoded.epochMillis,
                source = "iap2-time",
                utcOffsetMinutes = decoded.totalUtcOffsetMinutes,
            )
            val localTz = decoded.totalUtcOffsetMinutes?.let { SimpleTimeZone(it * 60_000, "iAP2") }
                ?: java.util.TimeZone.getDefault()
            val cal = Calendar.getInstance(localTz).apply { timeInMillis = decoded.epochMillis }
            val localStamp = String.format(
                Locale.US,
                "%04d-%02d-%02d %02d:%02d",
                cal.get(Calendar.YEAR),
                cal.get(Calendar.MONTH) + 1,
                cal.get(Calendar.DAY_OF_MONTH),
                cal.get(Calendar.HOUR_OF_DAY),
                cal.get(Calendar.MINUTE),
            )
            onProgress(
                "iap2 rx=0x4e0b device-time-update kind=${decoded.epochKind} " +
                    "tzMin=${decoded.timeZoneOffsetMinutes ?: "none"} " +
                    "dstMin=${decoded.daylightSavingsOffsetMinutes ?: "none"} " +
                    "local=$localStamp accepted=$accepted",
            )
            accepted
        }.getOrElse { error ->
            onProgress("iap2 rx=0x4e0b device-time-update error=${error.javaClass.simpleName}")
            false
        }
    }
}
