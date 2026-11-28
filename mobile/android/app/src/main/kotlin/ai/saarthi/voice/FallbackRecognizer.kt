package ai.saarthi.voice

/**
 * FallbackRecognizer (P5, 02 §8, H6) — L3/L4 fallback chain with 5-minute circuit breaker.
 * After 2 consecutive Wispr failures, routes to Android SpeechRecognizer for 5 minutes.
 */
class FallbackRecognizer(
    private val circuitBreakMs: Long = 5 * 60 * 1000L,
) {
    enum class Tier { L1_WISPR_WS, L2_WISPR_REST, L3_ANDROID_STT, L4_TYPED_INPUT }

    private var consecutiveErrors = 0
    private var openUntilMs = 0L

    fun currentTier(nowMs: Long = System.currentTimeMillis(), networkAvailable: Boolean = true): Tier {
        if (!networkAvailable) return Tier.L4_TYPED_INPUT
        if (nowMs < openUntilMs) return Tier.L3_ANDROID_STT
        return Tier.L1_WISPR_WS
    }

    fun recordWisprFailure(nowMs: Long = System.currentTimeMillis()): Tier {
        consecutiveErrors++
        if (consecutiveErrors >= 2) {
            openUntilMs = nowMs + circuitBreakMs
            return Tier.L3_ANDROID_STT
        }
        return Tier.L2_WISPR_REST
    }

    fun recordWisprSuccess() {
        consecutiveErrors = 0
        openUntilMs = 0L
    }
}
