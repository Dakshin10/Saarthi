package ai.saarthi.session

import ai.saarthi.resolve.EscalationLadder
import ai.saarthi.resolve.PathVerifier.Verdict

/**
 * Privacy-safe session metrics (Guidance Engine v2, Phase 11).
 * Stores only counts, enum ordinals, and elapsed milliseconds — never screen text or PII.
 */
class GuidanceMetrics {
    var stepsAttempted: Int = 0
        private set
    var stepsSucceeded: Int = 0
        private set
    var wrongVerdictsEmitted: Int = 0
        private set
    /** Wrong-screen verdict followed immediately on the next settle by a MATCH without recovery action. */
    var falseAlarmProxyCount: Int = 0
        private set
    var recoveriesPerSession: Int = 0
        private set
    var maxLadderRung: EscalationLadder.Rung? = null
        private set
    private val recoveryDurationsMs = ArrayList<Long>()
    private var recoveryStartedAtMs: Long? = null
    private var pendingFalseAlarmCheck = false
    private var seenStepAttempt = false

    val stepSuccessRate: Float
        get() = if (stepsAttempted == 0) 0f else stepsSucceeded.toFloat() / stepsAttempted.toFloat()

    val maxLadderLevel: Int
        get() = maxLadderRung?.let { it.ordinal + 1 } ?: 0

    val avgRecoveryTimeMs: Long
        get() = if (recoveryDurationsMs.isEmpty()) 0L else recoveryDurationsMs.sum() / recoveryDurationsMs.size

    val lastRecoveryTimeMs: Long
        get() = recoveryDurationsMs.lastOrNull() ?: 0L

    fun onStepEntered() {
        stepsAttempted += 1
        seenStepAttempt = true
    }

    fun onVerdict(verdict: Verdict, nowMs: Long, hadRecoveryAction: Boolean = false) {
        if (!seenStepAttempt) {
            stepsAttempted = 1
            seenStepAttempt = true
        }
        when {
            verdict is Verdict.Advance || verdict is Verdict.SkipAhead -> {
                if (pendingFalseAlarmCheck && !hadRecoveryAction) {
                    falseAlarmProxyCount += 1
                }
                pendingFalseAlarmCheck = false
                closeRecovery(nowMs)
                stepsSucceeded += 1
                stepsAttempted += 1
            }
            verdict == Verdict.Completed -> {
                if (pendingFalseAlarmCheck && !hadRecoveryAction) {
                    falseAlarmProxyCount += 1
                }
                pendingFalseAlarmCheck = false
                closeRecovery(nowMs)
                stepsSucceeded += 1
            }
            verdict is Verdict.StillHere || verdict is Verdict.Reanchor -> {
                if (pendingFalseAlarmCheck && !hadRecoveryAction) {
                    falseAlarmProxyCount += 1
                }
                pendingFalseAlarmCheck = false
                closeRecovery(nowMs)
            }
            verdict.isWrong -> {
                wrongVerdictsEmitted += 1
                if (verdict is Verdict.RecoverBack ||
                    verdict is Verdict.Reroute ||
                    verdict == Verdict.UnknownScreen ||
                    verdict == Verdict.UnexpectedDialog
                ) {
                    pendingFalseAlarmCheck = true
                }
                if (recoveryStartedAtMs == null) {
                    recoveryStartedAtMs = nowMs
                }
            }
            else -> Unit
        }
    }

    fun onRecoveryCounted(nowMs: Long) {
        recoveriesPerSession += 1
        if (recoveryStartedAtMs == null) recoveryStartedAtMs = nowMs
    }

    fun onRecoveryClickDispatched() {
        // User actually followed a recovery highlight, so returning to MATCH on the next frame is genuine recovery.
        pendingFalseAlarmCheck = false
    }

    fun onLadderRung(rung: EscalationLadder.Rung) {
        val cur = maxLadderRung
        if (cur == null || rung.ordinal > cur.ordinal) {
            maxLadderRung = rung
        }
    }

    private fun closeRecovery(nowMs: Long) {
        val start = recoveryStartedAtMs ?: return
        recoveryDurationsMs.add((nowMs - start).coerceAtLeast(0L))
        recoveryStartedAtMs = null
    }

    fun toCounterMap(): Map<String, Int> = linkedMapOf(
        "steps_attempted" to stepsAttempted,
        "steps_succeeded" to stepsSucceeded,
        "success_rate_pct" to (stepSuccessRate * 100f).toInt(),
        "false_alarm_proxy" to falseAlarmProxyCount,
        "recoveries" to recoveriesPerSession,
        "avg_recover_ms" to avgRecoveryTimeMs.toInt(),
        "max_ladder_level" to maxLadderLevel,
    )

    fun formatSummary(): String =
        "succ=$stepsSucceeded/$stepsAttempted(${(stepSuccessRate * 100).toInt()}%) " +
            "fa=$falseAlarmProxyCount rec=$recoveriesPerSession " +
            "recMs=$avgRecoveryTimeMs ladder=$maxLadderLevel"
}
