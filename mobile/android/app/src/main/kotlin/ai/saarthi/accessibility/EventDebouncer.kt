package ai.saarthi.accessibility

/**
 * EventDebouncer (P7, C5) — debounces AccessibilityEvents:
 * - 300 ms for window state changes
 * - 400 ms for content changes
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
     * Records a burst event and returns the generation token + delay (ms)
     * for trailing-edge 150 ms execution. Only the latest token should run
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
        pendingTrailingToken++
        pendingTrailingRunAtMs = 0L
    }

    fun hasSignatureChanged(newSignature: String): Boolean {
        if (newSignature == lastSignature) return false
        lastSignature = newSignature
        return true
    }
}
