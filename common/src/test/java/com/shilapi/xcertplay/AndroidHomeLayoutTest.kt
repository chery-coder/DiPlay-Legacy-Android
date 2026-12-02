package com.shilapi.xcertplay

import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.mirroring.PrimaryPlatform
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "zh-rCN-w1024dp-h600dp-land")
class AndroidHomeLayoutTest {

    private val context get() = RuntimeEnvironment.getApplication()
    private var activity: DiPlayActivity? = null

    @After
    fun tearDown() {
        activity?.finish()
        context.getSharedPreferences("diplay", 0).edit().clear().commit()
        context.getSharedPreferences("diplay_onboarding", 0).edit().clear().commit()
    }

    @Test
    fun landscapeHeadUnitShowsAllFourProtocolCardsWithWrapContentHeight() {
        DiPlayPreferences.savePrimaryPlatform(context, PrimaryPlatform.ANDROID)

        val controller = Robolectric.buildActivity(DiPlayActivity::class.java).setup()
        val screen = controller.get()
        activity = screen

        val root = screen.findViewById<ViewGroup>(android.R.id.content)
        val allTexts = collectTextViews(root)
        val rendered = allTexts.map { it.text.toString() }

        assertTrue("ICCOA CarLink card must be present", rendered.any { it.contains("ICCOA CarLink") })
        assertTrue("Huawei HiCar card must be present", rendered.any { it == screen.getString(R.string.android_home_hicar_title) })
        assertTrue("Baidu CarLife+ card must be present", rendered.any { it.contains(screen.getString(R.string.carlife_waiting_title)) })
        assertTrue("Android Auto card must be present", rendered.any { it == "Android Auto" })
        assertTrue("Samsung CarLink card must be present", rendered.any { it == screen.getString(R.string.samsung_carlink_title) })
        assertTrue("Browser Cast card must be present", rendered.any { it == screen.getString(R.string.browser_cast_title) })

        // Verify all 6 launch buttons are visible and cards never use MATCH_PARENT height inside ScrollView.
        val launchLabels = listOf(
            screen.getString(R.string.android_home_carlink_launch),
            screen.getString(R.string.android_home_hicar_launch),
            screen.getString(R.string.android_home_carlife_launch),
            screen.getString(R.string.android_home_aa_launch),
            screen.getString(R.string.android_home_samsung_launch),
            screen.getString(R.string.android_home_browser_cast_launch),
        )
        launchLabels.forEach { label ->
            val btn = allTexts.firstOrNull { it.text.toString() == label }
            assertTrue("Launch button '$label' should exist", btn != null)
            assertEquals("Launch button '$label' should be visible", View.VISIBLE, btn!!.visibility)
        }

        // Every horizontal card row inside androidHome must keep WRAP_CONTENT height on its child cards.
        val horizontalCardRows = collectViews(root).filterIsInstance<LinearLayout>().filter { ll ->
            ll.orientation == LinearLayout.HORIZONTAL && ll.childCount == 2 &&
                ll.getChildAt(0) is LinearLayout && ll.getChildAt(1) is LinearLayout &&
                collectTextViews(ll).any {
                    it.text.toString() == "ICCOA CarLink" ||
                        it.text.toString() == "Android Auto" ||
                        it.text.toString() == screen.getString(R.string.samsung_carlink_title)
                }
        }
        assertEquals("Expected 3 horizontal card rows in 3x2 grid", 3, horizontalCardRows.size)
        horizontalCardRows.forEach { row ->
            for (i in 0 until row.childCount) {
                val lp = row.getChildAt(i).layoutParams
                assertEquals(
                    "Card inside ScrollView row must use WRAP_CONTENT height to avoid pushing row 2 off-screen",
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    lp.height,
                )
            }
        }
    }

    private fun collectViews(view: View): List<View> {
        val out = mutableListOf(view)
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                out.addAll(collectViews(view.getChildAt(i)))
            }
        }
        return out
    }

    private fun collectTextViews(view: View): List<TextView> =
        collectViews(view).filterIsInstance<TextView>()
}
