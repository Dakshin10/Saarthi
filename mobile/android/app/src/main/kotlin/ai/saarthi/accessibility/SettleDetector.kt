package ai.saarthi.accessibility

import ai.saarthi.resolve.GuidanceConfig

/**
 * Decides when the screen has settled after a burst of accessibility events
 * (Guidance Engine v2, Phase 3). Pure: time is passed in, so tests use a fake clock.
 *
 * Contract with the caller (the service, on the main thread, so events are serialized):
 * 1. Call [onEvent] for every relevant event. If it returns `hideHighlight = true`, hide the
 *    highlight in the same frame (window change or scroll).
 * 2. Schedule a callback at [nextDeadline]; when it fires, capture a snapshot and call
 *    [onDeadline] with whether that snapshot is loading.
 * 3. [Candidate.Settled] is returned exactly once per settled screen; only then may a verdict
 *    be issued or a highlight drawn.
 */
class SettleDetector(
    private val quietMs: Long = GuidanceConfig.SETTLE_QUIET_MS,
    private val capMs: Long = GuidanceConfig.SETTLE_CAP_MS,
    private val slowMs: Long = GuidanceConfig.SLOW_LOADING_MS,
    private val maxLoadingMs: Long = GuidanceConfig.MAX_LOADING_WAIT_MS,
) {
    enum class EventKind { WINDOW_STATE, WINDOWS, CONTENT, SCROLL, CLICK, TEXT, REQUEST }

    enum class Phase { IDLE, SETTLING, WAITING_LOADING }

    data class EventResult(val hideHighlight: Boolean)

    sealed class Candidate {
        /** Not due yet (spurious or early callback); reschedule at [nextDeadline]. */
        data object NotDue : Candidate()
        /** Screen settled: evaluate exactly once. */
        data class Settled(val byCap: Boolean) : Candidate()
        /** A loading indicator is visible; no verdict. Poll again at [nextDeadline]. */
        data object StillLoading : Candidate()
        /** Loading has lasted past slow_ms: say "please wait" once, keep waiting. */
        data object SlowLoading : Candidate()
    }

    var phase: Phase = Phase.IDLE
        private set

    private var burstStartMs = 0L
    private var lastEventMs = 0L
    private var lastPollMs = 0L
    private var slowAnnounced = false
    private var slowMsOverride: Long? = null
    private var uiTimeoutFactor: Float = 1.0f

    /** Per-step `timeouts.slow_ms` override; null restores the default. */
    fun setSlowOverride(ms: Long?) {
        slowMsOverride = ms
    }

    /** Scales settle cap for users who configured Android `accessibility_interactive_ui_timeout_ms`. */
    fun setUiTimeoutFactor(factor: Float) {
        uiTimeoutFactor = factor.coerceIn(1.0f, 2.5f)
    }

    private fun effectiveCapMs(): Long = (capMs * uiTimeoutFactor).toLong()
    private fun effectiveMaxLoadingMs(): Long = (maxLoadingMs * uiTimeoutFactor).toLong()

    fun onEvent(kind: EventKind, nowMs: Long, ignoreForSettle: Boolean = false): EventResult {
        if (ignoreForSettle && phase == Phase.IDLE) {
            return EventResult(hideHighlight = false)
        }
        if (phase == Phase.IDLE) {
            burstStartMs = nowMs
            slowAnnounced = false
            phase = Phase.SETTLING
        }
        lastEventMs = nowMs
        return EventResult(hideHighlight = kind == EventKind.WINDOW_STATE || kind == EventKind.SCROLL)
    }

    /** Start an evaluation without an event (session start, after a verdict that changed the step). */
    fun requestEvaluation(nowMs: Long) {
        onEvent(EventKind.REQUEST, nowMs)
    }

    fun nextDeadline(): Long? = when (phase) {
        Phase.IDLE -> null
        Phase.SETTLING -> minOf(lastEventMs + quietMs, burstStartMs + effectiveCapMs())
        Phase.WAITING_LOADING -> maxOf(lastPollMs, lastEventMs) + quietMs
    }

    fun onDeadline(nowMs: Long, loading: Boolean): Candidate {
        val due = nextDeadline() ?: return Candidate.NotDue
        if (nowMs < due) return Candidate.NotDue
        val byCap = phase == Phase.SETTLING && nowMs >= burstStartMs + effectiveCapMs() && nowMs < lastEventMs + quietMs
        if (loading && (nowMs - burstStartMs) < effectiveMaxLoadingMs()) {
            phase = Phase.WAITING_LOADING
            lastPollMs = nowMs
            val slow = slowMsOverride ?: slowMs
            if (!slowAnnounced && nowMs - burstStartMs >= slow) {
                slowAnnounced = true
                return Candidate.SlowLoading
            }
            return Candidate.StillLoading
        }
        phase = Phase.IDLE
        return Candidate.Settled(byCap || loading)
    }

    fun reset() {
        phase = Phase.IDLE
        slowAnnounced = false
    }
}
