package com.aismartcamera

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.RectF
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Bundle
import android.os.CountDownTimer
import android.os.SystemClock
import android.provider.MediaStore
import android.text.InputType
import android.util.Size
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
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
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

class MainActivity : AppCompatActivity() {

    private enum class Phase { SCANNING, LOCKED }

    companion object {
        private const val SCAN_MS = 2500L              // itna time subject chunne mein
        private const val LOST_MS = 1500L              // subject itni der gayab to dobara scan
        private const val MANUAL_ZOOM_PAUSE_MS = 4000L // manual zoom ke baad auto-zoom ruka rahega
        private const val AI_STATIC_MS = 10000L        // AI frame (bina tracking wala) itni der valid
    }

    private lateinit var previewView: PreviewView
    private lateinit var overlay: OverlayView
    private lateinit var hintText: TextView
    private lateinit var modeBtn: Button
    private lateinit var zoomSeek: SeekBar
    private lateinit var zoomLabel: TextView
    private lateinit var flashBtn: Button
    private lateinit var timerBtn: Button
    private lateinit var gridBtn: Button
    private lateinit var countdownText: TextView
    private lateinit var evRow: View
    private lateinit var evSeek: SeekBar
    private lateinit var evLabel: TextView
    private lateinit var galleryThumb: ImageView
    private lateinit var sensorManager: SensorManager

    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK

    // AI state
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

    // Pro controls state
    private val flashLabels = arrayOf("⚡ OFF", "⚡ AUTO", "⚡ ON", "🔦 TORCH")
    private var flashIdx = 0
    private val timerSecs = intArrayOf(0, 3, 10)
    private var timerIdx = 0
    private var showGrid = true
    private var evLower = 0
    private var evStep = 1f
    private var countdown: CountDownTimer? = null
    private var lastPhotoUri: Uri? = null
    private var tiltSmoothed = 0f
    private var brightSmoothed = -1f
    private var shake = 0f
    private var pax = 0f
    private var pay = 0f
    private var paz = 0f
    private var lastGrid = FloatArray(0)
    private var lastEvChange = 0L
    private var lastManualEv = 0L

    // AI Shot state
    private var aiBusy = false
    private var aiRegion: RectF? = null   // AI ka hero crop (anchor object ke relative)
    private var aiLabel: String? = null
    private var aiTip: String? = null
    private var aiStart = 0L
    private var virtualAnchor = false     // true = anchor poora frame (tracking nahi)

    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val netExecutor = Executors.newSingleThreadExecutor()

    private val zoomObserver = Observer<ZoomState> { zs ->
        zoomLabel.text = String.format(Locale.US, "%.1fx", zs.zoomRatio)
        zoomSeek.progress = (zs.linearZoom * 100).toInt()
    }

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val ax = e.values[0]
            val ay = e.values[1]
            val az = e.values[2]
            // Hilna (shake) naapo: pichhle reading se farq
            val d = abs(ax - pax) + abs(ay - pay) + abs(az - paz)
            pax = ax
            pay = ay
            paz = az
            shake = shake * 0.8f + d * 0.2f
            if (ay < abs(ax)) return // phone seedha (portrait) nahi hai to ignore
            val tilt = Math.toDegrees(atan2((-ax).toDouble(), ay.toDouble())).toFloat()
            tiltSmoothed = tiltSmoothed * 0.8f + tilt * 0.2f
            overlay.updateTilt(tiltSmoothed)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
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
        flashBtn = findViewById(R.id.flashBtn)
        timerBtn = findViewById(R.id.timerBtn)
        gridBtn = findViewById(R.id.gridBtn)
        countdownText = findViewById(R.id.countdownText)
        evRow = findViewById(R.id.evRow)
        evSeek = findViewById(R.id.evSeek)
        evLabel = findViewById(R.id.evLabel)
        galleryThumb = findViewById(R.id.galleryThumb)
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager

        // Preview ko 3:4 rakho taaki AI box aur preview match karein
        val container = findViewById<FrameLayout>(R.id.container)
        container.post {
            container.layoutParams.height = container.width * 4 / 3
            container.requestLayout()
        }

