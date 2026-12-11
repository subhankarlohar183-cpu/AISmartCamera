package com.aismartcamera

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var overlay: OverlayView
    private lateinit var hintText: TextView
    private lateinit var modeBtn: Button

    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK

    private var autoMode = true          // true = AUTO (khud zoom + khud photo), false = GUIDE (sirf salaah)
    private var perfectSince = 0L
    private var lastShot = 0L
    private var lastFocus = 0L

    private val analysisExecutor = Executors.newSingleThreadExecutor()

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera() else hintText.text = "Camera permission zaroori hai"
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        previewView = findViewById(R.id.previewView)
        overlay = findViewById(R.id.overlay)
        hintText = findViewById(R.id.hintText)
        modeBtn = findViewById(R.id.modeBtn)

        // Preview ko 3:4 rakho taaki AI box aur preview match karein
        val container = findViewById<FrameLayout>(R.id.container)
        container.post {
            container.layoutParams.height = container.width * 4 / 3
            container.requestLayout()
        }

        modeBtn.setOnClickListener {
            autoMode = !autoMode
            modeBtn.text = if (autoMode) "MODE: AUTO" else "MODE: GUIDE"
            perfectSince = 0L
        }
        findViewById<Button>(R.id.shutterBtn).setOnClickListener { takePhoto() }
        findViewById<Button>(R.id.flipBtn).setOnClickListener {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            startCamera()
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) startCamera() else permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = providerFuture.get()

            val preview = Preview.Builder()
                .setTargetAspectRatio(AspectRatio.RATIO_4_3)
                .build()
                .also { it.setSurfaceProvider(previewView.surfaceProvider) }

            imageCapture = ImageCapture.Builder()
                .setTargetAspectRatio(AspectRatio.RATIO_4_3)
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .build()

            val analysis = ImageAnalysis.Builder()
                .setTargetAspectRatio(AspectRatio.RATIO_4_3)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also { it.setAnalyzer(analysisExecutor, SubjectAnalyzer(::onSubject)) }

            val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()

            provider.unbindAll()
            camera = provider.bindToLifecycle(this, selector, preview, imageCapture, analysis)
        }, ContextCompat.getMainExecutor(this))
    }

    /** Har analysed frame par chalta hai (main thread). */
    private fun onSubject(subject: Subject?) {
        val advice = FrameAdvisor.advise(subject)
        overlay.mirror = lensFacing == CameraSelector.LENS_FACING_FRONT
        overlay.update(subject, advice.verdict == Verdict.PERFECT)
        hintText.text = (if (autoMode) "🤖 " else "🧭 ") + advice.message

        if (autoMode) {
            autoZoom(advice.zoomDelta)
            focusOn(subject)
            autoCapture(advice.verdict)
        }
    }

    private fun autoZoom(delta: Float) {
        if (delta == 0f) return
        val zs = camera?.cameraInfo?.zoomState?.value ?: return
        val target = (zs.zoomRatio * (1f + delta))
            .coerceAtMost(4f)
            .coerceIn(zs.minZoomRatio, zs.maxZoomRatio)
        camera?.cameraControl?.setZoomRatio(target)
    }

    private fun focusOn(s: Subject?) {
        if (s == null) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastFocus < 1500) return
        lastFocus = now
        val x = if (lensFacing == CameraSelector.LENS_FACING_FRONT) 1f - s.box.centerX() else s.box.centerX()
        val point = previewView.meteringPointFactory.createPoint(
            x * previewView.width, s.box.centerY() * previewView.height
        )
        camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(point).build())
    }

    private fun autoCapture(verdict: Verdict) {
        val now = SystemClock.elapsedRealtime()
        if (verdict != Verdict.PERFECT) {
            perfectSince = 0L
            return
        }
        if (perfectSince == 0L) perfectSince = now
        if (now - perfectSince > 1200 && now - lastShot > 3000) {
            lastShot = now
            perfectSince = 0L
            takePhoto()
        }
    }

    private fun takePhoto() {
        val capture = imageCapture ?: return
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "AI_${System.currentTimeMillis()}")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/AISmartCamera")
        }
        val options = ImageCapture.OutputFileOptions.Builder(
            contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
        ).build()

        capture.takePicture(
            options,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    Toast.makeText(this@MainActivity, "Photo save ho gayi ✅", Toast.LENGTH_SHORT).show()
                }

                override fun onError(e: ImageCaptureException) {
                    Toast.makeText(this@MainActivity, "Error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        analysisExecutor.shutdown()
    }
}
