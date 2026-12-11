package com.aismartcamera

enum class Verdict { NO_SUBJECT, ADJUST, PERFECT }

/** zoomDelta: + = zoom in, - = zoom out (har frame par chhota step). */
data class Advice(val verdict: Verdict, val message: String, val zoomDelta: Float = 0f)

object FrameAdvisor {
    private const val MIN_FILL = 0.22f   // subject frame ka kam se kam 22%
    private const val MAX_FILL = 0.60f   // zyada se zyada 60%

    fun advise(s: Subject?): Advice {
        if (s == null) return Advice(Verdict.NO_SUBJECT, "Subject dhoondh raha hoon… phone ghumao")

        val fill = s.box.width() * s.box.height()
        val cx = s.box.centerX()
        val cy = s.box.centerY()

        return when {
            fill < MIN_FILL -> Advice(Verdict.ADJUST, "${s.label}: thoda paas aao / zoom in", 0.015f)
            fill > MAX_FILL -> Advice(Verdict.ADJUST, "${s.label}: thoda peeche hato / zoom out", -0.015f)
            cx < 0.38f -> Advice(Verdict.ADJUST, "Phone thoda LEFT ghumao ←")
            cx > 0.62f -> Advice(Verdict.ADJUST, "Phone thoda RIGHT ghumao →")
            cy < 0.32f -> Advice(Verdict.ADJUST, "Phone thoda UPAR karo ↑")
            cy > 0.58f -> Advice(Verdict.ADJUST, "Phone thoda NEECHE karo ↓")
            else -> Advice(Verdict.PERFECT, "✅ Perfect frame! Hold karo")
        }
    }
}
