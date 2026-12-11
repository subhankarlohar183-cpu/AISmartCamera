package com.aismartcamera

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.RectF
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.Button
import android.widget.FrameLayout
import android.widget.SeekBar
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
import androidx.camera.core.ZoomState
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

class MainActivity : AppCompatActivity() {

    private enum class Phase { SCANNING, LOCKED }

    companion object {
        private const val SCAN_MS = 2500L              // itna time subject chunne mein
        private const val LOST_MS = 1500L              // subject itni der gayab to dobara scan
        private const val MANUAL_ZOOM_PAUSE_MS = 4000L // manual zoom ke baad auto-zoom ruka rahega
    }

    private lateinit var previewView: PreviewView
    private lateinit var overlay: OverlayView
    private lateinit var hintText: TextView
    private lateinit var modeBtn: Button
    private lateinit var zoomSeek: SeekBar
    private lateinit var zoomLabel: TextView

    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK

    private var autoMode = true
    private var phase = Phase.SCANNING
    private var scanStart = 0L
    private var locked: Subject? = null
    private var lastSeenLocked = 0L
    private var lastCandidates: List<Subject> = emptyList()

    private var perfectSince = 0L
    private var lastShot = 0L
    private var lastFocus = 0L
    private var lastManualZoom = 0L

    private val analysisExecutor = Executors.newSingleThreadExecutor()

    private val zoomObserver = Observer<ZoomState> { zs ->
        zoomLabel.text = String.format(Locale.US, "%.1fx", zs.zoomRatio)
        zoomSeek.progress = (zs.linearZoom * 100).toInt()
    }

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
        zoomSeek = findViewById(R.id.zoomSeek)
        zoomLabel = findViewById(R.id.zoomLabel)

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
        findViewById<Button>(R.id.relockBtn).setOnClickListener { startScan() }
        findViewById<Button>(R.id.flipBtn).setOnClickListener {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            startScan()
            startCamera()
        }

