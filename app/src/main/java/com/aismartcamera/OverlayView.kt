package com.aismartcamera

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

class OverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var subject: Subject? = null
    private var perfect = false
    var mirror = false

    private val gridPaint = Paint().apply {
        color = Color.argb(136, 255, 255, 255)
        strokeWidth = 2f
    }
    private val boxPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }
    private val textPaint = Paint().apply {
        color = Color.WHITE
        textSize = 40f
        isAntiAlias = true
    }

    fun update(s: Subject?, isPerfect: Boolean) {
        subject = s
        perfect = isPerfect
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()

        // Rule-of-thirds grid
        for (i in 1..2) {
            canvas.drawLine(w * i / 3f, 0f, w * i / 3f, h, gridPaint)
            canvas.drawLine(0f, h * i / 3f, w, h * i / 3f, gridPaint)
        }

        subject?.let { s ->
            val left = if (mirror) 1f - s.box.right else s.box.left
            val right = if (mirror) 1f - s.box.left else s.box.right
            boxPaint.color = if (perfect) Color.GREEN else Color.YELLOW
            canvas.drawRect(left * w, s.box.top * h, right * w, s.box.bottom * h, boxPaint)
            canvas.drawText(s.label, left * w + 8f, s.box.top * h + 44f, textPaint)
        }
    }
}
