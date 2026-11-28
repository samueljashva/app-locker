package dev.applocker.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot

/** 3x3 dot grid. Reports the dots visited, in order, as chars '0'..'8'. */
class PatternView(context: Context, private val onComplete: (CharArray) -> Unit) : View(context) {
    var inputEnabled = true

    private val selected = ArrayList<Int>()
    private var curX = 0f
    private var curY = 0f
    private var active = false

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.DKGRAY }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        strokeWidth = 6f
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val size = View.MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(size, size)
    }

    private fun cx(i: Int) = width / 6f * (1 + 2 * (i % 3))
    private fun cy(i: Int) = height / 6f * (1 + 2 * (i / 3))

    override fun onDraw(canvas: Canvas) {
        for (k in 1 until selected.size) {
            val a = selected[k - 1]
            val b = selected[k]
            canvas.drawLine(cx(a), cy(a), cx(b), cy(b), linePaint)
        }
        if (active && selected.isNotEmpty()) {
            val last = selected.last()
            canvas.drawLine(cx(last), cy(last), curX, curY, linePaint)
        }
        val r = width / 24f
        for (i in 0..8) {
            if (i in selected) canvas.drawCircle(cx(i), cy(i), r * 1.5f, fillPaint)
            else canvas.drawCircle(cx(i), cy(i), r, dotPaint)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!inputEnabled) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                curX = e.x
                curY = e.y
                active = true
                val hit = width / 10f
                for (i in 0..8) {
                    if (i !in selected && hypot(e.x - cx(i), e.y - cy(i)) < hit) selected.add(i)
                }
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                active = false
                finishPattern()
            }
            MotionEvent.ACTION_CANCEL -> {
                active = false
                selected.clear()
                invalidate()
            }
        }
        return true
    }

    private fun finishPattern() {
        if (selected.isEmpty()) return
        val c = CharArray(selected.size) { '0' + selected[it] }
        selected.clear()
        invalidate()
        onComplete(c)
    }
}
