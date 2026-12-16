package com.shilapi.xcertplay.media

import android.view.MotionEvent
import com.shilapi.xcertplay.airplay.AirPlayContact

/** Converts Android MotionEvents into normalized CarPlay touch contacts. */
object CarPlayTouchMapper {
    private const val MAX_CONTACTS = 2

    fun contacts(event: MotionEvent, viewWidth: Int, viewHeight: Int): List<AirPlayContact> =
        contacts(event, CarPlayVideoLayout(0f, 0f, viewWidth.toFloat(), viewHeight.toFloat()))

    // Standalone callers can keep using the two original entry points. A host with
    // its own input stream uses its own Gesture instead of sharing the UI thread's.
    private val currentGesture = object : ThreadLocal<Gesture>() {
        override fun initialValue() = Gesture()
    }

    fun contacts(event: MotionEvent, content: CarPlayVideoLayout): List<AirPlayContact> =
        currentGesture.get()!!.contacts(event, content)

    /** Android compacts pointer indexes after UP. HID slot IDs must survive that change. */
    class Gesture {
        private val pointers = IntArray(MAX_CONTACTS) { -1 }

        fun contacts(event: MotionEvent, content: CarPlayVideoLayout): List<AirPlayContact> {
            val width = content.width.coerceAtLeast(1f)
            val height = content.height.coerceAtLeast(1f)
            val action = event.actionMasked
            if (action == MotionEvent.ACTION_DOWN) pointers.fill(-1)
            for (slot in pointers.indices) {
                if (pointers[slot] >= 0 && event.findPointerIndex(pointers[slot]) < 0) pointers[slot] = -1
            }
            val liftedIndex = if (action == MotionEvent.ACTION_POINTER_UP) event.actionIndex else -1
            val allUp = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
            val contacts = ArrayList<AirPlayContact>(MAX_CONTACTS)
            for (index in 0 until event.pointerCount) {
                val id = event.getPointerId(index)
                var slot = pointers.indexOf(id)
                if (slot < 0) {
                    slot = pointers.indexOf(-1)
                    if (slot < 0) continue
                    pointers[slot] = id
                }
                contacts.add(
                    AirPlayContact(
                        id = slot,
                        x = ((event.getX(index) - content.left).toDouble() / width).coerceIn(0.0, 1.0),
                        y = ((event.getY(index) - content.top).toDouble() / height).coerceIn(0.0, 1.0),
                        down = !allUp && index != liftedIndex,
                    ),
                )
            }
            if (allUp) pointers.fill(-1)
            else if (liftedIndex >= 0) {
                val slot = pointers.indexOf(event.getPointerId(liftedIndex))
                if (slot >= 0) pointers[slot] = -1
            }
            return contacts
        }
    }
}
