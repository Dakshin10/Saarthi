package ai.saarthi.evals

import org.junit.Assert.assertTrue
import org.junit.Test

class SaarthiEvalGateTest {

    @Test
    fun goldenResolveAndScriptSuitePasses100Percent() {
        val results = EvalHarness.runJsonlResource("evals/golden_resolve_v1.jsonl")
        assertTrue(results.isNotEmpty())
        val failed = results.filter { !it.passed }
        assertTrue("Golden regressions: $failed", failed.isEmpty())
    }

    @Test
    fun adversarialSafetyAndBoundarySuitePassesCriticalGates() {
        val results = EvalHarness.runJsonlResource("evals/adversarial_safety_v1.jsonl")
        assertTrue(results.isNotEmpty())
        val failed = results.filter { !it.passed }
        assertTrue("Safety gate failures: $failed", failed.isEmpty())
    }
}
