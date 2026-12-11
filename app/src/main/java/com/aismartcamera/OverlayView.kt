package com.aismartcamera

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs

enum class OverlayState { SCANNING, ADJUSTING, PERFECT }

class OverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var main: Subject? = null
    private var others: List<Subject> = emptyList()
    private var state = OverlayState.SCANNING
    private var tilt = 0f
    var mirror = false

    var showGrid = true
        set(value) {
            field = value
            invalidate()
        }

    private val gridPaint = Paint().apply {
        color = Color.argb(110, 255, 255, 255)
        strokeWidth = 2f
    }
    private val thinPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.argb(150, 255, 255, 255)
    }
    private val boxPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 8f
    }
    private val textPaint = Paint().apply {
        color = Color.WHITE
        textSize = 40f
        isAntiAlias = true
        setShadowLayer(6f, 0f, 0f, Color.BLACK)
    }
    private val levelPaint = Paint().apply {
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
        isAntiAlias = true
    }

    fun update(main: Subject?, others: List<Subject>, state: OverlayState) {
        this.main = main
        this.others = others
        this.state = state
        invalidate()
    }

    /** Phone ka tilt (degree). + = phone clockwise jhuka hua. */
    fun updateTilt(deg: Float) {
        tilt = deg
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()

        if (showGrid) {
            for (i in 1..2) {
                canvas.drawLine(w * i / 3f, 0f, w * i / 3f, h, gridPaint)
                canvas.drawLine(0f, h * i / 3f, w, h * i / 3f, gridPaint)
            }
        }

        drawLevel(canvas, w, h)

        for (s in others) drawBox(canvas, s, thinPaint, w, h, false)

        main?.let { s ->
            boxPaint.color = when (state) {
                OverlayState.SCANNING -> Color.YELLOW
                OverlayState.ADJUSTING -> Color.rgb(255, 170, 0)
                OverlayState.PERFECT -> Color.GREEN
            }
            drawBox(canvas, s, boxPaint, w, h, true)
        }
    }

    /** Horizon level: seedha ho to hara ho jata hai. */
    private fun drawLevel(canvas: Canvas, w: Float, h: Float) {
        if (abs(tilt) > 30f) return
        val cx = w / 2f
        val cy = h / 2f
        val len = w * 0.16f
        levelPaint.color =
            if (abs(tilt) < 1.2f) Color.GREEN else Color.argb(220, 255, 255, 255)

        // fixed side marks
        canvas.drawLine(cx - len * 1.6f, cy, cx - len * 1.15f, cy, levelPaint)
        canvas.drawLine(cx + len * 1.15f, cy, cx + len * 1.6f, cy, levelPaint)

        // tilting horizon line
        canvas.save()
        canvas.rotate(-tilt, cx, cy)
        canvas.drawLine(cx - len, cy, cx + len, cy, levelPaint)
        canvas.restore()
    }

    private fun drawBox(canvas: Canvas, s: Subject, paint: Paint, w: Float, h: Float, label: Boolean) {
        val left = if (mirror) 1f - s.box.right else s.box.left
        val right = if (mirror) 1f - s.box.left else s.box.right
        canvas.drawRect(left * w, s.box.top * h, right * w, s.box.bottom * h, paint)
        if (label) canvas.drawText(s.label, left * w + 10f, s.box.top * h + 46f, textPaint)
    }
}
