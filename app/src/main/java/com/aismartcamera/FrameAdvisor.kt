package com.aismartcamera

import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

enum class Verdict { NO_SUBJECT, ADJUST, PERFECT }

/** Phone ki halat: tilt (degree), steady (hilna band), brightness (0..255). */
data class FrameContext(val tiltDeg: Float, val steady: Boolean, val brightness: Float)

/**
 * zoomDelta: + = zoom in, - = zoom out.
 * score: 0..100 framing quality.
 * target: ideal frame jahan subject ko lana hai (normalized).
 */
data class Advice(
    val verdict: Verdict,
    val message: String,
    val zoomDelta: Float = 0f,
    val score: Int = 0,
    val target: RectF? = null
)

/** Framing AI v2: studio-style composition rules. */
object FrameAdvisor {
    // Insaan: face ki height frame ki height ka kitna hissa
    private const val PERSON_FACE_IDEAL = 0.24f
    private const val PERSON_FACE_MIN = 0.15f
    private const val PERSON_FACE_MAX = 0.36f

    // Cheez: sqrt(area) (area ~ 18%..55%, ideal ~32%)
    private const val OBJ_IDEAL = 0.57f
    private const val OBJ_MIN = 0.42f
    private const val OBJ_MAX = 0.74f

    // AI "hero crop": subject frame ko zyada bharna chahiye (tight frame)
    private const val HERO_IDEAL = 0.78f
    private const val HERO_MIN = 0.62f
    private const val HERO_MAX = 0.92f

    private const val EYE_LINE = 0.34f // aankhein upar-teesri line ke paas
    private const val MIN_BRIGHTNESS = 40f
    private const val MAX_TILT = 3.5f
    private val THIRDS = floatArrayOf(1f / 3f, 0.5f, 2f / 3f)

    private fun nearest(v: Float): Float {
        var best = THIRDS[0]
        for (t in THIRDS) if (abs(t - v) < abs(best - v)) best = t
        return best
    }

    private fun clamp01(v: Float) = v.coerceIn(0f, 1f)

