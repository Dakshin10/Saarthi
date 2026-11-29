package ai.saarthi.circle

import ai.saarthi.ai.PerceptionStrategy
import ai.saarthi.screen.RedactedSnapshot
import android.graphics.Bitmap
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages one Circle-to-Ask selection lifecycle:
 * - Resolves against RedactedSnapshot first (accessibility-only when confident).
 * - Decides escalation tier via [PerceptionStrategy].
 * - Guards async screen captures with a monotonic generation counter and recycles bitmaps.
 */
class CircleSession(
    private val cacheDirProvider: () -> File?,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    data class CircleContext(
        val selection: ScreenSelection,
        val target: SelectionResolver.SelectedTarget,
        val strategy: PerceptionStrategy.Decision,
        val languageCode: String,
        val bitmap: Bitmap? = null,
        val turns: List<CircleTurn> = emptyList(),
    )

    @Volatile
    var context: CircleContext? = null
        private set

    @Volatile
    var generation: Long = 0L
        private set

    private val prunedOrphans = AtomicBoolean(false)

    fun onSelectionDrawn(
        path: List<SelectionPoint>,
        shape: SelectionShape,
        snapshot: RedactedSnapshot?,
        screenWidthPx: Int,
        screenHeightPx: Int,
        languageCode: String,
        capturePixels: (((Result<Bitmap>) -> Unit) -> Unit)? = null,
        onResolved: (CircleContext) -> Unit,
    ): Long {
        val myGen = ++generation
        releaseContext(context)
        pruneOrphanedCropsOnce()

        val selection = ScreenSelection.fromPath(
            shape = shape,
            path = path,
            packageName = snapshot?.packageName.orEmpty(),
            screenSignature = snapshot?.signature.orEmpty(),
            capturedAtMs = clock(),
        )

        val target = if (snapshot != null) {
            SelectionResolver.resolve(selection, snapshot, screenWidthPx, screenHeightPx)
        } else {
            SelectionResolver.SelectedTarget(
                element = null,
                confidence = 0,
                alternatives = emptyList(),
                selectedText = "",
                possibleActions = emptySet(),
                surroundingContext = "",
                ambiguous = false,
                reason = "no accessibility snapshot available",
            )
        }

        val strategy = PerceptionStrategy.decide(target)
        val initial = CircleContext(
            selection = selection,
            target = target,
            strategy = strategy,
            languageCode = languageCode,
        )
        context = initial
        onResolved(initial)

        if (strategy.needsPixels && capturePixels != null) {
            capturePixels { res ->
                val bmp = res.getOrNull()
                if (myGen != generation) {
                    bmp?.let { if (!it.isRecycled) it.recycle() }
                    return@capturePixels
                }
                if (bmp == null) return@capturePixels
                val cropPath = writeCrop(bmp, selection)
                val updated = (context ?: initial).copy(
                    selection = selection.copy(cropPath = cropPath),
                    bitmap = bmp,
                )
                if (myGen == generation) {
                    context = updated
                    onResolved(updated)
                } else {
                    if (!bmp.isRecycled) bmp.recycle()
                }
            }
        }
        return myGen
    }

    fun addTurn(request: String, intent: CircleIntent, response: String) {
        val cur = context ?: return
        context = cur.copy(turns = cur.turns + CircleTurn(request, intent, response, clock()))
    }

    fun clear() {
        generation++
        releaseContext(context)
        context = null
    }

    private fun pruneOrphanedCropsOnce() {
        if (!prunedOrphans.compareAndSet(false, true)) return
        val dir = cacheDirProvider() ?: return
        runCatching {
            dir.listFiles { f -> f.name.startsWith(CROP_PREFIX) }?.forEach { it.delete() }
        }
    }

    private fun releaseContext(ctx: CircleContext?) {
        if (ctx == null) return
        ctx.bitmap?.let { if (!it.isRecycled) it.recycle() }
        ctx.selection.cropPath?.let { runCatching { File(it).delete() } }
    }

    private fun writeCrop(frame: Bitmap, selection: ScreenSelection): String? {
        val dir = cacheDirProvider() ?: return null
        val b = selection.bounds
        if (b.isEmpty) return null
        val l = b.left.coerceIn(0, (frame.width - 1).coerceAtLeast(0))
        val t = b.top.coerceIn(0, (frame.height - 1).coerceAtLeast(0))
        val r = b.right.coerceIn(l + 1, frame.width.coerceAtLeast(l + 1))
        val bot = b.bottom.coerceIn(t + 1, frame.height.coerceAtLeast(t + 1))
        if (r <= l || bot <= t) return null
        return runCatching {
            val crop = Bitmap.createBitmap(frame, l, t, r - l, bot - t)
            val file = File(dir, "$CROP_PREFIX${clock()}.png")
            FileOutputStream(file).use { out -> crop.compress(Bitmap.CompressFormat.PNG, 90, out) }
            crop.recycle()
            file.absolutePath
        }.getOrNull()
    }

    companion object {
        const val CROP_PREFIX = "saarthi_circle_crop_"
    }
}
