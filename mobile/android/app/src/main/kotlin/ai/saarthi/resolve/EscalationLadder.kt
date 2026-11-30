package ai.saarthi.resolve

/**
 * Target-not-found escalation ladder (Guidance Engine v2, Phase 8). Each call to [next] climbs
 * one rung, skipping rungs that do not apply, and stops at the first that might work.
 * [reset] when the target is found or the step changes.
 */
class EscalationLadder {

    enum class Rung { RESETTLE, SCROLL_HINT, OVERFLOW_MENU, REPLAN, VISION, HONEST_FAILURE }

    data class Context(
        val hasScrollableContainer: Boolean,
        /** True once the container cannot scroll further in either direction. */
        val scrollExhausted: Boolean,
        val hasOverflowMenu: Boolean,
        val replanAvailable: Boolean,
        val visionEnabled: Boolean,
        val sensitiveScreen: Boolean,
    )

    var current: Rung? = null
        private set

    fun next(ctx: Context): Rung {
        val order = Rung.values()
        val startIdx = current?.let { order.indexOf(it) } ?: -1
        // Scroll hint stays active (re-resolved on each scroll) until the list is exhausted.
        if (current == Rung.SCROLL_HINT && ctx.hasScrollableContainer && !ctx.scrollExhausted) return Rung.SCROLL_HINT
        for (i in (startIdx + 1) until order.size) {
            val rung = order[i]
            if (applies(rung, ctx)) {
                current = rung
                return rung
            }
        }
        current = Rung.HONEST_FAILURE
        return Rung.HONEST_FAILURE
    }

    fun reset() {
        current = null
    }

    private fun applies(rung: Rung, ctx: Context): Boolean = when (rung) {
        Rung.RESETTLE -> true
        Rung.SCROLL_HINT -> ctx.hasScrollableContainer && !ctx.scrollExhausted
        Rung.OVERFLOW_MENU -> ctx.hasOverflowMenu
        Rung.REPLAN -> ctx.replanAvailable
        Rung.VISION -> ctx.visionEnabled && !ctx.sensitiveScreen
        Rung.HONEST_FAILURE -> true
    }
}

/**
 * Scroll-hint direction for "target below the fold" (rows 15/16): follows the recipe's
 * `scroll_hint`, reverses when the container reports it cannot scroll further that way, and
 * flags overshoot when the target was visible and then left the viewport in the hint direction.
 */
class ScrollHintState {
    enum class Dir { UP, DOWN }

    var direction: Dir = Dir.DOWN
        private set
    var reversed: Boolean = false
        private set
    private var targetSeenWhileScrolling = false

    fun start(hint: ai.saarthi.net.model.ScrollHint) {
        direction = if (hint == ai.saarthi.net.model.ScrollHint.UP) Dir.UP else Dir.DOWN
        reversed = false
        targetSeenWhileScrolling = false
    }

    /** Returns true when the direction flipped (end of list reached). */
    fun onContainer(canScrollForward: Boolean, canScrollBackward: Boolean): Boolean {
        val blocked = (direction == Dir.DOWN && !canScrollForward) || (direction == Dir.UP && !canScrollBackward)
        if (blocked && !reversed) {
            direction = if (direction == Dir.DOWN) Dir.UP else Dir.DOWN
            reversed = true
            return true
        }
        return false
    }

    fun onTargetVisible() {
        targetSeenWhileScrolling = true
    }

    /** Target had been visible and is now gone: the user overshot. Reverse and say "back a little". */
    fun onTargetLost(): Boolean {
        if (!targetSeenWhileScrolling) return false
        targetSeenWhileScrolling = false
        direction = if (direction == Dir.DOWN) Dir.UP else Dir.DOWN
        return true
    }

    val exhausted: Boolean get() = reversed
}
