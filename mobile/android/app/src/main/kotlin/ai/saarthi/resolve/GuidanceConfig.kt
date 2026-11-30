package ai.saarthi.resolve

/**
 * Single source of truth for all tunable thresholds, timeouts, and weights in Guidance Engine v2.
 * No magic numbers in resolver, navigator, settle detector, or overlay logic.
 */
object GuidanceConfig {
    // Signature scoring bands
    const val SIGNATURE_MATCH_THRESHOLD = 0.75f
    const val SIGNATURE_AMBIGUOUS_THRESHOLD = 0.50f

    // Signature scoring weights
    const val WEIGHT_WINDOW_KIND = 0.15f
    const val WEIGHT_TITLE = 0.20f
    const val WEIGHT_MUST_HAVE = 0.30f
    const val WEIGHT_FINGERPRINT = 0.25f
    const val WEIGHT_ACTIVITY_HINT = 0.10f
    const val PENALTY_MUST_NOT_HAVE = 0.40f

    // Event settle & loading timeouts (ms)
    const val SETTLE_QUIET_MS = 350L
    const val SETTLE_CAP_MS = 1500L
    const val SLOW_LOADING_MS = 3000L
    const val OFF_APP_GRACE_MS = 4000L
    const val IDLE_STAGE_1_MS = 10_000L
    const val IDLE_STAGE_2_MS = 25_000L

    // Click attribution & target resolution
    const val CLICK_BOUNDS_IOU_THRESHOLD = 0.60f
    const val AMBIGUITY_GAP = 0.08f
    const val RESOLVE_THRESHOLD = 0.55f
    const val MAX_CLICKABLE_ANCESTOR_AREA_RATIO = 0.60f
    const val MAX_SCAN_NODES = 600
    const val MAX_SNAPSHOT_ELEMENTS = 60

    // Verification hysteresis & recovery escalation
    const val WRONG_VERDICT_HYSTERESIS = 2
    const val SLOW_MODE_RECOVERY_THRESHOLD = 3
    const val RESTART_OFFER_RECOVERY_THRESHOLD = 5
    const val MAX_REPLAN_FAILURES = 2

    // Highlight precision
    const val MIN_RING_SIZE_DP = 48f
    @Volatile
    var reducedMotion: Boolean = false
}
