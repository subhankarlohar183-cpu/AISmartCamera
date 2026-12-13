package com.aismartcamera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.max
import kotlin.math.min

/** AI ne jo "best shot" suggest kiya: naam, ideal crop box (0..1), chhota tip aur Look. */
data class AiShot(
    val label: String,
    val box: RectF,
    val tip: String,
    val look: String = "natural"
)

/**
 * Cloud AI (Gemini ya Claude) se scene ka best shot nikalta hai.
 * API key sirf phone ke andar (private storage) rehti hai, code ya GitHub mein nahi.
 */
object AiScene {
    const val PROVIDER_GEMINI = "gemini"
    const val PROVIDER_CLAUDE = "claude"
    const val DEFAULT_GEMINI_MODEL = "gemini-3.5-flash"
    const val DEFAULT_CLAUDE_MODEL = "claude-haiku-5-5"

    private val PROMPT = """
You are a street and travel photographer with a cinematic, editorial eye (moody film photography). The image is the live camera view (portrait 3:4).
Pick the single best "hero shot" available RIGHT NOW and the tightest strong crop around it.

Style to aim for:
- Prefer a TIGHT, telephoto-style crop of a small, distant detail over the whole scene (a tiny family on a beach, one palm tree against the sky, a person crossing a pool of light, birds around a dome).
- The subject stays small and calm inside generous negative space (sky, sea, sand, a plain wall).
- Light is the hero: golden hour, backlight, pools of light, silhouettes, deep shadows.
- One clear subject, off-center on a third, level horizon, room in the direction the subject faces or moves.
- Helpful extras: natural frames (branches, arches), leading lines, layered depth, a person for scale, one accent colour.
- Avoid: cluttered foreground, flat dull light, centered snapshots, busy edges, cut-off limbs.

Reply with ONLY compact JSON, no markdown:
{"subject":"2-4 word name in English","box":[x,y,w,h],"tip":"max 8 words coaching tip in Hinglish (Roman Hindi)","look":"warm|golden|bw|sepia|natural"}
box is the ideal final crop as fractions of the image width and height (0 to 1), origin at top-left, x and y are the top-left corner of the crop. Keep the box aspect ratio close to 3:4 portrait.
look is the colour grade that suits the scene: warm (faded warm film), golden (golden hour glow), bw (moody black and white), sepia, or natural.
""".trimIndent()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("ai_prefs", Context.MODE_PRIVATE)

    fun provider(ctx: Context): String =
        prefs(ctx).getString("provider", PROVIDER_GEMINI) ?: PROVIDER_GEMINI

    fun apiKey(ctx: Context): String = prefs(ctx).getString("key", "") ?: ""

    fun hasKey(ctx: Context): Boolean = apiKey(ctx).isNotBlank()

    fun model(ctx: Context): String {
        val saved = prefs(ctx).getString("model", "") ?: ""
        if (saved.isNotBlank()) return saved
        return if (provider(ctx) == PROVIDER_CLAUDE) DEFAULT_CLAUDE_MODEL else DEFAULT_GEMINI_MODEL
    }

    fun save(ctx: Context, provider: String, key: String, model: String) {
        prefs(ctx).edit()
            .putString("provider", provider)
            .putString("key", key.trim())
            .putString("model", model.trim())
            .apply()
    }

    /** Bitmap ko chhota karke JPEG + base64 banata hai (internet par kam data jaye). */
    fun encode(bmp: Bitmap): String {
        val scale = 768f / max(bmp.width, bmp.height)
        val small = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true
            )
        } else bmp
        val out = ByteArrayOutputStream()
        small.compress(Bitmap.CompressFormat.JPEG, 70, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    /** Blocking call: background thread par chalao. */
    fun analyze(ctx: Context, jpegBase64: String): AiShot {
        val key = apiKey(ctx)
        val model = model(ctx)
        val text = if (provider(ctx) == PROVIDER_CLAUDE) callClaude(key, model, jpegBase64)
        else callGemini(key, model, jpegBase64)
        return parse(text)
    }

    private fun callGemini(key: String, model: String, b64: String): String {
        val parts = JSONArray()
            .put(JSONObject().put("text", PROMPT))
            .put(
                JSONObject().put(
                    "inline_data",
                    JSONObject().put("mime_type", "image/jpeg").put("data", b64)
                )
            )
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put(
                "generationConfig",
                JSONObject().put("temperature", 0.2).put("response_mime_type", "application/json")
            )
        val resp = post(
            "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent",
            mapOf("x-goog-api-key" to key),
            body.toString()
        )
        val outParts = JSONObject(resp).getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts")
        val sb = StringBuilder()
        for (i in 0 until outParts.length()) sb.append(outParts.getJSONObject(i).optString("text", ""))
        return sb.toString()
    }

    private fun callClaude(key: String, model: String, b64: String): String {
        val content = JSONArray()
            .put(
                JSONObject().put("type", "image").put(
                    "source",
                    JSONObject().put("type", "base64").put("media_type", "image/jpeg").put("data", b64)
                )
            )
            .put(JSONObject().put("type", "text").put("text", PROMPT))
        val body = JSONObject()
            .put("model", model)
            .put("max_tokens", 400)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
        val resp = post(
            "https://api.anthropic.com/v1/messages",
            mapOf("x-api-key" to key, "anthropic-version" to "2023-06-01"),
            body.toString()
        )
        val arr = JSONObject(resp).getJSONArray("content")
        val sb = StringBuilder()
        for (i in 0 until arr.length()) sb.append(arr.getJSONObject(i).optString("text", ""))
        return sb.toString()
    }

    private fun post(url: String, headers: Map<String, String>, body: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 45000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw RuntimeException("HTTP $code: ${text.take(200)}")
            return text
        } finally {
            conn.disconnect()
        }
    }

    private fun parse(raw: String): AiShot {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) throw RuntimeException("AI ka jawab samajh nahi aaya")
        val o = JSONObject(raw.substring(start, end + 1))
        val arr = o.getJSONArray("box")
        var x = arr.getDouble(0).toFloat()
        var y = arr.getDouble(1).toFloat()
        var w = arr.getDouble(2).toFloat()
        var h = arr.getDouble(3).toFloat()
        // Agar AI ne percent (0..100) diya ho
        if (x > 1.5f || y > 1.5f || w > 1.5f || h > 1.5f) {
            x /= 100f; y /= 100f; w /= 100f; h /= 100f
        }
        x = x.coerceIn(0f, 0.9f)
        y = y.coerceIn(0f, 0.9f)
        w = min(max(w, 0.1f), 1f - x)
        h = min(max(h, 0.1f), 1f - y)
        val label = o.optString("subject", "AI shot").take(30)
        val tip = o.optString("tip", "").take(60)
        val look = o.optString("look", "natural").lowercase().take(12)
        return AiShot(label, RectF(x, y, x + w, y + h), tip, look)
    }
}
