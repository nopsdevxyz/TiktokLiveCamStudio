package com.olnstudio.kameralive

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.ZoomState
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var panel: View
    private lateinit var flash: View
    private lateinit var songTitle: TextView
    private lateinit var btnPlay: ImageView
    private lateinit var shutterInner: View
    private lateinit var zoomSeek: SeekBar
    private lateinit var expSeek: SeekBar
    private lateinit var alphaSeek: SeekBar
    private lateinit var zoomVal: TextView
    private lateinit var expVal: TextView
    private lateinit var uiVal: TextView
    private lateinit var segRes: Segment
    private lateinit var segFps: Segment
    private lateinit var segStab: Segment

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var expLower = 0
    private var expStep = 0.1f

    // Pengaturan kamera (bawaan: 1080p, 30 fps, stabilizer mati)
    private val resSizes = listOf(Size(1280, 720), Size(1920, 1080), Size(3840, 2160))
    private val fpsValues = listOf(30, 60)
    private var resIndex = 1
    private var fpsIndex = 0
    private var stabIndex = 0
    private var fellBack = false

    private var zoomLive: LiveData<ZoomState>? = null
    private var stateLive: LiveData<CameraState>? = null
    private val zoomObserver = Observer<ZoomState> { z ->
        zoomVal.text = String.format(Locale.US, "%.1f×", z.zoomRatio)
    }
    private val stateObserver = Observer<CameraState> { st ->
        if (st.error != null && !fellBack) {
            fellBack = true
            toast("Pengaturan tidak didukung kamera ini, kembali ke bawaan")
            resIndex = 1
            fpsIndex = 0
            stabIndex = 0
            segRes.select(1, true)
            segFps.select(0, true)
            segStab.select(0, true)
            bindCamera()
        }
    }

    private var panelShown = true
    private var uiAlpha = 1f

    private val playlist = mutableListOf<Uri>()
    private var index = 0
    private var player: MediaPlayer? = null

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera() else toast("Izin kamera diperlukan")
        }

    private val pickAudio =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) {
                uris.forEach {
                    try {
                        contentResolver.takePersistableUriPermission(
                            it, Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    } catch (e: Exception) {
                        // abaikan
                    }
                }
                val wasEmpty = playlist.isEmpty()
                playlist.addAll(uris)
                if (wasEmpty) {
                    index = 0
                    playCurrent()
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
                WindowCompat.setDecorFitsSystemWindows(window, false)
        val wlp = window.attributes
        wlp.layoutInDisplayCutoutMode =
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        window.attributes = wlp

        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        previewView = findViewById(R.id.previewView)
        panel = findViewById(R.id.panel)
        flash = findViewById(R.id.flash)
        songTitle = findViewById(R.id.songTitle)
        btnPlay = findViewById(R.id.btnPlay)
        shutterInner = findViewById(R.id.shutterInner)
        zoomSeek = findViewById(R.id.zoomSeek)
        expSeek = findViewById(R.id.expSeek)
        alphaSeek = findViewById(R.id.alphaSeek)
        zoomVal = findViewById(R.id.zoomVal)
        expVal = findViewById(R.id.expVal)
        uiVal = findViewById(R.id.uiVal)

        styleViews()

        segRes = Segment(findViewById(R.id.segRes), listOf("720p", "1080p", "4K"), resIndex) { i ->
            val old = resIndex
            resIndex = i
            onSettingChanged {
                resIndex = old
                segRes.select(old, true)
            }
        }
        segFps = Segment(findViewById(R.id.segFps), listOf("30", "60"), fpsIndex) { i ->
            val old = fpsIndex
            fpsIndex = i
            onSettingChanged {
                fpsIndex = old
                segFps.select(old, true)
            }
        }
        segStab = Segment(
            findViewById(R.id.segStab), listOf("Mati", "Optik", "Elektronik"), stabIndex
        ) { i ->
            val old = stabIndex
            stabIndex = i
            onSettingChanged {
                stabIndex = old
                segStab.select(old, true)
            }
        }

        // Ketuk layar kamera untuk menyembunyikan / menampilkan UI
        previewView.setOnClickListener { if (panelShown) hidePanel() else showPanel() }
        findViewById<View>(R.id.btnHide).setOnClickListener { hidePanel() }

        findViewById<View>(R.id.btnSwitch).setOnClickListener { v ->
            v.animate().rotationBy(180f).setDuration(450)
                .setInterpolator(OvershootInterpolator(1.2f)).start()
            val old = lensFacing
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            if (!bindCamera()) {
                lensFacing = old
                bindCamera()
            }
        }
        findViewById<View>(R.id.btnShutter).setOnClickListener {
            shutterFx()
            takePhoto()
        }
        findViewById<View>(R.id.btnPick).setOnClickListener { pickAudio.launch(arrayOf("audio/*")) }
        findViewById<View>(R.id.btnPrev).setOnClickListener { prev() }
        findViewById<View>(R.id.btnNext).setOnClickListener { next() }
        btnPlay.setOnClickListener { togglePlay() }

        zoomSeek.onChange { p -> camera?.cameraControl?.setLinearZoom(p / 100f) }
        expSeek.onChange { p ->
            camera?.cameraControl?.setExposureCompensationIndex(p + expLower)
            val ev = (p + expLower) * expStep
            expVal.text = String.format(Locale.US, "%+.1f", ev)
        }
        alphaSeek.onChange { p ->
            uiAlpha = max(p, 15) / 100f
            uiVal.text = "$p%"
            if (panelShown) panel.alpha = uiAlpha
        }

        // Animasi masuk panel
        panel.alpha = 0f
        panel.translationY = dp(60).toFloat()
        panel.post { showPanel() }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // ---------- Tampilan ----------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun dpf(v: Float): Float = v * resources.displayMetrics.density

    private fun rounded(color: Int, radiusDp: Float): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dpf(radiusDp)
        }

    private fun oval(color: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }

    private fun styleViews() {
        panel.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.argb(70, 255, 255, 255), Color.argb(45, 0, 0, 0))
        ).apply {
            cornerRadius = dpf(30f)
            setStroke(dp(1), Color.argb(80, 255, 255, 255))
        }
        findViewById<View>(R.id.musicPill).background = rounded(Color.argb(36, 255, 255, 255), 20f)
        findViewById<View>(R.id.btnSwitch).background = oval(Color.argb(41, 255, 255, 255))
        findViewById<View>(R.id.btnHide).background = oval(Color.argb(41, 255, 255, 255))
        findViewById<View>(R.id.btnShutter).background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.TRANSPARENT)
            setStroke(dp(4), Color.WHITE)
        }
        shutterInner.background = oval(Color.WHITE)

        listOf(
            R.id.btnPrev, R.id.btnPlay, R.id.btnNext, R.id.btnPick,
            R.id.btnSwitch, R.id.btnShutter, R.id.btnHide
        ).forEach { pressable(findViewById(it)) }
    }

    // Efek tekan: mengecil lalu memantul kembali
    private fun pressable(v: View) {
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN ->
                    view.animate().scaleX(0.86f).scaleY(0.86f).setDuration(100)
                        .setInterpolator(DecelerateInterpolator()).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    view.animate().scaleX(1f).scaleY(1f).setDuration(350)
                        .setInterpolator(OvershootInterpolator(2.5f)).start()
            }
            false
        }
    }

    private fun hidePanel() {
        panelShown = false
        panel.animate().alpha(0f).translationY(dp(40).toFloat()).setDuration(250)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction { if (!panelShown) panel.visibility = View.INVISIBLE }
            .start()
    }

    private fun showPanel() {
        panelShown = true
        panel.visibility = View.VISIBLE
        panel.animate().alpha(uiAlpha).translationY(0f).setDuration(500)
            .setInterpolator(OvershootInterpolator(1.1f)).start()
    }

    private fun shutterFx() {
        flash.animate().cancel()
        flash.alpha = 0.8f
        flash.animate().alpha(0f).setDuration(260).start()
        shutterInner.animate().scaleX(0.75f).scaleY(0.75f).setDuration(80).withEndAction {
            shutterInner.animate().scaleX(1f).scaleY(1f).setDuration(350)
                .setInterpolator(OvershootInterpolator(2f)).start()
        }.start()
    }

    private fun SeekBar.onChange(block: (Int) -> Unit) {
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) block(progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
    }

    // Kontrol pilihan (segmented) dengan pil kaca yang bergeser
    private inner class Segment(
        private val box: FrameLayout,
        labels: List<String>,
        selected: Int,
        private val onSelect: (Int) -> Unit
    ) {
        private val indicator = View(this@MainActivity)
        private val row = LinearLayout(this@MainActivity)
        private val tabs = ArrayList<TextView>()
        private var current = selected

        init {
            box.background = rounded(Color.argb(36, 255, 255, 255), 14f)
            box.setPadding(dp(2), dp(2), dp(2), dp(2))
            indicator.background = rounded(Color.argb(87, 255, 255, 255), 12f)
                        box.addView(indicator, FrameLayout.LayoutParams(0, 0))
            row.orientation = LinearLayout.HORIZONTAL
            box.addView(
                row,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            labels.forEachIndexed { i, text ->
                val tv = TextView(this@MainActivity)
                tv.text = text
                tv.setTextColor(Color.WHITE)
                tv.textSize = 12f
                tv.gravity = Gravity.CENTER
                tv.setPadding(0, dp(6), 0, dp(6))
                tv.setOnClickListener {
                    if (i != current) {
                        select(i, true)
                        onSelect(i)
                    }
                }
                pressable(tv)
                row.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                tabs.add(tv)
            }
            row.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> place(false) }
            select(selected, false)
        }

        fun select(i: Int, animate: Boolean) {
            current = i
            tabs.forEachIndexed { k, t -> t.alpha = if (k == i) 1f else 0.8f }
            place(animate)
        }

        private fun place(animate: Boolean) {
            val tab = tabs.getOrNull(current) ?: return
            if (tab.width == 0) return
            val lp = indicator.layoutParams
                        if (lp.width != tab.width || lp.height != tab.height) {
                lp.width = tab.width
                lp.height = tab.height
                indicator.layoutParams = lp
            }
            val x = tab.left.toFloat()
            indicator.animate().cancel()
            if (animate) {
                indicator.animate().translationX(x).setDuration(380)
                    .setInterpolator(OvershootInterpolator(1.1f)).start()
            } else {
                indicator.translationX = x
            }
        }
    }

    // ---------- Kamera ----------

    private fun onSettingChanged(revert: () -> Unit) {
        fellBack = false
        if (!bindCamera()) {
            revert()
            bindCamera()
        }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            cameraProvider = future.get()
            bindCamera()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun camera2Info(selector: CameraSelector): Camera2CameraInfo? {
        return try {
            val provider = cameraProvider ?: return null
            val info = selector.filter(provider.availableCameraInfos).firstOrNull() ?: return null
            Camera2CameraInfo.from(info)
        } catch (e: Exception) {
            null
        }
    }

    private fun applyCameraOptions(pb: Preview.Builder, selector: CameraSelector) {
        val ext = Camera2Interop.Extender<Preview>(pb)
        val info = camera2Info(selector)

        // FPS
        val fps = fpsValues[fpsIndex]
        val ranges = info?.getCameraCharacteristic(
            CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES
        )
        val range = ranges?.filter { it.upper == fps }?.maxByOrNull { it.lower }
        if (range != null) {
            ext.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range)
        } else if (fps > 30) {
            toast("$fps fps tidak didukung kamera ini")
            fpsIndex = 0
            segFps.select(0, true)
        }

        // Stabilizer
        if (stabIndex == 1) {
            val modes = info?.getCameraCharacteristic(
                CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION
            )
            if (modes != null && modes.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)) {
                ext.setCaptureRequestOption(
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                )
            } else {
                toast("Stabilizer optik tidak didukung kamera ini")
                stabIndex = 0
                segStab.select(0, true)
            }
        } else if (stabIndex == 2) {
            val modes = info?.getCameraCharacteristic(
                CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES
            )
            val mode: Int? = when {
                Build.VERSION.SDK_INT >= 33 && modes != null &&
                    modes.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION) ->
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION
                modes != null &&
                    modes.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON) ->
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
                else -> null
            }
            if (mode != null) {
                ext.setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, mode)
            } else {
                toast("Stabilizer elektronik tidak didukung kamera ini")
                stabIndex = 0
                segStab.select(0, true)
            }
        }
    }

    private fun detachObservers() {
        zoomLive?.removeObserver(zoomObserver)
        stateLive?.removeObserver(stateObserver)
        zoomLive = null
        stateLive = null
    }

    private fun bindCamera(): Boolean {
        val provider = cameraProvider ?: return false
        return try {
            val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
            val resolution = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(
                    ResolutionStrategy(
                        resSizes[resIndex],
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                    )
                )
                .build()
            val pb = Preview.Builder().setResolutionSelector(resolution)
            applyCameraOptions(pb, selector)
            val preview = pb.build()
            preview.setSurfaceProvider(previewView.surfaceProvider)
            val capture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .build()

            detachObservers()
            provider.unbindAll()
            val cam = provider.bindToLifecycle(this, selector, preview, capture)
            camera = cam
            imageCapture = capture

            zoomSeek.progress = 0
            zoomLive = cam.cameraInfo.zoomState
            zoomLive?.observe(this, zoomObserver)
            stateLive = cam.cameraInfo.cameraState
            stateLive?.observe(this, stateObserver)

            val st = cam.cameraInfo.exposureState
            if (st.isExposureCompensationSupported) {
                val r = st.exposureCompensationRange
                expLower = r.lower
                expStep = st.exposureCompensationStep.toFloat()
                expSeek.isEnabled = true
                expSeek.max = r.upper - r.lower
                expSeek.progress = -r.lower
            } else {
                expSeek.isEnabled = false
            }
            expVal.text = "0.0"
            true
        } catch (e: Exception) {
            toast("Kamera gagal dibuka: ${e.message}")
            false
        }
    }

    private fun takePhoto() {
        val capture = imageCapture ?: return
        val name = "KameraLive_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/KameraLive")
        }
        val options = ImageCapture.OutputFileOptions.Builder(
            contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
        ).build()
        capture.takePicture(
            options,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    toast("Foto tersimpan di Pictures/KameraLive")
                }

                override fun onError(exception: ImageCaptureException) {
                    toast("Gagal menyimpan foto: ${exception.message}")
                }
            }
        )
    }

    // ---------- Musik ----------

    private fun setPlayIcon(playing: Boolean) {
        btnPlay.animate().scaleX(0.3f).scaleY(0.3f).alpha(0f).setDuration(100).withEndAction {
            btnPlay.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
            btnPlay.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(320)
                .setInterpolator(OvershootInterpolator(2f)).start()
        }.start()
    }

    private fun playCurrent() {
        player?.release()
        player = null
        if (playlist.isEmpty()) return
        val uri = playlist[index]
        songTitle.text = displayName(uri)
        try {
            val mp = MediaPlayer()
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            mp.setDataSource(this, uri)
            mp.setOnCompletionListener { next() }
            mp.setOnPreparedListener {
                it.start()
                setPlayIcon(true)
            }
            mp.prepareAsync()
            player = mp
        } catch (e: Exception) {
            toast("Gagal memutar lagu: ${e.message}")
        }
    }

    private fun next() {
        if (playlist.isEmpty()) return
        index = (index + 1) % playlist.size
        playCurrent()
    }

    private fun prev() {
        if (playlist.isEmpty()) return
        index = (index - 1 + playlist.size) % playlist.size
        playCurrent()
    }

    private fun togglePlay() {
        val p = player
        if (p == null) {
            if (playlist.isNotEmpty()) playCurrent()
            else pickAudio.launch(arrayOf("audio/*"))
            return
        }
        if (p.isPlaying) {
            p.pause()
            setPlayIcon(false)
        } else {
            p.start()
            setPlayIcon(true)
        }
    }

    private fun displayName(uri: Uri): String {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (i >= 0 && c.moveToFirst()) return c.getString(i)
        }
        return "Lagu"
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        player?.release()
        player = null
        super.onDestroy()
    }
}
