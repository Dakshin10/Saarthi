package ai.saarthi.accessibility

import ai.saarthi.accessibility.SettleDetector.Candidate
import ai.saarthi.accessibility.SettleDetector.EventKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettleDetectorTest {

    private val d = SettleDetector(quietMs = 350, capMs = 1500, slowMs = 3000)

    @Test
    fun `window change and scroll hide the highlight at once, content changes do not`() {
        assertTrue(d.onEvent(EventKind.WINDOW_STATE, 0).hideHighlight)
        assertTrue(d.onEvent(EventKind.SCROLL, 10).hideHighlight)
        assertFalse(d.onEvent(EventKind.CONTENT, 20).hideHighlight)
        assertFalse(d.onEvent(EventKind.CLICK, 30).hideHighlight)
    }

    @Test
    fun `a burst of content changes settles exactly once after the quiet period`() {
        d.onEvent(EventKind.WINDOW_STATE, 0)
        d.onEvent(EventKind.CONTENT, 100)
        d.onEvent(EventKind.CONTENT, 200)
        assertEquals(550L, d.nextDeadline())
        assertEquals(Candidate.NotDue, d.onDeadline(400, loading = false))
        assertEquals(Candidate.Settled(byCap = false), d.onDeadline(550, loading = false))
        assertNull("idle after settling", d.nextDeadline())
        assertEquals(Candidate.NotDue, d.onDeadline(900, loading = false))
    }

    @Test
    fun `continuous churn is cut off by the cap`() {
        var t = 0L
        d.onEvent(EventKind.WINDOW_STATE, t)
        while (t < 1500) {
            t += 100
            d.onEvent(EventKind.CONTENT, t)
        }
        assertEquals(1500L, d.nextDeadline())
        assertEquals(Candidate.Settled(byCap = true), d.onDeadline(1500, loading = false))
    }

    @Test
    fun `spinner means waiting, then one slow-loading prompt, then settles when it clears`() {
        d.onEvent(EventKind.CLICK, 0)
        assertEquals(Candidate.StillLoading, d.onDeadline(350, loading = true))
        var t = 350L
        var slow = 0
        while (t < 3600) {
            t = d.nextDeadline()!!
            if (d.onDeadline(t, loading = true) == Candidate.SlowLoading) slow++
        }
        assertEquals(1, slow)
        t = d.nextDeadline()!!
        assertEquals(Candidate.Settled(byCap = false), d.onDeadline(t, loading = false))
    }

    @Test
    fun `per-step slow override is honoured`() {
        d.setSlowOverride(500)
        d.onEvent(EventKind.CLICK, 0)
        d.onDeadline(350, loading = true)
        assertEquals(Candidate.SlowLoading, d.onDeadline(d.nextDeadline()!!, loading = true))
    }

    @Test
    fun `ignoreForSettle keeps settled screen IDLE across ambient content ticks`() {
        assertFalse(d.onEvent(EventKind.CONTENT, 100, ignoreForSettle = true).hideHighlight)
        assertNull(d.nextDeadline())
    }

    @Test
    fun `permanent loading indicator still settles past maxLoadingWaitMs cap`() {
        d.onEvent(EventKind.WINDOW_STATE, 0)
        var t = d.nextDeadline()!!
        var settled = false
        for (i in 1..25) {
            when (d.onDeadline(t, loading = true)) {
                is Candidate.Settled -> {
                    settled = true
                    break
                }
                else -> t = d.nextDeadline()!!
            }
        }
        assertTrue("SettleDetector must force Settled instead of hanging in WAITING_LOADING forever", settled)
    }
}
