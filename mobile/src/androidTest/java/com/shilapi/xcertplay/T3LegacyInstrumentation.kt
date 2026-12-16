package com.shilapi.xcertplay

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.runner.JUnitCore
import org.junit.runner.Request
import org.junit.runner.notification.Failure
import org.junit.runner.notification.RunListener

/** Avoids AndroidJUnitRunner's desugared constructor before KitKat installs secondary DEX files. */
class T3LegacyInstrumentation : Instrumentation() {
    private var testClass: String? = null
    override fun onCreate(arguments: Bundle?) {
        testClass = arguments?.getString("class")
        super.onCreate(arguments)
        androidx.multidex.MultiDex.installInstrumentation(context, targetContext)
        InstrumentationRegistry.registerInstance(this, arguments ?: Bundle())
        start()
    }

    override fun onStart() {
        val junit = JUnitCore()
        junit.addListener(object : RunListener() {
            override fun testStarted(description: org.junit.runner.Description) {
                sendStatus(1, Bundle().apply { putString("stream", "START ${description.methodName}\n") })
            }
            override fun testFailure(failure: Failure) {
                sendStatus(-2, Bundle().apply { putString("stream", failure.trace) })
            }
        })
        val requestedClass = testClass?.substringBefore('#')?.substringAfterLast('.')
        val suite = when (requestedClass) {
            "AapLegacyProjectionTlsTest" -> AapLegacyProjectionTlsTest::class.java
            "DiPlayLegacyUpdateTlsTest" -> DiPlayLegacyUpdateTlsTest::class.java
            else -> T3LegacyRuntimeTest::class.java
        }
        val method = testClass?.substringAfter('#', "")?.takeIf { it.isNotBlank() }
        val result = if (method == null) junit.run(suite) else junit.run(Request.method(suite, method))
        finish(if (result.wasSuccessful()) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply {
                putString("stream", "Tests run: ${result.runCount}, failures: ${result.failureCount}, ignored: ${result.ignoreCount}")
            })
    }
}
