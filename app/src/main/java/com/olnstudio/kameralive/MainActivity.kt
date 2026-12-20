package com.olnstudio.kameralive

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var panel: View
    private lateinit var songTitle: TextView
    private lateinit var btnPlay: Button
    private lateinit var zoomSeek: SeekBar
    private lateinit var expSeek: SeekBar
    private lateinit var alphaSeek: SeekBar

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var expLower = 0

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
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        previewView = findViewById(R.id.previewView)
        panel = findViewById(R.id.panel)
        songTitle = findViewById(R.id.songTitle)
        btnPlay = findViewById(R.id.btnPlay)
        zoomSeek = findViewById(R.id.zoomSeek)
        expSeek = findViewById(R.id.expSeek)
        alphaSeek = findViewById(R.id.alphaSeek)

        // Ketuk layar kamera untuk menyembunyikan / menampilkan semua UI
        previewView.setOnClickListener {
            panel.visibility = if (panel.visibility == View.VISIBLE) View.INVISIBLE else View.VISIBLE
        }

        findViewById<Button>(R.id.btnSwitch).setOnClickListener {
            val old = lensFacing
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            if (!bindCamera()) {
                lensFacing = old
                bindCamera()
            }
        }
        findViewById<Button>(R.id.btnPhoto).setOnClickListener { takePhoto() }
        findViewById<Button>(R.id.btnPick).setOnClickListener { pickAudio.launch(arrayOf("audio/*")) }
        findViewById<Button>(R.id.btnPrev).setOnClickListener { prev() }
        findViewById<Button>(R.id.btnNext).setOnClickListener { next() }
        btnPlay.setOnClickListener { togglePlay() }

        zoomSeek.onChange { p -> camera?.cameraControl?.setLinearZoom(p / 100f) }
        expSeek.onChange { p -> camera?.cameraControl?.setExposureCompensationIndex(p + expLower) }
        alphaSeek.onChange { p -> panel.alpha = max(p, 15) / 100f }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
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

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            cameraProvider = future.get()
            bindCamera()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCamera(): Boolean {
        val provider = cameraProvider ?: return false
        return try {
            val preview = Preview.Builder().build()
            preview.setSurfaceProvider(previewView.surfaceProvider)
            val capture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .build()
            val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
            provider.unbindAll()
            val cam = provider.bindToLifecycle(this, selector, preview, capture)
            camera = cam
            imageCapture = capture

            zoomSeek.progress = 0
            val st = cam.cameraInfo.exposureState
            if (st.isExposureCompensationSupported) {
                val r = st.exposureCompensationRange
                expLower = r.lower
                expSeek.isEnabled = true
                expSeek.max = r.upper - r.lower
                expSeek.progress = -r.lower
            } else {
                expSeek.isEnabled = false
            }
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
                btnPlay.text = "⏸"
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
            btnPlay.text = "▶"
        } else {
            p.start()
            btnPlay.text = "⏸"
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
