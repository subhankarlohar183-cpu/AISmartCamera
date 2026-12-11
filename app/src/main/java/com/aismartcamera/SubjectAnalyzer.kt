package com.aismartcamera

import android.graphics.Rect
import android.graphics.RectF
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions

/** box is normalized (0..1) in the upright camera image. */
data class Subject(val box: RectF, val label: String)

/** Har frame par saare candidates (faces ya objects) ki list bhejta hai. */
class SubjectAnalyzer(private val onResult: (List<Subject>) -> Unit) : ImageAnalysis.Analyzer {

    private val faceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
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
        val rotation = proxy.imageInfo.rotationDegrees
        val image = InputImage.fromMediaImage(media, rotation)
        val sideways = rotation == 90 || rotation == 270
        val w = if (sideways) proxy.height else proxy.width
        val h = if (sideways) proxy.width else proxy.height

        faceDetector.process(image)
            .addOnSuccessListener { faces ->
                if (faces.isNotEmpty()) {
                    onResult(faces.map { personSubject(it.boundingBox, w, h) })
                    proxy.close()
                } else {
                    detectObjects(image, w, h, proxy)
                }
            }
            .addOnFailureListener {
                onResult(emptyList())
                proxy.close()
            }
    }

    private fun detectObjects(image: InputImage, w: Int, h: Int, proxy: ImageProxy) {
        objectDetector.process(image)
            .addOnSuccessListener { list ->
                onResult(
                    list.map {
                        Subject(norm(it.boundingBox, w, h), niceLabel(it.labels.firstOrNull()?.text))
                    }
                )
            }
            .addOnFailureListener { onResult(emptyList()) }
            .addOnCompleteListener { proxy.close() }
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

    /** Face box ko upper-body jitna bada karta hai taaki framing sahi lage. */
    private fun personSubject(face: Rect, w: Int, h: Int): Subject {
        val newW = face.width() * 2.2f
        val newH = face.height() * 3.5f
        val left = face.exactCenterX() - newW / 2f
        val top = face.top - face.height() * 0.6f
        val box = RectF(left, top, left + newW, top + newH)
        return Subject(norm(box, w, h), "Insaan")
    }

    private fun norm(r: Rect, w: Int, h: Int) = norm(RectF(r), w, h)

    private fun norm(r: RectF, w: Int, h: Int) = RectF(
        (r.left / w).coerceIn(0f, 1f),
        (r.top / h).coerceIn(0f, 1f),
        (r.right / w).coerceIn(0f, 1f),
        (r.bottom / h).coerceIn(0f, 1f)
    )
}
