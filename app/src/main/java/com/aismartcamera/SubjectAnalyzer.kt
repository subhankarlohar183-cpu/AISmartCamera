package com.aismartcamera

import android.graphics.Rect
import android.graphics.RectF
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import kotlin.math.min

/**
 * Saare boxes normalized (0..1) hain, upright camera image mein.
 * Insaan ke liye: face box, aankhon ki line (eyeY), sir ka ghumav (lookY, + = image ke right),
 * aur aankhein khuli hone ki probability (eyesOpen).
 */
data class Subject(
    val box: RectF,
    val label: String,
    val isPerson: Boolean = false,
    val face: RectF? = null,
    val eyeY: Float = -1f,
    val lookY: Float = 0f,
    val eyesOpen: Float = 1f
)

/** Har frame par saare candidates + frame ki brightness (0..255) bhejta hai. */
class SubjectAnalyzer(
    private val onResult: (List<Subject>, Float) -> Unit
) : ImageAnalysis.Analyzer {

    private val faceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
            .build()
    )

    private val objectDetector = ObjectDetection.getClient(
        ObjectDetectorOptions.Builder()
            .setDetectorMode(ObjectDetectorOptions.STREAM_MODE)
            .enableClassification()
            .build()
    )

    @OptIn(ExperimentalGetImage::class)
    override fun analyze(proxy: ImageProxy) {
        val media = proxy.image
        if (media == null) {
            proxy.close()
            return
        }
        val brightness = measureBrightness(proxy)
        val rotation = proxy.imageInfo.rotationDegrees
        val image = InputImage.fromMediaImage(media, rotation)
        val sideways = rotation == 90 || rotation == 270
        val w = if (sideways) proxy.height else proxy.width
        val h = if (sideways) proxy.width else proxy.height

        faceDetector.process(image)
            .addOnSuccessListener { faces ->
                if (faces.isNotEmpty()) {
                    onResult(faces.map { personSubject(it, w, h) }, brightness)
                    proxy.close()
                } else {
                    detectObjects(image, w, h, proxy, brightness)
                }
            }
            .addOnFailureListener {
                onResult(emptyList(), brightness)
                proxy.close()
            }
    }

    private fun detectObjects(image: InputImage, w: Int, h: Int, proxy: ImageProxy, brightness: Float) {
        objectDetector.process(image)
            .addOnSuccessListener { list ->
                onResult(
                    list.map {
                        Subject(norm(it.boundingBox, w, h), niceLabel(it.labels.firstOrNull()?.text))
                    },
                    brightness
                )
            }
            .addOnFailureListener { onResult(emptyList(), brightness) }
            .addOnCompleteListener { proxy.close() }
    }

    /** Frame ki average roshni (Y plane se, tez sampling). */
    private fun measureBrightness(proxy: ImageProxy): Float {
        return try {
            val plane = proxy.planes[0]
            val buf = plane.buffer
            val rowStride = plane.rowStride
            val pixStride = plane.pixelStride
            var sum = 0L
            var n = 0
            var y = 0
            while (y < proxy.height) {
                var x = 0
                while (x < proxy.width) {
                    sum += buf.get(y * rowStride + x * pixStride).toInt() and 0xFF
                    n++
                    x += 16
                }
                y += 16
            }
            if (n == 0) 128f else sum.toFloat() / n
        } catch (e: Exception) {
            128f
        }
    }

    private fun niceLabel(text: String?): String = when (text) {
        "Home good" -> "Ghar ka saaman"
        "Fashion good" -> "Fashion item"
        "Food" -> "Khana"
        "Place" -> "Jagah"
        "Plant" -> "Paudha"
        null -> "Cheez"
        else -> text
    }

    /** Face se insaan ka subject: upper-body box + aankhon ki line + sir ka ghumav + aankhein. */
    private fun personSubject(face: Face, w: Int, h: Int): Subject {
        val fb = face.boundingBox
        val newW = fb.width() * 2.2f
        val newH = fb.height() * 3.5f
        val left = fb.exactCenterX() - newW / 2f
        val top = fb.top - fb.height() * 0.6f
        val body = RectF(left, top, left + newW, top + newH)

        val le = face.getLandmark(FaceLandmark.LEFT_EYE)?.position
        val re = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position
        val eyePx = if (le != null && re != null) (le.y + re.y) / 2f
        else fb.top + fb.height() * 0.42f

        val eyesOpen = min(face.leftEyeOpenProbability ?: 1f, face.rightEyeOpenProbability ?: 1f)

        return Subject(
            box = norm(body, w, h),
            label = "Insaan",
            isPerson = true,
            face = norm(fb, w, h),
            eyeY = (eyePx / h).coerceIn(0f, 1f),
            lookY = face.headEulerAngleY,
            eyesOpen = eyesOpen
        )
    }

    private fun norm(r: Rect, w: Int, h: Int) = norm(RectF(r), w, h)

    private fun norm(r: RectF, w: Int, h: Int) = RectF(
        (r.left / w).coerceIn(0f, 1f),
        (r.top / h).coerceIn(0f, 1f),
        (r.right / w).coerceIn(0f, 1f),
        (r.bottom / h).coerceIn(0f, 1f)
    )
}
