package ai.saarthi.session

import ai.saarthi.net.model.DirectiveDto
import java.util.concurrent.atomic.AtomicInteger

/**
 * SessionCoordinator — owns the device-side session state machine (01 §7),
 * monotonic turn ids so stale in-flight work never repaints, and enforces
 * directive rules (06 §2.5, G5, G6).
 */
class SessionCoordinator {

    enum class State {
        IDLE, LISTENING, TRANSCRIBING, UNDERSTANDING,
        CONFIRMING_INTENT, ANSWERING, GUIDING, WAITING_FOR_USER,
        VERIFYING, RECOVERING, SENSITIVE_HOLD, PAUSED, DONE
    }

    var currentState: State = State.IDLE
        private set

    var currentSessionId: String? = null
        private set

    var latestSentEventSeq: Int = 0
        private set

    var currentSnapshotId: String? = null
        private set

    var localYesConfirmed: Boolean = false
        private set

    private val turnCounter = AtomicInteger(0)
    private var authorizedPackages: Set<String> = emptySet()

    var guidedStepIndex: Int = 0
        private set

    var guidedStepTotal: Int = 0
        private set

    var strongPulseActive: Boolean = false
        private set

    var targetMissingActive: Boolean = false
        private set

    var wrongTapCount: Int = 0
        private set

    private var idlePromptedForStep: Int = -1

    companion object {
        private val ALLOWED_ASSIST_ACTIONS = setOf("OPEN_APP")

        private val VALID_TRANSITIONS: Map<State, Set<State>> = mapOf(
            State.IDLE to setOf(State.IDLE, State.LISTENING, State.GUIDING),
            State.LISTENING to setOf(State.TRANSCRIBING, State.IDLE),
            State.TRANSCRIBING to setOf(State.UNDERSTANDING, State.LISTENING),
            State.UNDERSTANDING to setOf(State.CONFIRMING_INTENT, State.ANSWERING, State.SENSITIVE_HOLD),
            State.CONFIRMING_INTENT to setOf(State.GUIDING, State.LISTENING),
            State.ANSWERING to setOf(State.IDLE),
            State.GUIDING to setOf(State.WAITING_FOR_USER, State.RECOVERING, State.SENSITIVE_HOLD, State.PAUSED, State.DONE, State.IDLE),
            State.WAITING_FOR_USER to setOf(State.VERIFYING, State.GUIDING, State.RECOVERING, State.SENSITIVE_HOLD, State.PAUSED, State.DONE, State.IDLE),
            State.VERIFYING to setOf(State.GUIDING, State.RECOVERING, State.DONE, State.IDLE),
            State.RECOVERING to setOf(State.GUIDING, State.WAITING_FOR_USER, State.SENSITIVE_HOLD, State.DONE, State.IDLE),
            State.SENSITIVE_HOLD to setOf(State.GUIDING, State.WAITING_FOR_USER, State.PAUSED, State.IDLE),
            State.PAUSED to setOf(State.GUIDING, State.IDLE),
            State.DONE to setOf(State.IDLE),
        )
    }

    fun startSession(sessionId: String) {
        turnCounter.incrementAndGet()
        currentSessionId = sessionId
        latestSentEventSeq = 0
        localYesConfirmed = false
        authorizedPackages = emptySet()
        guidedStepIndex = 0
        guidedStepTotal = 0
        strongPulseActive = false
        targetMissingActive = false
        wrongTapCount = 0
        idlePromptedForStep = -1
        currentState = State.IDLE
    }

    fun endSession() {
        turnCounter.incrementAndGet()
        currentSessionId = null
        localYesConfirmed = false
        authorizedPackages = emptySet()
        guidedStepIndex = 0
        guidedStepTotal = 0
        strongPulseActive = false
        targetMissingActive = false
        wrongTapCount = 0
        idlePromptedForStep = -1
        currentState = State.IDLE
    }

    /** Opens a new monotonic turn; any older in-flight work will fail [isCurrentTurn]. */
    fun newTurn(): Int = turnCounter.incrementAndGet()

    fun currentTurn(): Int = turnCounter.get()

    fun isCurrentTurn(turn: Int): Boolean = turnCounter.get() == turn

    /** Authorizes a specific package that the user explicitly named or selected. */
    fun authorizePackage(packageName: String) {
        if (packageName.isNotBlank()) {
            authorizedPackages = authorizedPackages + packageName
        }
    }