        modeBtn.setOnClickListener {
            autoMode = !autoMode
            modeBtn.text = if (autoMode) "🤖 AUTO" else "🧭 GUIDE"
            perfectSince = 0L
        }
        findViewById<Button>(R.id.shutterBtn).setOnClickListener { onShutter() }
        findViewById<Button>(R.id.relockBtn).setOnClickListener { startScan() }
        findViewById<Button>(R.id.flipBtn).setOnClickListener {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            startScan()
            startCamera()
        }
        flashBtn.setOnClickListener { cycleFlash() }
        timerBtn.setOnClickListener {
            timerIdx = (timerIdx + 1) % timerSecs.size
            timerBtn.text = if (timerIdx == 0) "⏱ OFF" else "⏱ ${timerSecs[timerIdx]}s"
        }
        gridBtn.setOnClickListener {
            showGrid = !showGrid
            overlay.showGrid = showGrid
            gridBtn.text = if (showGrid) "▦ ON" else "▦ OFF"
        }
        findViewById<View>(R.id.galleryCard).setOnClickListener { openGallery() }
        findViewById<View>(R.id.aiBtn).setOnClickListener { startAiShot() }
        findViewById<View>(R.id.settingsBtn).setOnClickListener { showAiSettings() }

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

        // Exposure (EV) slider
        evSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val idx = progress + evLower
                updateEvLabel(idx)
                if (fromUser) {
                    camera?.cameraControl?.setExposureCompensationIndex(idx)
                    lastManualEv = SystemClock.elapsedRealtime()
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
        loadLastPhoto()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) startCamera() else permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    override fun onResume() {
        super.onResume()
        val accel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (accel != null) {
            sensorManager.registerListener(sensorListener, accel, SensorManager.SENSOR_DELAY_UI)
        }
    }

