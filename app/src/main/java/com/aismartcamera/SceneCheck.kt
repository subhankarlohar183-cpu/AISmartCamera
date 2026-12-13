package com.aismartcamera

import android.graphics.RectF

/** Scene ki jaanch ka nateeja. */
data class SceneReport(
    val lightMsg: String? = null,   // subject ki roshni ki problem
    val layoutMsg: String? = null,  // khali jagah / kinare se kat-ta subject
    val evSuggest: Int = 0          // +1 = EV badhao, -1 = EV ghatao
)

/** "Perfect" bolne se pehle poore frame ki jaanch (offline). */
object SceneCheck {
    private const val EDGE = 0.012f
    private const val DARK_SUBJECT = 70f
    private const val BRIGHT_SUBJECT = 215f
    private const val DEAD_SPACE_DARK = 40f

    fun meanLuma(grid: FloatArray): Float {
        if (grid.isEmpty()) return 128f
        var sum = 0f
        for (v in grid) sum += v
        return sum / grid.size
    }

    /** Box ke andar ke cells ki average roshni; cells na milein to poore frame ki. */
    fun regionLuma(grid: FloatArray, box: RectF): Float {
        if (grid.size != GRID_COLS * GRID_ROWS) return 128f
        var sum = 0f
        var n = 0
        for (j in 0 until GRID_ROWS) {
            val v = (j + 0.5f) / GRID_ROWS
            if (v < box.top || v > box.bottom) continue
            for (i in 0 until GRID_COLS) {
                val u = (i + 0.5f) / GRID_COLS
                if (u < box.left || u > box.right) continue
                sum += grid[j * GRID_COLS + i]
                n++
            }
        }
        return if (n == 0) meanLuma(grid) else sum / n
    }

    private fun overlapRatio(a: RectF, b: RectF): Float {
        val iw = minOf(a.right, b.right) - maxOf(a.left, b.left)
        val ih = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
        if (iw <= 0f || ih <= 0f) return 0f
        val areaA = maxOf(a.width() * a.height(), 0.0001f)
        return (iw * ih) / areaA
    }

    private fun cutMessage(b: RectF, who: String): String? = when {
        b.left < EDGE -> "✂️ $who left kinare se kat raha hai — phone thoda LEFT ghumao ya zoom out"
        b.right > 1f - EDGE -> "✂️ $who right kinare se kat raha hai — phone thoda RIGHT ghumao ya zoom out"
        b.top < EDGE -> "✂️ $who upar se kat raha hai — phone thoda UPAR karo ya zoom out"
        b.bottom > 1f - EDGE -> "✂️ $who neeche se kat raha hai — phone thoda NEECHE karo ya zoom out"
        else -> null
    }

    /**
     * subject = jis cheez ki framing ho rahi hai, cands = frame ke saare candidates,
     * hero = AI ka tight crop (isme kinare wali jaanch nahi).
     */
    fun check(grid: FloatArray, subject: Subject, cands: List<Subject>, hero: Boolean): SceneReport {
        if (grid.size != GRID_COLS * GRID_ROWS) return SceneReport()

        // 1) Subject ki roshni
        var lightMsg: String? = null
        var ev = 0
        val subjLuma = regionLuma(grid, subject.box)
        if (subjLuma < DARK_SUBJECT) {
            lightMsg = "🌑 Subject andhere mein hai — EV badhao ya torch/flash on karo"
            ev = 1
        } else if (subjLuma > BRIGHT_SUBJECT) {
            lightMsg = "☀️ Subject bahut chamak raha hai — EV kam karo"
            ev = -1
        }

        // 2) Upar ya neeche bada khali andhera
        var layoutMsg: String? = null
        val box = subject.box
        if (box.top > 0.30f &&
            regionLuma(grid, RectF(0f, 0f, 1f, box.top - 0.03f)) < DEAD_SPACE_DARK
        ) {
            layoutMsg = "⬆️ Upar bada khali andhera hai — phone thoda NEECHE karo ya paas aao"
        } else if (1f - box.bottom > 0.30f &&
            regionLuma(grid, RectF(0f, box.bottom + 0.03f, 1f, 1f)) < DEAD_SPACE_DARK
        ) {
            layoutMsg = "⬇️ Neeche bada khali andhera hai — phone thoda UPAR karo ya paas aao"
        }

        // 3) Subject khud kinare se kat raha hai? (insaan ke liye sirf chehra dekhte hain)
        if (layoutMsg == null && !hero) {
            val edgeBox = if (subject.isPerson) (subject.face ?: box) else box
            layoutMsg = cutMessage(edgeBox, "Subject")
        }

        // 4) Doosre insaan jo kinare par kat rahe hain
        if (layoutMsg == null) {
            for (c in cands) {
                if (!c.isPerson) continue
                if (overlapRatio(c.box, subject.box) > 0.5f) continue // wahi subject hai
                val fb = c.face ?: c.box
                if (fb.width() * fb.height() < 0.01f) continue
                val m = cutMessage(fb, "Ek insaan")
                if (m != null) {
                    layoutMsg = m
                    break
                }
            }
        }
        return SceneReport(lightMsg, layoutMsg, ev)
    }
}
