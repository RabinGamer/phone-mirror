package dev.phonemirror.app

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.os.Bundle
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlin.math.min

class MirrorActivity : AppCompatActivity(), MirrorSession.Callback {
    private lateinit var textureView: TextureView
    private lateinit var statusView: TextView

    private var session: MirrorSession? = null
    private var outputSurface: Surface? = null

    private var videoWidth = 0
    private var videoHeight = 0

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
        findViewById<Button>(R.id.closeButton).setOnClickListener { finish() }

        val host = intent.getStringExtra(MirrorSession.EXTRA_HOST)
        val port = intent.getIntExtra(MirrorSession.EXTRA_PORT, -1)
        if (host.isNullOrBlank() || port !in 1..65535) {
            Toast.makeText(this, "Missing connection details.", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                session?.stop()
                outputSurface?.release()
                outputSurface = Surface(st)
                session = MirrorSession(
                    applicationContext,
                    host,
                    port,
                    st,
                    outputSurface!!,
                    this@MirrorActivity
                ).also { it.start() }
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                updateTransform()
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                session?.stop()
                session = null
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
            updateTransform()
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        textureView.post { updateTransform() }
    }

    private fun updateTransform() {
        val viewWidth = textureView.width.toFloat()
        val viewHeight = textureView.height.toFloat()
        if (videoWidth <= 0 || videoHeight <= 0 || viewWidth <= 0f || viewHeight <= 0f) return

        val scale = min(viewWidth / videoWidth, viewHeight / videoHeight)
        val dx = (viewWidth - videoWidth * scale) / 2f
        val dy = (viewHeight - videoHeight * scale) / 2f

        val matrix = Matrix()
        matrix.setScale(scale, scale)
        matrix.postTranslate(dx, dy)
        textureView.setTransform(matrix)
    }

    override fun onDestroy() {
        session?.stop()
        session = null
        outputSurface?.release()
        outputSurface = null
        super.onDestroy()
    }
}