    override fun onPause() {
        super.onPause()
        sensorManager.unregisterListener(sensorListener)
        cancelCountdown()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event?.repeatCount == 0) onShutter()
            return true
        }
        return super.onKeyDown(keyCode, event)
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
            setupExposure()
            applyFlash()
        }, ContextCompat.getMainExecutor(this))
    }

    // ---------- Pro controls ----------

    private fun setupExposure() {
        val es = camera?.cameraInfo?.exposureState
        if (es != null && es.isExposureCompensationSupported) {
            val range = es.exposureCompensationRange
            evLower = range.lower
            evStep = es.exposureCompensationStep.toFloat()
            evSeek.max = range.upper - range.lower
            evSeek.progress = es.exposureCompensationIndex - range.lower
            updateEvLabel(es.exposureCompensationIndex)
            evRow.visibility = View.VISIBLE
        } else {
            evRow.visibility = View.GONE
        }
    }

    private fun updateEvLabel(idx: Int) {
        evLabel.text = if (idx == 0) "EV 0"
        else String.format(Locale.US, "EV %+.1f", idx * evStep)
    }

    private fun cycleFlash() {
        if (camera?.cameraInfo?.hasFlashUnit() != true) {
            Toast.makeText(this, "Is camera mein flash nahi hai", Toast.LENGTH_SHORT).show()
            return
        }
        flashIdx = (flashIdx + 1) % flashLabels.size
        applyFlash()
    }

    private fun applyFlash() {
        if (camera?.cameraInfo?.hasFlashUnit() != true) {
            flashIdx = 0
            flashBtn.text = "⚡ N/A"
            return
        }
        imageCapture?.flashMode = when (flashIdx) {
            1 -> ImageCapture.FLASH_MODE_AUTO
            2 -> ImageCapture.FLASH_MODE_ON
            else -> ImageCapture.FLASH_MODE_OFF
        }
        camera?.cameraControl?.enableTorch(flashIdx == 3)
        flashBtn.text = flashLabels[flashIdx]
    }

    private fun onShutter() {
        window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        if (countdown != null) {
            cancelCountdown()
            return
        }
        val sec = timerSecs[timerIdx]
        if (sec == 0) capture() else startCountdown(sec)
    }

    private fun startCountdown(sec: Int) {
        countdownText.visibility = View.VISIBLE
        countdownText.text = sec.toString()
        countdown = object : CountDownTimer(sec * 1000L, 1000L) {
            override fun onTick(msLeft: Long) {
                countdownText.text = ((msLeft + 999) / 1000).toString()
            }

            override fun onFinish() {
                cancelCountdown()
                capture()
            }
        }.start()
    }

    private fun cancelCountdown() {
        countdown?.cancel()
        countdown = null
        countdownText.visibility = View.GONE
    }

    // ---------- Gallery ----------

    private fun loadLastPhoto() {
        ioExecutor.execute {
            try {
                val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                contentResolver.query(
                    collection,
                    arrayOf(MediaStore.Images.Media._ID),
                    "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                    arrayOf("Pictures/AISmartCamera%"),
                    "${MediaStore.Images.Media.DATE_ADDED} DESC"
                )?.use { c ->
                    if (c.moveToFirst()) {
                        val uri = ContentUris.withAppendedId(collection, c.getLong(0))
                        lastPhotoUri = uri
                        showThumb(uri)
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun showThumb(uri: Uri) {
        ioExecutor.execute {
            try {
                val bmp = contentResolver.loadThumbnail(uri, Size(240, 240), null)
                runOnUiThread { galleryThumb.setImageBitmap(bmp) }
            } catch (_: Exception) {
            }
        }
    }

    private fun openGallery() {
        val uri = lastPhotoUri
        if (uri == null) {
            Toast.makeText(this, "Abhi koi photo nahi hai", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "image/jpeg")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Photo kholne wala app nahi mila", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------- Subject lock logic ----------

    private fun startScan() {
        phase = Phase.SCANNING
        locked = null
        scanStart = 0L
        perfectSince = 0L
        aiRegion = null
        aiLabel = null
        aiTip = null
        virtualAnchor = false
    }

    /** Har analysed frame par chalta hai (main thread). */
    private fun onCandidates(cands: List<Subject>, grid: FloatArray) {
        lastCandidates = cands
        lastGrid = grid
        val brightness = SceneCheck.meanLuma(grid)
        brightSmoothed = if (brightSmoothed < 0f) brightness
        else brightSmoothed * 0.85f + brightness * 0.15f
        overlay.mirror = lensFacing == CameraSelector.LENS_FACING_FRONT
        if (aiBusy) return // AI jawab de raha hai, tab tak frame na badlo
        val now = SystemClock.elapsedRealtime()
        if (phase == Phase.SCANNING) scanFrame(cands, now) else lockedFrame(cands, now)
    }

    private fun scanFrame(cands: List<Subject>, now: Long) {
        if (scanStart == 0L) scanStart = now
        val best = cands.maxByOrNull { score(it) }
        val remaining = SCAN_MS - (now - scanStart)
        overlay.update(best, cands.filter { it !== best }, OverlayState.SCANNING)
        overlay.updateTarget(null)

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

        var visible = false
        if (virtualAnchor) {
            visible = true
            if (now - aiStart > AI_STATIC_MS) {
                startScan()
                hintText.text = "AI frame purana ho gaya — ✨ dobara dabao"
                overlay.update(null, cands, OverlayState.SCANNING)
                overlay.updateTarget(null)
                return
            }
        } else {
            val match = cands.maxByOrNull { iou(it.box, cur.box) }
                ?.takeIf { iou(it.box, cur.box) > 0.2f }
            if (match != null) {
                val eye = if (cur.eyeY >= 0f && match.eyeY >= 0f)
                    cur.eyeY + (match.eyeY - cur.eyeY) * 0.4f else match.eyeY
                locked = match.copy(box = smooth(cur.box, match.box), eyeY = eye)
                lastSeenLocked = now
                visible = true
            } else if (now - lastSeenLocked > LOST_MS) {
                startScan()
                hintText.text = "Subject kho gaya, dobara dhoondh raha hoon…"
                overlay.update(null, cands, OverlayState.SCANNING)
                overlay.updateTarget(null)
                return
            }
        }

        val anchor = locked ?: return
        val region = aiRegion
        val subject = if (region != null) regionSubject(anchor, region) else anchor
        val ctx = FrameContext(
            tiltSmoothed,
            shake < 0.6f,
            if (brightSmoothed < 0f) 128f else brightSmoothed
        )
        val scene = SceneCheck.check(lastGrid, subject, cands, region != null)
        val advice = FrameAdvisor.advise(subject, ctx, region != null, scene)
        val perfect = visible && advice.verdict == Verdict.PERFECT

        overlay.update(subject, emptyList(), if (perfect) OverlayState.PERFECT else OverlayState.ADJUSTING)
        overlay.updateTarget(if (perfect) null else advice.target)

        hintText.text = if (region != null) {
            val head = "✨ ${aiLabel ?: "AI shot"}"
            val tip = aiTip
            if (perfect) "$head · Ready ✅\n${if (!tip.isNullOrBlank()) tip else advice.message}"
            else "$head · ${advice.score}%\n${advice.message}"
        } else {
            val prefix = if (autoMode) "🔒🤖 " else "🔒🧭 "
            prefix + (if (perfect) advice.message else "${advice.score}% · ${advice.message}")
        }

        focusOn(subject, false)
        if (autoMode) {
            if (visible) autoZoom(advice.zoomDelta)
            autoExposure(scene.evSuggest)
            autoCapture(perfect)
        }
    }

    /** Subject par tap = lock. Khali jagah par tap = wahan focus. */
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
            val p = previewView.meteringPointFactory.createPoint(x, y)
            camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(p).build())
            Toast.makeText(this, "📍 Focus yahan", Toast.LENGTH_SHORT).show()
            return
        }
        aiRegion = null
        virtualAnchor = false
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

    // ---------- AI Shot (cloud AI se best frame) ----------

    private fun startAiShot() {
        if (aiBusy) return
        if (!AiScene.hasKey(this)) {
            Toast.makeText(this, "Pehle AI key daalo", Toast.LENGTH_LONG).show()
            showAiSettings()
            return
        }
        val bmp = previewView.bitmap
        if (bmp == null) {
            Toast.makeText(this, "Camera abhi ready nahi hai", Toast.LENGTH_SHORT).show()
            return
        }
        aiBusy = true
        hintText.text = "✨ AI shot dhoondh raha hai…\n(phone ko sthir rakho)"
        overlay.updateTarget(null)
        netExecutor.execute {
            try {
                val shot = AiScene.analyze(this, AiScene.encode(bmp))
                runOnUiThread { applyAiShot(shot) }
            } catch (e: Exception) {
                runOnUiThread {
                    aiBusy = false
                    val msg = "AI error: ${e.message?.take(200)}"
                    hintText.text = msg
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun applyAiShot(shot: AiShot) {
        aiBusy = false
        val now = SystemClock.elapsedRealtime()
        // Front camera ka preview mirrored hota hai, analysis nahi
        val ai = if (lensFacing == CameraSelector.LENS_FACING_FRONT)
            RectF(1f - shot.box.right, shot.box.top, 1f - shot.box.left, shot.box.bottom)
        else RectF(shot.box)
        val aiArea = max(ai.width() * ai.height(), 0.0001f)

        // AI ke crop ko jis detected object ke andar hai use "anchor" banao (tracking ke liye)
        var anchor: Subject? = null
        for (c in lastCandidates) {
            val iw = min(c.box.right, ai.right) - max(c.box.left, ai.left)
            val ih = min(c.box.bottom, ai.bottom) - max(c.box.top, ai.top)
            if (iw <= 0f || ih <= 0f) continue
            val cover = (iw * ih) / aiArea
            val best = anchor
            if (cover > 0.6f && (best == null ||
                        c.box.width() * c.box.height() < best.box.width() * best.box.height())
            ) anchor = c
        }

        val found = anchor
        if (found != null) {
            val aw = max(found.box.width(), 0.01f)
            val ah = max(found.box.height(), 0.01f)
            virtualAnchor = false
            aiRegion = RectF(
                (ai.left - found.box.left) / aw,
                (ai.top - found.box.top) / ah,
                (ai.right - found.box.left) / aw,
                (ai.bottom - found.box.top) / ah
            )
            lockOn(found, now)
        } else {
            virtualAnchor = true
            aiRegion = RectF(ai)
            lockOn(Subject(RectF(0f, 0f, 1f, 1f), "Frame"), now)
        }
        aiLabel = shot.label
        aiTip = shot.tip
        aiStart = now
    }

    /** Anchor object ke andar AI ka hero crop (current frame mein). */
    private fun regionSubject(anchor: Subject, rel: RectF): Subject {
        val aw = anchor.box.width()
        val ah = anchor.box.height()
        val box = RectF(
            (anchor.box.left + rel.left * aw).coerceIn(0f, 1f),
            (anchor.box.top + rel.top * ah).coerceIn(0f, 1f),
            (anchor.box.left + rel.right * aw).coerceIn(0f, 1f),
            (anchor.box.top + rel.bottom * ah).coerceIn(0f, 1f)
        )
        if (box.width() < 0.02f || box.height() < 0.02f) return anchor
        return Subject(box, aiLabel ?: "AI shot")
    }

    private fun showAiSettings() {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, 0)
        }

        val group = RadioGroup(this)
        val rbGemini = RadioButton(this).apply {
            text = "Google Gemini (free key milti hai)"
            id = View.generateViewId()
        }
        val rbClaude = RadioButton(this).apply {
            text = "Anthropic Claude (paid)"
            id = View.generateViewId()
        }
        group.addView(rbGemini)
        group.addView(rbClaude)
        if (AiScene.provider(this) == AiScene.PROVIDER_CLAUDE) rbClaude.isChecked = true
        else rbGemini.isChecked = true

        val keyBox = EditText(this).apply {
            hint = "API key yahan paste karo"
            setText(AiScene.apiKey(this@MainActivity))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val modelBox = EditText(this).apply {
            hint = "Model naam"
            setText(AiScene.model(this@MainActivity))
            inputType = InputType.TYPE_CLASS_TEXT
        }
        group.setOnCheckedChangeListener { _, checkedId ->
            val cur = modelBox.text.toString().trim()
            if (cur.isEmpty() || cur == AiScene.DEFAULT_GEMINI_MODEL || cur == AiScene.DEFAULT_CLAUDE_MODEL) {
                modelBox.setText(
                    if (checkedId == rbClaude.id) AiScene.DEFAULT_CLAUDE_MODEL
                    else AiScene.DEFAULT_GEMINI_MODEL
                )
            }
        }
        root.addView(group)
        root.addView(keyBox)
        root.addView(modelBox)

        AlertDialog.Builder(this)
            .setTitle("✨ AI Shot settings")
            .setView(root)
            .setPositiveButton("Save") { _, _ ->
                val p = if (rbClaude.isChecked) AiScene.PROVIDER_CLAUDE else AiScene.PROVIDER_GEMINI
                AiScene.save(this, p, keyBox.text.toString(), modelBox.text.toString())
                Toast.makeText(this, "Save ho gaya ✅", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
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

    /** Subject andhera ya zyada chamakdar ho to EV khud badlo (sirf AUTO mode, manual ke baad ruk jata hai). */
    private fun autoExposure(suggest: Int) {
        if (suggest == 0) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastEvChange < 1200 || now - lastManualEv < 6000) return
        val es = camera?.cameraInfo?.exposureState ?: return
        if (!es.isExposureCompensationSupported) return
        val cur = es.exposureCompensationIndex
        val range = es.exposureCompensationRange
        val delta = max(1, (0.5f / evStep).toInt()) * suggest
        val maxIdx = min(range.upper, (2f / evStep).toInt())
        val next = (cur + delta).coerceIn(range.lower, maxIdx)
        if (next == cur) return
        lastEvChange = now
        camera?.cameraControl?.setExposureCompensationIndex(next)
        evSeek.progress = next - evLower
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
            capture()
        }
    }

    private fun capture() {
        val c = imageCapture ?: return
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "AI_${System.currentTimeMillis()}")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/AISmartCamera")
        }
        val options = ImageCapture.OutputFileOptions.Builder(
            contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
        ).build()

        c.takePicture(
            options,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    Toast.makeText(this@MainActivity, "Photo save ho gayi ✅", Toast.LENGTH_SHORT).show()
                    output.savedUri?.let {
                        lastPhotoUri = it
                        showThumb(it)
                    }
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
        ioExecutor.shutdown()
        netExecutor.shutdown()
    }
}
