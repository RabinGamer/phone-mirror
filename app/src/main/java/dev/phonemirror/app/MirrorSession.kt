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
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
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
    private var decoder: VideoDecoder? = null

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
            "video=true audio=false control=false " +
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
        runCatching { shellStream?.close() }
        shellStream = null
        runCatching { adb?.close() }
        adb = null
    }
}
