package ai.saarthi.resolve

/**
 * Deterministic local step driver for offline/timeout resilience.
 * Guarantees scripted guided tasks can advance, jump, or reset without network calls.
 */
class StepEngine<T>(val steps: List<T>) {

    var currentIndex: Int = 0
        private set

    val isEmpty: Boolean
        get() = steps.isEmpty()

    val currentStep: T?
        get() = steps.getOrNull(currentIndex)

    val isOnLastStep: Boolean
        get() = steps.isEmpty() || currentIndex >= steps.lastIndex

    fun advance(): Boolean {
        if (isOnLastStep) return false
        currentIndex++
        return true
    }

    fun goBack(): Boolean {
        if (currentIndex <= 0) return false
        currentIndex--
        return true
    }

    fun jumpToIndex(index: Int): Boolean {
        if (index !in steps.indices) return false
        currentIndex = index
        return true
    }

    fun reset() {
        currentIndex = 0
    }
}
