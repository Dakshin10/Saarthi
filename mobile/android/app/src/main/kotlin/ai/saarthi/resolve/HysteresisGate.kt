package ai.saarthi.resolve

/**
 * Asymmetric hysteresis (Guidance Engine v2, Phase 5): "correct" verdicts apply immediately;
 * "wrong" verdicts need [required] consecutive settled evaluations of the same kind, or one
 * evaluation backed by a TAP_OTHER click. Anything else in between breaks the streak.
 */
class HysteresisGate(private val required: Int = GuidanceConfig.WRONG_VERDICT_HYSTERESIS) {

    private var pendingKind: String? = null
    private var streak = 0

    fun admit(verdict: PathVerifier.Verdict, backedByWrongTap: Boolean): Boolean {
        if (!verdict.isWrong) {
            reset()
            return true
        }
        val kind = verdict.kind
        streak = if (kind == pendingKind) streak + 1 else 1
        pendingKind = kind
        val admitted = streak >= required || backedByWrongTap
        if (admitted) reset()
        return admitted
    }

    fun reset() {
        pendingKind = null
        streak = 0
    }
}
