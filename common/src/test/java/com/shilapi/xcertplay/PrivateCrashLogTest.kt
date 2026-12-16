package com.shilapi.xcertplay

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PrivateCrashLogTest {
    @get:Rule val dir = TemporaryFolder()

    @Test fun privateHistoryRedactsAndRotatesWithoutOverwritingSessions() {
        val failure = IllegalStateException("secret-token 192.168.1.5", Exception("private URL"))
        failure.stackTrace = Array(48) { StackTraceElement("com.example.Client", "connect", "private URL", it) }
        val session = dir.root.resolve("logs/previous.log")
        session.parentFile!!.mkdirs()
        session.writeText("keep session")
        repeat(200) { PrivateCrashLog.record(dir.root, "time", 17, it.toLong(), failure) }
        val logs = PrivateCrashLog.reportNames.map { dir.root.resolve("logs/$it") }
        assertTrue(logs.all { it.isFile && it.length() <= PrivateCrashLog.MAX_BYTES })
        val text = logs.joinToString { it.readText() }
        assertTrue(text.contains("threadId=199") && text.contains("Client.connect"))
        assertFalse(text.contains("secret-token") || text.contains("192.168") || text.contains("private URL"))
        assertEquals("keep session", session.readText())
        assertFalse(dir.root.resolve("diplay_crash.log").exists())
    }
}
