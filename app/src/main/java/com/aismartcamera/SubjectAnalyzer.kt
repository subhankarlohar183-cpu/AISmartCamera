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

class SubjectAnalyzer(private val onResult: (Subject?) -> Unit) : ImageAnalysis.Analyzer {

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
                val face = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
                if (face != null) {
                    onResult(personSubject(face.boundingBox, w, h))
                    proxy.close()
                } else {
                    detectObjects(image, w, h, proxy)
                }
            }
            .addOnFailureListener {
                onResult(null)
                proxy.close()
            }
    }

    private fun detectObjects(image: InputImage, w: Int, h: Int, proxy: ImageProxy) {
        objectDetector.process(image)
            .addOnSuccessListener { list ->
                val best = list.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
                onResult(
                    best?.let {
                        Subject(norm(it.boundingBox, w, h), it.labels.firstOrNull()?.text ?: "Object")
                    }
                )
            }
            .addOnFailureListener { onResult(null) }
            .addOnCompleteListener { proxy.close() }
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
