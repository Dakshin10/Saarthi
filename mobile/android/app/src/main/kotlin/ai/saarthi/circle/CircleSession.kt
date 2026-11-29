/*
 * Portions adapted from ScreenSaathi (ScreenSelection.kt).
 *
 * MIT License
 *
 * Copyright (c) 2026 Nitish R.G.
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package ai.saarthi.circle

import ai.saarthi.overlay.GuidedStrings
import ai.saarthi.screen.PerceptionStrategy
import ai.saarthi.screen.RedactedElement
import ai.saarthi.screen.RedactedSnapshot

/**
 * Android-free geometry & accessibility-text-only Circle-to-Understand session (S7).
 * Zero screenshots are captured; resolution operates on live accessibility bounds
 * and RedactedSnapshot + PerceptionStrategy.
 */
data class SelectionPoint(val x: Int, val y: Int)

data class SelectionBox(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val area: Long get() = width.toLong() * height.toLong()
    val centerX: Int get() = left + width / 2
    val centerY: Int get() = top + height / 2
    val isEmpty: Boolean get() = width <= 0 || height <= 0

    fun contains(x: Int, y: Int): Boolean = x in left..right && y in top..bottom

    fun intersectionArea(other: SelectionBox): Long {
        val l = maxOf(left, other.left)
        val t = maxOf(top, other.top)
        val r = minOf(right, other.right)
        val b = minOf(bottom, other.bottom)
        if (r <= l || b <= t) return 0L
        return (r - l).toLong() * (b - t).toLong()
    }

    companion object {
        val EMPTY = SelectionBox(0, 0, 0, 0)

        fun around(points: List<SelectionPoint>): SelectionBox {
            if (points.isEmpty()) return EMPTY
            var l = points[0].x
            var t = points[0].y
            var r = points[0].x
            var b = points[0].y
            for (p in points) {
                if (p.x < l) l = p.x
                if (p.x > r) r = p.x
                if (p.y < t) t = p.y
                if (p.y > b) b = p.y
            }
            return SelectionBox(l, t, r, b)
        }
    }
}

enum class SelectionShape { RECTANGLE, CIRCLE, FREEFORM, POINT }

class CircleSession {

    data class PlacedNode(
        val element: RedactedElement,
        val box: SelectionBox,
        val rawTextForScamSignalsOnly: String?,
        val isPassword: Boolean = false,
    )

    data class CircleResult(
        val decision: PerceptionStrategy.Decision,
        val matchedElement: RedactedElement?,
        val assessment: ScamFeatureExtractor.ScamAssessment?,
        val blockedMessage: String?,
    )

    private val messagingPackages = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b",
        "com.google.android.apps.messaging",
        "org.telegram.messenger",
        "com.samsung.android.messaging",
    )

    @Volatile
    var lastResult: CircleResult? = null
        private set

    fun analyzeSelection(
        points: List<SelectionPoint>,
        shape: SelectionShape,
        snapshot: RedactedSnapshot,
        placedNodes: List<PlacedNode>,
        language: String = "en",
    ): CircleResult {
        val selectionBox = SelectionBox.around(points)
        val isTap = shape == SelectionShape.POINT || selectionBox.width < 12 && selectionBox.height < 12

        val insideNodes = placedNodes.filter { placed ->
            if (placed.box.isEmpty) return@filter false
            if (isTap) {
                placed.box.contains(selectionBox.centerX, selectionBox.centerY)
            } else {
                val overlap = selectionBox.intersectionArea(placed.box)
                overlap.toDouble() / placed.box.area.toDouble() >= 0.30
            }
        }

        val hasPassword = insideNodes.any { it.isPassword }
        val allowMessagingOtp = snapshot.packageName in messagingPackages
        val primary = insideNodes.minByOrNull { it.box.area }?.element
        val rawCircledTexts = insideNodes.mapNotNull { it.rawTextForScamSignalsOnly?.takeIf { t -> t.isNotBlank() } }

        val decision = PerceptionStrategy.decide(
            snapshot = snapshot,
            element = primary,
            confidence = if (primary != null) 80 else 0,
            ambiguous = insideNodes.size > 1,
            selectedText = rawCircledTexts.joinToString(" "),
            allowMessagingOtpContext = allowMessagingOtp,
            hasPasswordField = hasPassword,
        )

        if (decision.mode == PerceptionStrategy.Mode.SENSITIVE_BLOCKED) {
            return CircleResult(
                decision = decision,
                matchedElement = null,
                assessment = null,
                blockedMessage = GuidedStrings.circleBlocked(language),
            ).also { lastResult = it }
        }

        val assessment = if (rawCircledTexts.isNotEmpty()) {
            ScamFeatureExtractor.assessCircledNodes(rawCircledTexts, language)
        } else {
            null
        }

        return CircleResult(
            decision = decision,
            matchedElement = primary,
            assessment = assessment,
            blockedMessage = null,
        ).also { lastResult = it }
    }

    fun clear() {
        lastResult = null
    }
}
