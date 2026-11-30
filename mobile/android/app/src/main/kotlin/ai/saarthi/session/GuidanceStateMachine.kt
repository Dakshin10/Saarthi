package ai.saarthi.session

/**
 * Guidance session state machine (Guidance Engine v2, Phase 10): the single source of truth for
 * where a guided session is. Every transition is logged with redacted, numbers-only context.
 *
 * ```
 * IDLE → LAUNCHING → LOCATING ─┬→ GUIDING ─(event)→ SETTLING → VERIFYING
 *                              ├→ SCROLL_HINT ─────────────────────┘
 *                              └→ NOT_FOUND → ESCALATING
 * VERIFYING → GUIDING (advance / skip / re-anchor / still here) | REROUTE | RECOVER_BACK | HOLD
 *           | DIALOG_HANDLING | WAITING_LOADING | PAUSED_OFF_APP | REPLANNING | COMPLETED | ABORTED
 * ```
 */
sealed class GuidanceState(val id: String) {
    data object Idle : GuidanceState("IDLE")
    data object Launching : GuidanceState("LAUNCHING")
    data object Locating : GuidanceState("LOCATING")
    data object Guiding : GuidanceState("GUIDING")
    data object ScrollHint : GuidanceState("SCROLL_HINT")
    data object NotFound : GuidanceState("NOT_FOUND")
    data object Escalating : GuidanceState("ESCALATING")
    data object Settling : GuidanceState("SETTLING")
    data object Verifying : GuidanceState("VERIFYING")
    data object WaitingLoading : GuidanceState("WAITING_LOADING")
    data object DialogHandling : GuidanceState("DIALOG_HANDLING")
    data object PausedOffApp : GuidanceState("PAUSED_OFF_APP")
    data object RecoverBack : GuidanceState("RECOVER_BACK")
    data object Reroute : GuidanceState("REROUTE")
    data object Replanning : GuidanceState("REPLANNING")
    data object Hold : GuidanceState("HOLD")
    data object Completed : GuidanceState("COMPLETED")
    data object Aborted : GuidanceState("ABORTED")

    val isTerminal: Boolean get() = this == Completed || this == Aborted

    /** Coarse status for Flutter via the existing Pigeon SessionStateEnum (decision D1: no contract change). */
    fun toCoordinatorState(): SessionCoordinator.State = when (this) {
        Idle, Aborted -> SessionCoordinator.State.IDLE
        Launching, Locating, Guiding, ScrollHint -> SessionCoordinator.State.GUIDING
        Settling, Verifying, WaitingLoading -> SessionCoordinator.State.VERIFYING
        NotFound, Escalating, DialogHandling, RecoverBack, Reroute, Replanning, Hold -> SessionCoordinator.State.RECOVERING
        PausedOffApp -> SessionCoordinator.State.PAUSED
        Completed -> SessionCoordinator.State.DONE
    }
}

class GuidanceStateMachine(
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxLog: Int = DEFAULT_MAX_LOG,
) {
    /** Redacted transition record: ids, indexes and scores only, never screen text. */
    data class Transition(
        val atMs: Long,
        val from: String,
        val to: String,
        val reason: String,
        val stepIndex: Int,
        val topScores: List<Pair<Int, Float>> = emptyList(),
        val click: String = "NONE",
    )

    var state: GuidanceState = GuidanceState.Idle
        private set

    private val log = ArrayDeque<Transition>()
    val transitions: List<Transition> get() = log.toList()

    var onTransition: ((Transition) -> Unit)? = null

    fun canTransition(to: GuidanceState): Boolean {
        val from = state
        if (to == from) return false
        if (from.isTerminal) return to == GuidanceState.Idle || to == GuidanceState.Launching
        if (to == GuidanceState.Aborted || to == GuidanceState.Idle) return true
        if (from == GuidanceState.Idle) return to == GuidanceState.Launching || to == GuidanceState.Locating
        return true
    }

    /** Returns false (and logs nothing) for an illegal or no-op transition. */
    fun transition(
        to: GuidanceState,
        reason: String,
        stepIndex: Int,
        topScores: List<Pair<Int, Float>> = emptyList(),
        click: String = "NONE",
    ): Boolean {
        if (!canTransition(to)) return false
        val t = Transition(clock(), state.id, to.id, sanitize(reason), stepIndex, topScores.take(TOP_SCORES), click)
        state = to
        log.addLast(t)
        while (log.size > maxLog) log.removeFirst()
        onTransition?.invoke(t)
        return true
    }

    fun reset() {
        state = GuidanceState.Idle
        log.clear()
    }

    /** Reasons are code-like tokens; anything else is cut so screen text can never reach the log. */
    private fun sanitize(reason: String): String =
        reason.filter { it.isLetterOrDigit() || it == '_' || it == ':' || it == '-' }.take(MAX_REASON)

    private companion object {
        const val DEFAULT_MAX_LOG = 200
        const val TOP_SCORES = 3
        const val MAX_REASON = 48
    }
}
