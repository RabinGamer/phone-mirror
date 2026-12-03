package dev.phonemirror.app

import android.content.Context
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.SystemClock
import android.view.Surface
import io.github.muntashirakon.adb.AdbConnection
import io.github.muntashirakon.adb.AdbStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.util.Locale
import java.util.Random
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One mirroring session:
 *   1. connect to Phone A's ADB daemon,
 *   2. push and start scrcpy-server,
 *   3. open the video socket,
 *   4. decode H.264 with MediaCodec.
 *
 * Call [stop] from the UI thread when leaving the screen.
 */
class MirrorSession(
    private val context: Context,
    private val host: String,
    private val connectPort: Int,
    private val surfaceTexture: SurfaceTexture,
    private val surface: Surface,
    private val callback: Callback
) {
    interface Callback {
        fun onStatus(message: String)
        fun onVideoSize(width: Int, height: Int)
    }

    companion object {
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"

        private const val MAX_SIZE = 1280
        private const val MAX_FPS = 30
        private const val BIT_RATE = 8_000_000
        private const val SERVER_START_TIMEOUT_MS = 20_000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stopped = AtomicBoolean(false)
    private val random = Random()
    private val shellLog = StringBuilder()

    @Volatile
    private var running = true

    private var adb: AdbConnection? = null
    private var shellStream: AdbStream? = null
    private var videoStream: AdbStream? = null
    private var controlStream: AdbStream? = null
    private var decoder: VideoDecoder? = null

    /** Serialized control messages, written by a dedicated coroutine. */
    private val controlQueue = Channel<ByteArray>(1024)

    private var videoWidth = 0
    private var videoHeight = 0

    fun start() {
        scope.launch { runSession() }
    }

    fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        running = false
        closeResources()
        scope.cancel()
    }

    private suspend fun runSession() {
        try {
            val identity = AdbIdentity.load(context)

            status("Connecting to $host:$connectPort…")
            status("If Phone A shows an “Allow USB debugging?” dialog, tap Allow.")
            val connection = AdbConnection.Builder()
                .setHost(host)
                .setPort(connectPort)
                .setApi(Build.VERSION.SDK_INT)
                .setPrivateKey(identity.privateKey)
                .setCertificate(identity.certificate)
                .setDeviceName("PhoneMirror")
                .build()
            adb = connection
            if (!connection.connect(60, TimeUnit.SECONDS, false)) {
                throw IOException("Timed out while connecting to Phone A.")
            }
            status("ADB connected.")

            status("Pushing scrcpy-server to Phone A…")
            try {
                context.assets.open("scrcpy-server.jar").use { input ->
                    SyncPush.push(connection, input, ScrcpyProtocol.REMOTE_JAR)
                }
            } catch (e: Exception) {
                throw IOException(
                    "Could not push scrcpy-server.jar. The APK must contain the server asset.",
                    e
                )
            }
            status("Server pushed.")

            val scid = random.nextInt(0x7FFFFFFF)
            val scidHex = String.format(Locale.US, "%08x", scid)
            val socketName = "scrcpy_$scidHex"
            val command = buildServerCommand(scidHex)
            status("Starting scrcpy server…")
            val shell = connection.open("shell:$command")
            shellStream = shell
            startShellLogger(shell)

            status("Waiting for the video socket…")
            val video = openVideoSocket(connection, socketName)
            videoStream = video

            // With control=true the server accepts a second socket for input
            // events, right after the video socket. It blocks until we connect,
            // so this must happen before reading video.
            status("Opening control socket…")
            val control = openControlSocket(connection, socketName)
            controlStream = control
            startControlWriter(control)
            startControlReader(control)
            status("Control ready. Touch the screen to interact.")

            status("Video socket opened. Reading stream…")
            readVideo(video)
        } catch (e: CancellationException) {
            // Normal shutdown.
        } catch (t: Throwable) {
            if (running) {
                val detail = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
                status("Error: $detail")
                val tail = shellTail()
                if (tail.isNotBlank()) {
                    status(tail)
                }
                running = false
            }
        } finally {
            if (stopped.compareAndSet(false, true)) {
                running = false
                closeResources()
                scope.cancel()
            }
        }
    }

    private fun buildServerCommand(scidHex: String): String {
        return "CLASSPATH=${ScrcpyProtocol.REMOTE_JAR} app_process / " +
            "com.genymobile.scrcpy.Server ${ScrcpyProtocol.VERSION} " +
            "scid=$scidHex log_level=info " +
            "video=true audio=false control=true " +
            "tunnel_forward=true send_dummy_byte=false " +
            "max_size=$MAX_SIZE max_fps=$MAX_FPS video_bit_rate=$BIT_RATE cleanup=false"
    }

    private fun openVideoSocket(connection: AdbConnection, socketName: String): AdbStream {
        val deadline = SystemClock.elapsedRealtime() + SERVER_START_TIMEOUT_MS
        var last: Throwable? = null
        while (running && SystemClock.elapsedRealtime() < deadline) {
            try {
                return connection.open("localabstract:$socketName")
            } catch (t: Throwable) {
                last = t
                Thread.sleep(150)
            }
        }
        val tail = shellTail()
        val suffix = if (tail.isBlank()) "" else "\n$tail"
        throw IOException(
            "Could not open $socketName. Is Phone A still showing Wireless debugging?$suffix",
            last
        )
    }

    private fun openControlSocket(connection: AdbConnection, socketName: String): AdbStream {
        val deadline = SystemClock.elapsedRealtime() + SERVER_START_TIMEOUT_MS
        var last: Throwable? = null
        while (running && SystemClock.elapsedRealtime() < deadline) {
            try {
                return connection.open("localabstract:$socketName")
            } catch (t: Throwable) {
                last = t
                Thread.sleep(100)
            }
        }
        throw IOException("Could not open the control socket.", last)
    }

    private fun startControlWriter(control: AdbStream) {
        scope.launch {
            val output: OutputStream = try {
                control.openOutputStream()
            } catch (t: Throwable) {
                if (running) status("Control output unavailable: ${t.message ?: t.javaClass.simpleName}")
                return@launch
            }
            try {
                while (running) {
                    val message = controlQueue.receive()
                    output.write(message)
                    output.flush()
                }
            } catch (_: Throwable) {
                // Stream closed or session stopped.
            } finally {
                runCatching { output.close() }
            }
        }
    }

    private fun startControlReader(control: AdbStream) {
        scope.launch {
            runCatching {
                val input = control.openInputStream()
                val buffer = ByteArray(4096)
                while (running) {
                    // The server sends clipboard/ack messages here. We do not
                    // use them yet, but draining keeps the socket healthy.
                    if (input.read(buffer) < 0) break
                }
            }
        }
    }

    // ---- Control API (called from the UI thread) ----

    fun sendTouch(
        action: Int,
        pointerId: Long,
        x: Int,
        y: Int,
        screenWidth: Int,
        screenHeight: Int
    ) {
        if (screenWidth <= 0 || screenHeight <= 0) return
        controlQueue.trySend(
            ControlProtocol.touchMessage(action, pointerId, x, y, screenWidth, screenHeight)
        )
    }

    fun sendKey(keycode: Int) {
        controlQueue.trySend(ControlProtocol.keyMessage(ControlProtocol.KEY_ACTION_DOWN, keycode))
        controlQueue.trySend(ControlProtocol.keyMessage(ControlProtocol.KEY_ACTION_UP, keycode))
    }

    fun sendText(text: String) {
        if (text.isEmpty()) return
        controlQueue.trySend(ControlProtocol.textMessage(text))
    }

    fun sendRotate() {
        controlQueue.trySend(ControlProtocol.simpleMessage(ControlProtocol.TYPE_ROTATE_DEVICE))
    }

    private fun readVideo(video: AdbStream) {
        val input = DataInputStream(BufferedInputStream(video.openInputStream(), 64 * 1024))

        val deviceName = ScrcpyProtocol.readDeviceName(input)
        val codecId = input.readInt()
        if (codecId != ScrcpyProtocol.CODEC_ID_H264) {
            throw IOException(
                "Phone A sent an unsupported video codec (0x${Integer.toHexString(codecId)})."
            )
        }
        status("Streaming from ${deviceName.ifBlank { "Phone A" }}.")

        while (running) {
            when (val packet = ScrcpyProtocol.readPacket(input)) {
                is ScrcpyProtocol.Packet.Session -> {
                    if (packet.width > 0 && packet.height > 0 &&
                        (packet.width != videoWidth || packet.height != videoHeight)
                    ) {
                        startDecoder(packet.width, packet.height)
                    }
                }

                is ScrcpyProtocol.Packet.Media -> {
                    decoder?.queue(packet)
                }
            }
        }
    }

    private fun startDecoder(width: Int, height: Int) {
        // The old encoder session is over (usually a rotation), so restart the decoder.
        decoder?.stop()
        decoder = null

        videoWidth = width
        videoHeight = height
        surfaceTexture.setDefaultBufferSize(width, height)
        callback.onVideoSize(width, height)

        decoder = VideoDecoder(surface, width, height) { error ->
            if (running) {
                status("Decoder error: ${error.message ?: error.javaClass.simpleName}")
                stop()
            }
        }.also { it.start() }

        status("Video ${width}x$height.")
    }

    private fun startShellLogger(shell: AdbStream) {
        scope.launch {
            runCatching {
                val input = shell.openInputStream()
                val buffer = ByteArray(4096)
                while (running) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    synchronized(shellLog) {
                        shellLog.append(String(buffer, 0, read, Charsets.UTF_8))
                        if (shellLog.length > 4000) {
                            shellLog.delete(0, shellLog.length - 4000)
                        }
                    }
                }
            }
        }
    }

    private fun shellTail(): String {
        synchronized(shellLog) {
            return shellLog.toString().trim().takeLast(1200)
        }
    }

    private fun status(message: String) {
        if (!stopped.get()) {
            callback.onStatus(message)
        }
    }

    private fun closeResources() {
        decoder?.stop()
        decoder = null
        runCatching { videoStream?.close() }
        videoStream = null
        runCatching { controlStream?.close() }
        controlStream = null
        runCatching { shellStream?.close() }
        shellStream = null
        runCatching { adb?.close() }
        adb = null
    }
}
