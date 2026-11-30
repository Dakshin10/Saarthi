package ai.saarthi.accessibility

/**
 * EventDebouncer (P7, C5) — low-latency debouncer for AccessibilityEvents:
 * - Zero leading delay when window state / package / class transitions occur
 * - 35 ms leading / 50 ms trailing settle on content bursts during Live Mode
 * - Ignores Saarthi's own overlay windows
 * - Re-snapshots only on signature change
 */
class EventDebouncer(
    private val windowDebounceMs: Long = 150L,
    private val contentDebounceMs: Long = 150L,
) {
    private var lastWindowEventMs = 0L
    private var lastContentEventMs = 0L
    private var lastSignature: String? = null
    private var lastProcessedWindowKey: String? = null
    private var pendingTrailingToken = 0L
    private var pendingTrailingRunAtMs = 0L

    fun shouldProcess(
        packageName: String,
        isWindowStateChange: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (packageName == "ai.saarthi") return false
        return if (isWindowStateChange) {
            if (nowMs - lastWindowEventMs < windowDebounceMs) false
            else {
                lastWindowEventMs = nowMs
                true
            }
        } else {
            if (nowMs - lastContentEventMs < contentDebounceMs) false
            else {
                lastContentEventMs = nowMs
                true
            }
        }
    }

    /**
     * Bypasses window debounce immediately whenever [packageName] or [windowClass] transitions,
     * keeping navigation reaction sub-frame without waiting for settle intervals.
     */
    fun shouldProcessFast(
        packageName: String,
        windowClass: String?,
        isWindowStateChange: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (packageName == "ai.saarthi") return false
        if (isWindowStateChange) {
            val winKey = "$packageName|${windowClass.orEmpty()}"
            if (winKey != lastProcessedWindowKey) {
                lastProcessedWindowKey = winKey
                lastWindowEventMs = nowMs
                return true
            }
        }
        return shouldProcess(packageName, isWindowStateChange, nowMs)
    }

    /**
     * Records a burst event and returns the generation token + delay (ms)
     * for trailing-edge execution. Only the latest token should run
     * once `nowMs >= pendingTrailingRunAtMs`.
     */
    fun scheduleTrailing(
        packageName: String,
        delayMs: Long = contentDebounceMs,
        nowMs: Long = System.currentTimeMillis(),
    ): Pair<Long, Long>? {
        if (packageName == "ai.saarthi") return null
        pendingTrailingToken++
        pendingTrailingRunAtMs = nowMs + delayMs
        return pendingTrailingToken to delayMs
    }

    fun shouldExecuteTrailing(token: Long, nowMs: Long = System.currentTimeMillis()): Boolean {
        return token == pendingTrailingToken && nowMs >= pendingTrailingRunAtMs
    }

    fun reset() {
        lastWindowEventMs = 0L
        lastContentEventMs = 0L
        lastProcessedWindowKey = null
        pendingTrailingToken++
        pendingTrailingRunAtMs = 0L
    }

    fun hasSignatureChanged(newSignature: String): Boolean {
        if (newSignature == lastSignature) return false
        lastSignature = newSignature
        return true
    }
}
