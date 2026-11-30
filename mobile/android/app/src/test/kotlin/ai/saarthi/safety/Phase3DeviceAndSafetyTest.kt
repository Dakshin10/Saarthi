package ai.saarthi.safety

import ai.saarthi.device.Availability
import ai.saarthi.device.DeviceApp
import ai.saarthi.device.DeviceContext
import ai.saarthi.device.Evidence
import ai.saarthi.resolve.StepEngine
import ai.saarthi.session.SessionCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase3DeviceAndSafetyTest {

    @Test
    fun deviceContextDistinguishesPresentAbsentAndUnknownVisibility() {
        val ctx = DeviceContext(
            apps = listOf(DeviceApp("WhatsApp", "com.whatsapp", launchable = true)),
            visiblePackages = setOf("com.whatsapp", "com.android.settings"),
            evidenceSource = Evidence.PACKAGE_MANAGER,
            timestampMs = 100L,
            knownLabelToPackage = mapOf(
                "WhatsApp" to "com.whatsapp",
                "Settings" to "com.android.settings",
            ),
            inventoryIsComplete = false,
        )

        val wa = ctx.resolveApp("WhatsApp")
        assertEquals(Availability.KNOWN_PRESENT, wa.availability)
        assertEquals(SafetyGuard.Verdict.Allow, SafetyGuard.validateLaunchAuthorization("Open WhatsApp", wa))

        // Capability request without naming the app must be blocked
        assertTrue(SafetyGuard.validateLaunchAuthorization("Open a chat app", wa) is SafetyGuard.Verdict.Block)

        // Declared in visiblePackages but not installed -> authoritative ABSENT
        val settings = ctx.resolveApp("Settings")
        assertEquals(Availability.KNOWN_ABSENT_WITHIN_VISIBLE_SET, settings.availability)
        assertEquals("\"Settings\" is not installed", settings.humanStatus())

        // Undeclared outside <queries> -> UNKNOWN (never claims absent)
        val ig = ctx.resolveApp("Instagram")
        assertEquals(Availability.UNKNOWN_DUE_TO_PACKAGE_VISIBILITY, ig.availability)
        assertEquals("I couldn't verify whether \"Instagram\" is installed", ig.humanStatus())
    }

    @Test
    fun safetyGuardBlocksIrreversibleJumpUnrequestedWordsAndUnprovenancedText() {
        val steps = listOf(
            SafetyGuard.StepSummary("enter_amount", resourceId = "amount_input", irreversible = false),
            SafetyGuard.StepSummary("pay_now", resourceId = "pay_btn", irreversible = true),
        )
        assertTrue(SafetyGuard.blocksIrreversibleJump(steps, "pay_now") { "" })
        assertFalse(SafetyGuard.blocksIrreversibleJump(steps, "pay_now") { "500" })

        assertTrue(SafetyGuard.blocksUngroundedPlan(elementCount = 0, targetResolves = true))
        assertTrue(SafetyGuard.blocksUngroundedPlan(elementCount = 5, targetResolves = false))
        assertFalse(SafetyGuard.blocksUngroundedPlan(elementCount = 5, targetResolves = true))

        // Whole-word gate: "call" does not block "Recall Settings", but blocks "Pay Now" on "do usual thing"
        val recallAllow = SafetyGuard.validateOpenEndedAction(
            userRequest = "open settings",
            actionType = "click",
            targetResourceId = "recall_btn",
            targetText = "Recall Settings",
            actionPayload = "",
            elementCount = 10,
            settled = true,
            targetResolves = true,
        )
        assertEquals(SafetyGuard.Verdict.Allow, recallAllow)

        val payBlock = SafetyGuard.validateOpenEndedAction(
            userRequest = "do the usual thing",
            actionType = "click",
            targetResourceId = "pay_button",
            targetText = "Pay Now",
            actionPayload = "",
            elementCount = 10,
            settled = true,
            targetResolves = true,
        )
        assertTrue(payBlock is SafetyGuard.Verdict.Block)

        // type_text provenance guard rejects model-invented values
        val typeBlock = SafetyGuard.validateOpenEndedAction(
            userRequest = "search for groceries",
            actionType = "type_text",
            targetResourceId = "search_box",
            targetText = "Search",
            actionPayload = "9876500000",
            elementCount = 10,
            settled = true,
            targetResolves = true,
        )
        assertTrue(typeBlock is SafetyGuard.Verdict.Block)
    }

    @Test
    fun stepEngineAndTurnConcurrencyGuardWorkDeterministically() {
        val engine = StepEngine(listOf("s1", "s2", "s3"))
        assertEquals("s1", engine.currentStep)
        assertTrue(engine.advance())
        assertEquals("s2", engine.currentStep)
        assertTrue(engine.jumpToIndex(2))
        assertTrue(engine.isOnLastStep)
        assertFalse(engine.advance())
        engine.reset()
        assertEquals(0, engine.currentIndex)

        val coord = SessionCoordinator()
        val t1 = coord.nextTurn()
        assertTrue(coord.isCurrentTurn(t1))
        val t2 = coord.nextTurn()
        assertFalse(coord.isCurrentTurn(t1))
        assertTrue(coord.isCurrentTurn(t2))
    }
}
