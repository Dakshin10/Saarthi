/*
 * Portions adapted from ScreenSaathi (CircleSelectionView.kt).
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

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.hypot

/**
 * Full-screen touchable overlay surface shown only while the user is circling
 * part of the screen (explicit user-initiated action).
 */
class CircleSelectionView(
    context: Context,
    private val hintText: String,
    private val onSelectionComplete: (List<SelectionPoint>, SelectionShape) -> Unit,
    private val onCancel: () -> Unit,
) : View(context) {

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val points = mutableListOf<SelectionPoint>()
    private val livePath = Path()
    private var drawing = false
    private var committed = false

    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#B3000000")
    }
    private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#FFFFB300")
        strokeWidth = 4f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E6FFFFFF")
        textSize = 16f * density
        textAlign = Paint.Align.CENTER
    }

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
        isFocusableInTouchMode = true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (committed) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                points.clear()
                livePath.reset()
                val x = event.x.toInt()
                val y = event.y.toInt()
                points.add(SelectionPoint(x, y))
                livePath.moveTo(event.x, event.y)
                drawing = true
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!drawing) return false
                val x = event.x.toInt()
                val y = event.y.toInt()
                val last = points.lastOrNull()
                if (last == null || hypot((x - last.x).toDouble(), (y - last.y).toDouble()) >= 4.0) {
                    points.add(SelectionPoint(x, y))
                    livePath.lineTo(event.x, event.y)
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!drawing) return false
                drawing = false
                committed = true
                val box = SelectionBox.around(points)
                val shape = if (box.width < touchSlop && box.height < touchSlop) {
                    SelectionShape.POINT
                } else {
                    SelectionShape.CIRCLE
                }
                onSelectionComplete(points.toList(), shape)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                drawing = false
                onCancel()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            onCancel()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
        if (points.size >= 2) {
            canvas.drawPath(livePath, clearPaint)
            canvas.drawPath(livePath, strokePaint)
        } else if (hintText.isNotBlank()) {
            canvas.drawText(hintText, width / 2f, height * 0.18f, hintPaint)
        }
    }
}