    /**
     * Authorizes only packages whose user-facing alias appears as a whole word/phrase
     * in [userRequest]. Prevents OPEN_APP from launching an app the user never named.
     */
    fun authorizePackagesForRequest(userRequest: String, aliasToPackage: Map<String, String>) {
        val norm = userRequest.trim().lowercase()
        if (norm.isEmpty()) {
            authorizedPackages = emptySet()
            return
        }
        val matched = aliasToPackage.entries
            .filter { (alias, _) ->
                val a = alias.trim().lowercase()
                a.isNotEmpty() && Regex("(?<![\\p{L}\\p{N}])${Regex.escape(a)}(?![\\p{L}\\p{N}])").containsMatchIn(norm)
            }
            .map { it.value }
            .toSet()
        authorizedPackages = matched
    }

    fun isPackageAuthorized(packageName: String): Boolean = packageName in authorizedPackages

    fun startGuidedFlow(stepTotal: Int) {
        guidedStepTotal = stepTotal.coerceAtLeast(1)
        guidedStepIndex = 0
        strongPulseActive = false
        targetMissingActive = false
        wrongTapCount = 0
        idlePromptedForStep = -1
        currentState = State.WAITING_FOR_USER
    }

    fun advanceGuidedStep(): Boolean {
        strongPulseActive = false
        targetMissingActive = false
        wrongTapCount = 0
        idlePromptedForStep = -1
        transition(State.VERIFYING)
        return if (guidedStepIndex < guidedStepTotal - 1) {
            guidedStepIndex++
            transition(State.GUIDING)
            transition(State.WAITING_FOR_USER)
            true
        } else {
            transition(State.DONE)
            false
        }
    }

    fun jumpToGuidedStep(index: Int) {
        if (guidedStepTotal <= 0) return
        guidedStepIndex = index.coerceIn(0, guidedStepTotal - 1)
        strongPulseActive = false
        targetMissingActive = false
        wrongTapCount = 0
        idlePromptedForStep = -1
        currentState = State.WAITING_FOR_USER
    }

    fun goBackGuidedStep(): Boolean {
        if (guidedStepIndex <= 0) return false
        guidedStepIndex--
        strongPulseActive = false
        targetMissingActive = false
        wrongTapCount = 0
        idlePromptedForStep = -1
        currentState = State.WAITING_FOR_USER
        return true
    }

    fun onWrongTap(): State {
        wrongTapCount++
        strongPulseActive = false
        if (currentState == State.WAITING_FOR_USER) transition(State.VERIFYING)
        transition(State.RECOVERING)
        transition(State.WAITING_FOR_USER)
        return currentState
    }

    fun onTargetMissing(): State {
        targetMissingActive = true
        transition(State.RECOVERING)
        return currentState
    }

    fun onTargetFound() {
        targetMissingActive = false
        if (currentState == State.RECOVERING || currentState == State.GUIDING) {
            transition(State.WAITING_FOR_USER)
        }
    }

    fun onIdle15s(): Boolean {
        if (idlePromptedForStep == guidedStepIndex) return false
        idlePromptedForStep = guidedStepIndex
        strongPulseActive = true
        return true
    }

    fun onSensitiveHold(held: Boolean): State {
        if (held) {
            transition(State.SENSITIVE_HOLD)
        } else if (currentState == State.SENSITIVE_HOLD) {
            transition(State.WAITING_FOR_USER)
        }
        return currentState
    }

    fun stopGuidedFlow() {
        turnCounter.incrementAndGet()
        guidedStepIndex = 0
        guidedStepTotal = 0
        strongPulseActive = false
        targetMissingActive = false
        wrongTapCount = 0
        idlePromptedForStep = -1
        authorizedPackages = emptySet()
        currentState = State.IDLE
    }

    fun transition(next: State): Boolean {
        val allowed = VALID_TRANSITIONS[currentState] ?: emptySet()
        if (next !in allowed) return false
        currentState = next
        return true
    }

    fun onSnapshotUpdated(snapshotId: String) {
        currentSnapshotId = snapshotId
    }

    fun onLocalYes() {
        localYesConfirmed = true
    }

    /**
     * Validate an incoming directive against 06 §2.5 & G5/G6:
     * - Drop if eventSeq < latestSentEventSeq
     * - Drop GUIDE_STEP if snapshotId != currentSnapshotId
     * - Reject PROPOSE_ACTION unless actionType == OPEN_APP and localYesConfirmed
     */
    fun acceptDirective(eventSeq: Int, directive: DirectiveDto): Boolean {
        if (eventSeq < latestSentEventSeq) return false
        return when (directive) {
            is DirectiveDto.GuideStep -> directive.snapshotId == currentSnapshotId
            is DirectiveDto.ProposeAction -> {
                val ok = directive.actionType in ALLOWED_ASSIST_ACTIONS &&
                    localYesConfirmed &&
                    directive.packageName in authorizedPackages
                if (ok) localYesConfirmed = false
                ok
            }
            else -> true
        }
    }
}
