package dev.phonemirror.app

import android.content.ContentValues
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

class MirrorActivity : AppCompatActivity(), MirrorSession.Callback {
    private lateinit var textureView: TextureView
    private lateinit var statusView: TextView
    private lateinit var screenButton: Button

    private var session: MirrorSession? = null
    private var outputSurface: Surface? = null

    private var videoWidth = 0
    private var videoHeight = 0

    // Current letterbox transform, used to map touches back to video pixels.
    private var videoScale = 0f
    private var videoDx = 0f
    private var videoDy = 0f

    /** Pointer ids (from MotionEvent) currently injected into Phone A. */
    private val activePointers = mutableSetOf<Int>()

    private var screenOff = false
    private var viewMode = AppPrefs.VIEW_AUTO

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_mirror)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        textureView = findViewById(R.id.textureView)
        statusView = findViewById(R.id.mirrorStatus)
        screenButton = findViewById(R.id.screenButton)
        findViewById<Button>(R.id.closeButton).setOnClickListener { finish() }
        findViewById<Button>(R.id.backButton).setOnClickListener { sendKey(ControlProtocol.KEYCODE_BACK) }
        findViewById<Button>(R.id.homeButton).setOnClickListener { sendKey(ControlProtocol.KEYCODE_HOME) }
        findViewById<Button>(R.id.recentsButton).setOnClickListener { sendKey(ControlProtocol.KEYCODE_APP_SWITCH) }
        findViewById<Button>(R.id.rotateButton).setOnClickListener { session?.sendRotate() }
        findViewById<Button>(R.id.powerButton).setOnClickListener { sendKey(ControlProtocol.KEYCODE_POWER) }
        findViewById<Button>(R.id.shotButton).setOnClickListener { captureScreenshot() }
        findViewById<Button>(R.id.viewButton).setOnClickListener { showViewModeDialog() }
        screenButton.setOnClickListener {
            session?.setScreenOff(!screenOff)
        }
        textureView.setOnTouchListener { _, event -> handleTouch(event) }

        viewMode = AppPrefs.viewMode(this)
        applyViewMode(viewMode, showToast = false)

        val host = intent.getStringExtra(MirrorSession.EXTRA_HOST)
        val port = intent.getIntExtra(MirrorSession.EXTRA_PORT, -1)
        if (host.isNullOrBlank() || port !in 1..65535) {
            Toast.makeText(this, "Missing connection details.", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        val videoSettings = AppPrefs.videoSettings(this)

        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                session?.stop()
                activePointers.clear()
                screenOff = false
                screenButton.setText(R.string.screen_off)
                outputSurface?.release()
                outputSurface = Surface(st)
                session = MirrorSession(
                    applicationContext,
                    host,
                    port,
                    st,
                    outputSurface!!,
                    this@MirrorActivity,
                    videoSettings.maxSize,
                    videoSettings.maxFps,
                    videoSettings.bitRate
                ).also { it.start() }
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                updateTransform()
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                session?.stop()
                session = null
                activePointers.clear()
                outputSurface?.release()
                outputSurface = null
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }
    }

    override fun onStatus(message: String) {
        runOnUiThread {
            statusView.text = message
        }
    }

    override fun onVideoSize(width: Int, height: Int) {
        runOnUiThread {
            videoWidth = width
            videoHeight = height
            applyMatchOrientation()
            updateTransform()
        }
    }

    override fun onScreenOffChanged(off: Boolean) {
        runOnUiThread {
            screenOff = off
            screenButton.setText(if (off) R.string.screen_on else R.string.screen_off)
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        textureView.post { updateTransform() }
    }

    private fun updateTransform() {
        val viewWidth = textureView.width.toFloat()
        val viewHeight = textureView.height.toFloat()
        if (videoWidth <= 0 || videoHeight <= 0 || viewWidth <= 0f || viewHeight <= 0f) {
            videoScale = 0f
            return
        }

        val scale = min(viewWidth / videoWidth, viewHeight / videoHeight)
        val dx = (viewWidth - videoWidth * scale) / 2f
        val dy = (viewHeight - videoHeight * scale) / 2f

        videoScale = scale
        videoDx = dx
        videoDy = dy

        val matrix = Matrix()
        matrix.setScale(scale, scale)
        matrix.postTranslate(dx, dy)
        textureView.setTransform(matrix)
    }

    private fun sendKey(keycode: Int) {
        session?.sendKey(keycode)
    }

    // ---- View mode / orientation ----

    private fun showViewModeDialog() {
        val labels = arrayOf(
            getString(R.string.view_auto),
            getString(R.string.view_landscape),
            getString(R.string.view_match)
        )
        val checked = when (viewMode) {
            AppPrefs.VIEW_LANDSCAPE -> 1
            AppPrefs.VIEW_MATCH -> 2
            else -> 0
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.view_mode_title)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                dialog.dismiss()
                applyViewMode(
                    when (which) {
                        1 -> AppPrefs.VIEW_LANDSCAPE
                        2 -> AppPrefs.VIEW_MATCH
                        else -> AppPrefs.VIEW_AUTO
                    },
                    showToast = true
                )
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun applyViewMode(mode: String, showToast: Boolean) {
        viewMode = mode
        AppPrefs.setViewMode(this, mode)
        when (mode) {
            AppPrefs.VIEW_LANDSCAPE ->
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

            AppPrefs.VIEW_MATCH -> applyMatchOrientation()
            else ->
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        textureView.post { updateTransform() }
        if (showToast) {
            val label = when (mode) {
                AppPrefs.VIEW_LANDSCAPE -> getString(R.string.view_landscape)
                AppPrefs.VIEW_MATCH -> getString(R.string.view_match)
                else -> getString(R.string.view_auto)
            }
            Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
        }
    }

    /** When enabled, rotate Phone B to match Phone A's video orientation. */
    private fun applyMatchOrientation() {
        if (viewMode != AppPrefs.VIEW_MATCH || videoWidth <= 0 || videoHeight <= 0) return
        val target = if (videoWidth > videoHeight) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else if (videoHeight > videoWidth) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        } else {
            return
        }
        if (requestedOrientation != target) {
            requestedOrientation = target
        }
    }

    // ---- Screenshot ----

    private fun captureScreenshot() {
        val width = videoWidth
        val height = videoHeight
        if (width <= 0 || height <= 0) {
            Toast.makeText(this, R.string.screenshot_not_ready, Toast.LENGTH_SHORT).show()
            return
        }
        val bitmap = textureView.getBitmap(width, height)
        if (bitmap == null) {
            Toast.makeText(this, R.string.screenshot_not_ready, Toast.LENGTH_SHORT).show()
            return
        }

        Toast.makeText(this, R.string.screenshot_saving, Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            try {
                val location = withContext(Dispatchers.IO) { saveScreenshot(bitmap) }
                Toast.makeText(
                    this@MirrorActivity,
                    getString(R.string.screenshot_saved, location),
                    Toast.LENGTH_LONG
                ).show()
            } catch (t: Throwable) {
                Toast.makeText(
                    this@MirrorActivity,
                    getString(R.string.screenshot_failed, t.message ?: t.javaClass.simpleName),
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                bitmap.recycle()
            }
        }
    }

    private fun saveScreenshot(bitmap: Bitmap): String {
        val name = "phonemirror_" +
            SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".png"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_PICTURES + "/PhoneMirror"
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                values
            ) ?: throw IOException("Could not create the image entry.")

            try {
                contentResolver.openOutputStream(uri)?.use { output ->
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                        throw IOException("PNG encoding failed.")
                    }
                } ?: throw IOException("Could not open the image file.")

                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                contentResolver.update(uri, values, null, null)
            } catch (t: Throwable) {
                runCatching { contentResolver.delete(uri, null, null) }
                throw t
            }
            return "Pictures/PhoneMirror/$name"
        }

        val base = getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: filesDir
        val directory = File(base, "PhoneMirror").apply { mkdirs() }
        val file = File(directory, name)
        FileOutputStream(file).use { output ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                throw IOException("PNG encoding failed.")
            }
        }
        return file.absolutePath
    }

    // ---- Touch ----

    /**
     * Injects touches into Phone A. Coordinates are converted from the
     * letterboxed view back to the video pixel space the server expects.
     */
    private fun handleTouch(event: MotionEvent): Boolean {
        val session = session ?: return false
        if (videoWidth <= 0 || videoHeight <= 0 || videoScale <= 0f) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                val id = event.getPointerId(index)
                if (isInsideVideo(event.getX(index), event.getY(index))) {
                    activePointers.add(id)
                    sendTouch(session, ControlProtocol.ACTION_DOWN, id, event.getX(index), event.getY(index))
                }
            }

            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    val id = event.getPointerId(i)
                    if (id in activePointers) {
                        sendTouch(session, ControlProtocol.ACTION_MOVE, id, event.getX(i), event.getY(i))
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val index = event.actionIndex
                val id = event.getPointerId(index)
                if (activePointers.remove(id)) {
                    sendTouch(session, ControlProtocol.ACTION_UP, id, event.getX(index), event.getY(index))
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                for (i in 0 until event.pointerCount) {
                    val id = event.getPointerId(i)
                    if (activePointers.remove(id)) {
                        sendTouch(session, ControlProtocol.ACTION_UP, id, event.getX(i), event.getY(i))
                    }
                }
                activePointers.clear()
            }
        }
        return true
    }

    private fun sendTouch(
        session: MirrorSession,
        action: Int,
        pointerId: Int,
        viewX: Float,
        viewY: Float
    ) {
        session.sendTouch(
            action,
            pointerId.toLong(),
            videoX(viewX),
            videoY(viewY),
            videoWidth,
            videoHeight
        )
    }

    private fun videoX(viewX: Float): Int =
        (((viewX - videoDx) / videoScale).roundToInt()).coerceIn(0, videoWidth - 1)

    private fun videoY(viewY: Float): Int =
        (((viewY - videoDy) / videoScale).roundToInt()).coerceIn(0, videoHeight - 1)

    private fun isInsideVideo(viewX: Float, viewY: Float): Boolean {
        if (videoScale <= 0f) return false
        return viewX >= videoDx &&
            viewX <= videoDx + videoWidth * videoScale &&
            viewY >= videoDy &&
            viewY <= videoDy + videoHeight * videoScale
    }

    override fun onDestroy() {
        session?.stop()
        session = null
        outputSurface?.release()
        outputSurface = null
        activePointers.clear()
        super.onDestroy()
    }
}
