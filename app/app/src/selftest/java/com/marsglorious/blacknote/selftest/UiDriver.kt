package com.marsglorious.blacknote.selftest

import com.marsglorious.blacknote.viewmodel.AppViewModel

/** Frame timing summary collected with FrameMetrics while something animated on screen. */
data class FrameStats(
    val frames: Int,
    val medianMs: Double,
    val p95Ms: Double,
    val maxMs: Double,
    /** Share of frames that took longer than one refresh period (dropped/janky). */
    val jankPct: Double,
    val refreshHz: Float,
) {
    override fun toString() =
        "$frames frames, median %.1f ms, p95 %.1f ms, max %.0f ms, %.0f%% over budget @%.0f Hz".format(medianMs, p95Ms, maxMs, jankPct, refreshHz)
}

/**
 * What the runner needs from the screen. Implemented by SelfTestActivity on the phone; absent
 * (null) in JVM tests, where the UI cases are reported as skipped.
 */
interface UiDriver {
    /** Show the real app screens (list/editor/trash/settings) bound to [vm]; null shows the test UI again. */
    suspend fun host(vm: AppViewModel?)
    /** Suspend until [n] more frames have been drawn; returns elapsed ms. */
    suspend fun frames(n: Int = 1): Double
    /** Drag the screen up [flings] times with injected touch events and collect frame stats. */
    suspend fun scroll(flings: Int, upward: Boolean = true): FrameStats
    /** Inject a tap at a fraction of the window size. */
    suspend fun tap(xFrac: Float, yFrac: Float)
    /** Type [text] as key events into the focused field; returns per-key ms until the next frame finished. */
    suspend fun type(text: String): List<Double>
    /** Whether the on-screen keyboard is showing. */
    suspend fun keyboardVisible(): Boolean
    /** Hide the on-screen keyboard if showing. */
    suspend fun hideKeyboard()
    /** Rotate (recreates the activity, like the real app); returns ms until the new screen drew. */
    suspend fun rotate(landscape: Boolean): Double
    /** Release the forced orientation. */
    suspend fun unlockOrientation()
}
