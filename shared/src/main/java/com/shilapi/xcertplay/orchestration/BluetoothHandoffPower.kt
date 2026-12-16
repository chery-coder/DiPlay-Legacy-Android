package com.shilapi.xcertplay.orchestration

/**
 * The experimental HFP fallback may only undo a power change that it actually made.
 * Keep the matching adapter and generation until restoring it has been accepted.
 */
internal class BluetoothHandoffPower {
    private var owner: Int? = null
    private var enable: (() -> Boolean)? = null

    @Synchronized
    fun disable(generation: Int, request: () -> Boolean, restore: () -> Boolean): Boolean {
        if (enable != null || !runCatching(request).getOrDefault(false)) return false
        owner = generation
        enable = restore
        return true
    }

    /** A null generation retires the whole stack, including an invalidated generation. */
    @Synchronized
    fun restore(generation: Int? = null): Boolean? {
        if (generation != null && generation != owner) return null
        val request = enable ?: return null
        val accepted = runCatching(request).getOrDefault(false)
        if (accepted) {
            enable = null
            owner = null
        }
        return accepted
    }
}
