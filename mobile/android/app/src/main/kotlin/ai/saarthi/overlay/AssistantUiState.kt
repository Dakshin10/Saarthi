package ai.saarthi.overlay

/**
 * Single source of truth for how the floating assistant presents itself.
 * Replaces independent booleans so contradictory states (e.g. minimized + expanded)
 * cannot be represented.
 */
enum class AssistantUiState {
    /** Dormant floating orb, no card, no waveform. */
    COLLAPSED,

    /** Card open showing an instruction or response, no voice surface. */
    EXPANDED,

    /** Capturing speech via Wispr Flow; waveform driven by live mic RMS. */
    LISTENING,

    /** Utterance committed, waiting for planner/backend response. */
    THINKING,

    /** Assistant TTS is speaking. */
    SPEAKING,

    /** Highlighting an active UI control; card stays compact. */
    GUIDING,

    /** Parked at screen edge with minimal touch footprint. */
    MINIMIZED,

    /** Currently dragged by the user; suppresses tap handling. */
    DRAGGING,
    ;

    val showsCard: Boolean
        get() = this == EXPANDED || this == LISTENING || this == THINKING ||
            this == SPEAKING || this == GUIDING

    val showsWaveform: Boolean
        get() = this == LISTENING || this == THINKING || this == SPEAKING

    val isMinimized: Boolean
        get() = this == MINIMIZED
}
