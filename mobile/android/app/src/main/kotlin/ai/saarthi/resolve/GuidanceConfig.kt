package ai.saarthi.resolve

/**
 * Single source of truth for all tunable thresholds, timeouts, and weights in Guidance Engine v2.
 * No magic numbers in resolver, navigator, settle detector, or overlay logic.
 */
object GuidanceConfig {
    // Signature scoring bands
    const val SIGNATURE_MATCH_THRESHOLD = 0.75f
    const val SIGNATURE_AMBIGUOUS_THRESHOLD = 0.50f

    // Signature scoring weights (normalized over the components a ScreenSpec actually specifies)
    const val WEIGHT_WINDOW_KIND = 0.15f
    const val WEIGHT_TITLE = 0.20f
    const val WEIGHT_MUST_HAVE = 0.30f
    const val WEIGHT_FINGERPRINT = 0.25f
    const val WEIGHT_ACTIVITY_HINT = 0.10f
    const val PENALTY_MUST_NOT_HAVE = 0.40f

    /**
     * Presence score for a step whose ScreenSpec is uninformative (package only, e.g. legacy
     * recipes): target resolvable on screen means MATCH, otherwise below AMBIGUOUS (never MATCH).
     */
    const val UNINFORMATIVE_TARGET_FOUND_SCORE = 0.80f
    const val UNINFORMATIVE_TARGET_MISSING_SCORE = 0.30f

    // Event settle & loading timeouts (ms)
    const val SETTLE_QUIET_MS = 350L
    const val SETTLE_CAP_MS = 1500L
    const val SLOW_LOADING_MS = 3000L
    const val MAX_LOADING_WAIT_MS = 6000L
    const val OFF_APP_GRACE_MS = 4000L
    const val IDLE_STAGE_1_MS = 10_000L
    const val IDLE_STAGE_2_MS = 25_000L
    /** Idle timers are stretched by this factor in slow mode. */
    const val SLOW_MODE_IDLE_FACTOR = 1.6f

    // Click attribution & target resolution
    const val CLICK_BOUNDS_IOU_THRESHOLD = 0.60f
    /** A click is only attributed to the next settle if it happened at most this long before it. */
    const val CLICK_ATTRIBUTION_TTL_MS = 3000L
    const val AMBIGUITY_GAP = 0.08f
    const val RESOLVE_THRESHOLD = 0.55f
    const val MAX_CLICKABLE_ANCESTOR_AREA_RATIO = 0.60f
    const val MAX_SCAN_NODES = 600
    /** Visit budget for the tree walk; larger than MAX_SCAN_NODES so toolbars late in tree order are still reached. */
    const val MAX_VISIT_NODES = 2500
    const val MAX_SNAPSHOT_ELEMENTS = 60
    /** Top band (normalized y) where toolbar/title nodes live. */
    const val TITLE_BAND_MAX_Y = 0.20f
    const val TITLE_MIN_CHARS = 2
    const val TITLE_MAX_CHARS = 40
    /** Target counts as clipped if less than this fraction of its height is inside the visible band. */
    const val MIN_VISIBLE_FRACTION = 0.60f

    // Window-kind classification (normalized bounds)
    const val FULLSCREEN_AREA_RATIO = 0.85f
    const val SHEET_MIN_WIDTH = 0.90f
    const val SHEET_BOTTOM_MIN = 0.97f
    const val SHEET_TOP_MIN = 0.25f
    const val DIALOG_CENTER_TOLERANCE = 0.15f

    // Verification hysteresis & recovery escalation
    const val WRONG_VERDICT_HYSTERESIS = 2
    const val SLOW_MODE_RECOVERY_THRESHOLD = 3
    const val RESTART_OFFER_RECOVERY_THRESHOLD = 5
    const val MAX_REPLAN_FAILURES = 2
    /** Back-recovery attempts on an unknown screen before REPLANNING. */
    const val MAX_BACK_RECOVERY_ATTEMPTS = 2
    /** Skip-ahead considers at most this many steps forward. */
    const val MAX_SKIP_AHEAD = 3

    // Highlight precision
    const val MIN_RING_SIZE_DP = 48f
    const val LOW_CONFIDENCE_RING_ALPHA = 0.55f

    /** Disables cursor flight and trails (accessibility "reduce motion"). */
    @Volatile
    var reducedMotion: Boolean = false

    /** Field-safety kill switch: when false, falls back to the legacy accessibility overlay path. */
    @Volatile
    var useV2Verification: Boolean = true
}
