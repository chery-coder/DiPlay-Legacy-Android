package com.shilapi.xcertplay.carlink.contract

/**
 * UIBC multi-touch action codes aligned with Android MotionEvent masked actions.
 */
enum class CarLinkTouchAction(val wireCode: Int) {
    DOWN(0),
    UP(1),
    MOVE(2),
    CANCEL(3),
    POINTER_DOWN(5),
    POINTER_UP(6),
    ;

    companion object {
        fun fromWireCode(code: Int): CarLinkTouchAction? = entries.firstOrNull { it.wireCode == code }
    }
}

/**
 * A single active touch pointer in normalized projection canvas coordinates.
 */
data class CarLinkTouchPointer(
    val id: Int,
    val x: Int,
    val y: Int,
) {
    init {
        require(id >= 0) { "Pointer id must be non-negative, got $id" }
        require(x >= 0 && y >= 0) { "Pointer coordinates must be non-negative, got ($x, $y)" }
    }
}

/**
 * A multi-touch input frame carrying all active pointers for UIBC pinch-zoom and gesture dispatch.
 */
data class CarLinkTouchEvent(
    val action: CarLinkTouchAction,
    val actionIndex: Int,
    val pointers: List<CarLinkTouchPointer>,
    val eventTimeMs: Long = 0L,
) {
    init {
        require(pointers.isNotEmpty()) { "CarLinkTouchEvent must carry at least one pointer" }
        require(actionIndex in pointers.indices) {
            "actionIndex $actionIndex out of bounds for ${pointers.size} pointers"
        }
    }
}