        // Zoom slider (manual)
        zoomSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    camera?.cameraControl?.setLinearZoom(progress / 100f)
                    lastManualZoom = SystemClock.elapsedRealtime()
                }
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        // Pinch-to-zoom + tap-to-lock
        val scaleDetector = ScaleGestureDetector(this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(d: ScaleGestureDetector): Boolean {
                    val zs = camera?.cameraInfo?.zoomState?.value ?: return true
                    val target = (zs.zoomRatio * d.scaleFactor)
                        .coerceIn(zs.minZoomRatio, zs.maxZoomRatio)
                    camera?.cameraControl?.setZoomRatio(target)
                    lastManualZoom = SystemClock.elapsedRealtime()
                    return true
                }
            })
        val tapDetector = GestureDetector(this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    lockAt(e.x, e.y)
                    return true
                }
            })
        overlay.setOnTouchListener { _, ev ->
            scaleDetector.onTouchEvent(ev)
            tapDetector.onTouchEvent(ev)
            true
        }

        startScan()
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
                .also { it.setAnalyzer(analysisExecutor, SubjectAnalyzer(::onCandidates)) }

            val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()

            provider.unbindAll()
            camera = provider.bindToLifecycle(this, selector, preview, imageCapture, analysis)
            camera?.cameraInfo?.zoomState?.observe(this, zoomObserver)
        }, ContextCompat.getMainExecutor(this))
    }

    // ---------- Subject lock logic ----------

    private fun startScan() {
        phase = Phase.SCANNING
        locked = null
        scanStart = 0L
        perfectSince = 0L
    }

    /** Har analysed frame par chalta hai (main thread). */
    private fun onCandidates(cands: List<Subject>) {
        lastCandidates = cands
        overlay.mirror = lensFacing == CameraSelector.LENS_FACING_FRONT
        val now = SystemClock.elapsedRealtime()
        if (phase == Phase.SCANNING) scanFrame(cands, now) else lockedFrame(cands, now)
    }

    private fun scanFrame(cands: List<Subject>, now: Long) {
        if (scanStart == 0L) scanStart = now
        val best = cands.maxByOrNull { score(it) }
        val remaining = SCAN_MS - (now - scanStart)
        overlay.update(best, cands.filter { it !== best }, OverlayState.SCANNING)

        if (remaining > 0) {
            val sec = ((remaining + 999) / 1000).toInt()
            hintText.text = "🔍 Subject chun raha hoon… ${sec}s\n(ya khud subject par tap karo)"
            return
        }
        if (best == null) {
            hintText.text = "🔍 Subject nahi mila… phone ghumao"
            return
        }
        lockOn(best, now)
    }

    private fun lockOn(s: Subject, now: Long) {
        locked = s
        phase = Phase.LOCKED
        lastSeenLocked = now
        perfectSince = 0L
        focusOn(s, true)
    }

    private fun lockedFrame(cands: List<Subject>, now: Long) {
        val cur = locked ?: run { startScan(); return }

        val match = cands.maxByOrNull { iou(it.box, cur.box) }
            ?.takeIf { iou(it.box, cur.box) > 0.2f }

        var visible = false
        if (match != null) {
            locked = Subject(smooth(cur.box, match.box), match.label)
            lastSeenLocked = now
            visible = true
        } else if (now - lastSeenLocked > LOST_MS) {
            startScan()
            hintText.text = "Subject kho gaya, dobara dhoondh raha hoon…"
            overlay.update(null, cands, OverlayState.SCANNING)
            return
        }

        val subject = locked ?: return
        val advice = FrameAdvisor.advise(subject)
        val perfect = visible && advice.verdict == Verdict.PERFECT

        overlay.update(subject, emptyList(), if (perfect) OverlayState.PERFECT else OverlayState.ADJUSTING)
        hintText.text = (if (autoMode) "🔒🤖 " else "🔒🧭 ") + advice.message

        focusOn(subject, false)
        if (autoMode) {
            if (visible) autoZoom(advice.zoomDelta)
            autoCapture(perfect)
        }
    }

    /** User ne jis cheez par tap kiya use lock karo. */
    private fun lockAt(x: Float, y: Float) {
        val w = overlay.width.toFloat()
        val h = overlay.height.toFloat()
        if (w == 0f || h == 0f) return
        var nx = x / w
        val ny = y / h
        if (lensFacing == CameraSelector.LENS_FACING_FRONT) nx = 1f - nx

        val hit = lastCandidates
            .filter { it.box.contains(nx, ny) }
            .minByOrNull { it.box.width() * it.box.height() }

        if (hit == null) {
            Toast.makeText(this, "Yahan koi subject nahi mila, kisi cheez par tap karo", Toast.LENGTH_SHORT).show()
            return
        }
        lockOn(hit, SystemClock.elapsedRealtime())
    }

    private fun score(s: Subject): Float {
        val area = s.box.width() * s.box.height()
        val dist = hypot(s.box.centerX() - 0.5f, s.box.centerY() - 0.5f)
        return area * max(0.05f, 1f - 1.2f * dist)
    }

    private fun iou(a: RectF, b: RectF): Float {
        val iw = min(a.right, b.right) - max(a.left, b.left)
        val ih = min(a.bottom, b.bottom) - max(a.top, b.top)
        if (iw <= 0f || ih <= 0f) return 0f
        val inter = iw * ih
        val union = a.width() * a.height() + b.width() * b.height() - inter
        return if (union <= 0f) 0f else inter / union
    }

    private fun smooth(old: RectF, new: RectF): RectF {
        val a = 0.4f
        return RectF(
            old.left + (new.left - old.left) * a,
            old.top + (new.top - old.top) * a,
            old.right + (new.right - old.right) * a,
            old.bottom + (new.bottom - old.bottom) * a
        )
    }

    // ---------- Camera actions ----------

    private fun autoZoom(delta: Float) {
        if (delta == 0f) return
        if (SystemClock.elapsedRealtime() - lastManualZoom < MANUAL_ZOOM_PAUSE_MS) return
        val zs = camera?.cameraInfo?.zoomState?.value ?: return
        val target = (zs.zoomRatio * (1f + delta))
            .coerceAtMost(4f)
            .coerceIn(zs.minZoomRatio, zs.maxZoomRatio)
        camera?.cameraControl?.setZoomRatio(target)
    }

    private fun focusOn(s: Subject, force: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastFocus < 2000) return
        lastFocus = now
        val x = if (lensFacing == CameraSelector.LENS_FACING_FRONT) 1f - s.box.centerX() else s.box.centerX()
        val point = previewView.meteringPointFactory.createPoint(
            x * previewView.width, s.box.centerY() * previewView.height
        )
        camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(point).build())
    }

    private fun autoCapture(perfect: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!perfect) {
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