    fun advise(
        s: Subject?,
        ctx: FrameContext,
        hero: Boolean = false,
        scene: SceneReport? = null
    ): Advice {
        if (s == null) return Advice(Verdict.NO_SUBJECT, "Subject dhoondh raha hoon… phone ghumao")

        val f = s.face
        val person = s.isPerson && f != null

        val sizeNow: Float
        val ideal: Float
        val lo: Float
        val hi: Float
        val cx: Float
        val cy: Float
        val tx: Float
        val ty: Float
        val tolX: Float
        val tolY: Float

        if (person && f != null) {
            sizeNow = f.height()
            ideal = PERSON_FACE_IDEAL
            lo = PERSON_FACE_MIN
            hi = PERSON_FACE_MAX
            cx = f.centerX()
            cy = if (s.eyeY >= 0f) s.eyeY else f.top + f.height() * 0.42f
            // dekhne wali taraf thodi khali jagah (looking room)
            tx = when {
                s.lookY > 12f -> 0.42f
                s.lookY < -12f -> 0.58f
                else -> 0.5f
            }
            ty = EYE_LINE
            tolX = 0.09f
            tolY = 0.06f
        } else if (hero) {
            sizeNow = sqrt(s.box.width() * s.box.height())
            ideal = HERO_IDEAL
            lo = HERO_MIN
            hi = HERO_MAX
            cx = s.box.centerX()
            cy = s.box.centerY()
            tx = 0.5f
            ty = 0.5f
            tolX = 0.10f
            tolY = 0.10f
        } else {
            sizeNow = sqrt(s.box.width() * s.box.height())
            ideal = OBJ_IDEAL
            lo = OBJ_MIN
            hi = OBJ_MAX
            cx = s.box.centerX()
            cy = s.box.centerY()
            tx = nearest(cx)
            ty = nearest(cy)
            tolX = if (abs(tx - 0.5f) < 0.01f) 0.12f else 0.07f
            tolY = if (abs(ty - 0.5f) < 0.01f) 0.12f else 0.07f
        }

        val dx = cx - tx
        val dy = cy - ty
        val sizeOk = sizeNow in lo..hi
        val xOk = abs(dx) <= tolX
        val yOk = abs(dy) <= tolY
        val levelOk = abs(ctx.tiltDeg) <= MAX_TILT
        val lightOk = ctx.brightness >= MIN_BRIGHTNESS
        val eyesOk = !person || s.eyesOpen >= 0.4f
        val lightMsg = scene?.lightMsg
        val layoutMsg = scene?.layoutMsg

        // Auto-zoom: ideal size ki taraf dheere dheere
        val ratio = ideal / max(sizeNow, 0.01f)
        val raw = ((ratio - 1f) * 0.06f).coerceIn(-0.03f, 0.03f)
        val zoomRaw = when {
            sizeOk -> 0f
            raw >= 0f -> max(raw, 0.008f)
            else -> min(raw, -0.008f)
        }
        // Hero crop: pehle sahi position, phir zoom-in (warna subject frame se bahar chala jayega)
        val zoomDelta = if (hero && zoomRaw > 0f && (!xOk || !yOk)) 0f else zoomRaw

        // Framing score (0..100)
        val sizeErr = abs(ln(max(sizeNow, 0.01f) / ideal)) / ln(2f)
        var score = (100f
                - 30f * clamp01(sizeErr)
                - 25f * clamp01(abs(dx) / 0.25f)
                - 25f * clamp01(abs(dy) / 0.25f)
                - 10f * clamp01(abs(ctx.tiltDeg) / 8f)
                - (if (ctx.steady) 0f else 10f)).toInt().coerceIn(0, 100)
        if (!lightOk) score = min(score, 40)
        if (lightMsg != null) score = min(score, 55)
        if (layoutMsg != null) score = min(score, 80)

        // Ideal frame (ghost) jahan subject ko lana hai
        val r = ratio.coerceIn(0.5f, 2f)
        val gw = s.box.width() * r
        val gh = s.box.height() * r
        val gcy = if (person) ty + (s.box.centerY() - cy) * r else ty
        val target = RectF(
            max(0f, tx - gw / 2f), max(0f, gcy - gh / 2f),
            min(1f, tx + gw / 2f), min(1f, gcy + gh / 2f)
        )

        val msg: String? = when {
            !lightOk -> "🌑 Roshni bahut kam hai — torch/flash on karo ya light mein aao"
            lightMsg != null -> lightMsg
            !sizeOk && sizeNow < lo -> "${s.label}: thoda paas aao / zoom in"
            !sizeOk -> "${s.label}: thoda peeche hato / zoom out"
            !levelOk ->
                if (ctx.tiltDeg > 0) "Phone sidha karo ⟲ (thoda anti-clockwise)"
                else "Phone sidha karo ⟳ (thoda clockwise)"
            !xOk -> {
                val side = if (dx < 0) "Phone thoda LEFT ghumao ←" else "Phone thoda RIGHT ghumao →"
                if (person && tx != 0.5f) "$side (dekhne wali taraf jagah)" else side
            }
            !yOk -> {
                val v = if (dy < 0) "Phone thoda UPAR karo ↑" else "Phone thoda NEECHE karo ↓"
                if (person) "$v (aankhein upar-teesri line par)" else v
            }
            layoutMsg != null -> layoutMsg
            !eyesOk -> "👀 Aankhein khuli rakhne bolo"
            !ctx.steady -> "🤚 Phone ko sthir rakho"
            else -> null
        }

        if (msg == null) {
            return Advice(Verdict.PERFECT, "✅ Perfect frame! Hold karo", 0f, max(score, 92), null)
        }
        return Advice(Verdict.ADJUST, msg, zoomDelta, score, target)
    }
}
