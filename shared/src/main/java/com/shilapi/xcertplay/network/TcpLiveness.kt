package com.shilapi.xcertplay.network

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import com.shilapi.xcertplay.compat.isRealSdkAtLeast
import com.shilapi.xcertplay.compat.realSdkInt
import java.net.Socket

/** Detect a vanished peer, without treating a legitimately idle CarPlay screen as a failure. */
internal object TcpLiveness {
    // Linux UAPI <linux/tcp.h>; Android's SDK omits these three OsConstants fields.
    private const val TCP_KEEPIDLE = 4
    private const val TCP_KEEPINTVL = 5
    private const val TCP_KEEPCNT = 6

    fun configure(socket: Socket, channel: String = "control", diagnostic: (String) -> Unit) {
        socket.keepAlive = true
        // Before 29, fromSocket owns the original descriptor rather than a duplicate.
        if (!isRealSdkAtLeast(29)) {
            diagnostic("TCP peer health tuning skipped channel=$channel api=${realSdkInt()}; relying on video idle watchdog")
            return
        }
        try {
            ParcelFileDescriptor.fromSocket(socket).use { duplicate ->
                val fd = duplicate.fileDescriptor
                Os.setsockoptInt(fd, OsConstants.IPPROTO_TCP, TCP_KEEPIDLE, 10)
                Os.setsockoptInt(fd, OsConstants.IPPROTO_TCP, TCP_KEEPINTVL, 3)
                Os.setsockoptInt(fd, OsConstants.IPPROTO_TCP, TCP_KEEPCNT, 3)
                Os.setsockoptInt(fd, OsConstants.IPPROTO_TCP, OsConstants.TCP_USER_TIMEOUT, 20_000)
                diagnostic("TCP peer health enabled channel=$channel idle=10s interval=3s count=3 deadline=20000ms")
            }
        } catch (failure: Exception) {
            diagnostic("TCP peer health tuning unavailable channel=$channel: ${failure.javaClass.simpleName}")
        }
    }
}
