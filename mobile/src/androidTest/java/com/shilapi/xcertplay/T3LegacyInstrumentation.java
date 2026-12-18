package com.shilapi.xcertplay;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;
import androidx.multidex.MultiDex;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.runner.Description;
import org.junit.runner.JUnitCore;
import org.junit.runner.Request;
import org.junit.runner.Result;
import org.junit.runner.notification.Failure;
import org.junit.runner.notification.RunListener;

/**
 * Dalvik verifies the runner before secondary DEX files are installed. Keep this bootstrap
 * free of Kotlin extension calls and kotlin.Unit, including code that runs after install.
 */
public final class T3LegacyInstrumentation extends Instrumentation {
    private String testClass;

    @Override public void onCreate(Bundle arguments) {
        testClass = arguments == null ? null : arguments.getString("class");
        super.onCreate(arguments);
        MultiDex.installInstrumentation(getContext(), getTargetContext());
        InstrumentationRegistry.registerInstance(this, arguments == null ? new Bundle() : arguments);
        start();
    }

    private static Bundle stream(String message) {
        Bundle out = new Bundle();
        out.putString("stream", message);
        return out;
    }

    @Override public void onStart() {
        JUnitCore junit = new JUnitCore();
        junit.addListener(new RunListener() {
            @Override public void testStarted(Description description) {
                sendStatus(1, stream("START " + description.getMethodName() + "\n"));
            }

            @Override public void testFailure(Failure failure) {
                sendStatus(-2, stream(failure.getTrace()));
            }
        });
        String selected = testClass == null ? "" : testClass;
        int delimiter = selected.indexOf('#');
        String name = delimiter < 0 ? selected : selected.substring(0, delimiter);
        String method = delimiter < 0 ? "" : selected.substring(delimiter + 1).trim();
        String simple = name.substring(name.lastIndexOf('.') + 1);
        Class<?> suite;
        if ("AapLegacyProjectionTlsTest".equals(simple)) {
            suite = AapLegacyProjectionTlsTest.class;
        } else if ("AapServiceLifecycleTest".equals(simple)) {
            suite = AapServiceLifecycleTest.class;
        } else if ("DiPlayLegacyUpdateTlsTest".equals(simple)) {
            suite = DiPlayLegacyUpdateTlsTest.class;
        } else if (simple.isEmpty() || "T3LegacyRuntimeTest".equals(simple)) {
            suite = T3LegacyRuntimeTest.class;
        } else {
            finish(Activity.RESULT_CANCELED, stream("Unknown test class " + name));
            return;
        }
        Result result = junit.run(method.isEmpty() ? Request.aClass(suite) : Request.method(suite, method));
        finish(result.wasSuccessful() ? Activity.RESULT_OK : Activity.RESULT_CANCELED,
                stream("Tests run: " + result.getRunCount() + ", failures: " + result.getFailureCount()
                        + ", ignored: " + result.getIgnoreCount()));
    }
}
