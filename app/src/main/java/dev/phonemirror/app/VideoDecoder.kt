package dev.phonemirror.app

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit

/**
 * Decodes an H.264 stream and renders it to a Surface with MediaCodec.
 *
 * A small queue decouples network reads from decoding. When the queue is full,
 * the oldest frame is dropped to keep latency low.
 */
class VideoDecoder(
    private val surface: Surface,
    private val width: Int,
    private val height: Int,
    private val onError: (Throwable) -> Unit
) {
    private val queue = LinkedBlockingDeque<ScrcpyProtocol.Packet.Media>(180)

    @Volatile
    private var running = true

    @Volatile
    private var codec: MediaCodec? = null

    private val thread = Thread({ decodeLoop() }, "scrcpy-decoder")

    fun start() {
        thread.start()
    }

    fun queue(packet: ScrcpyProtocol.Packet.Media) {
        if (!running) return
        if (!queue.offerLast(packet)) {
            queue.pollFirst()
            queue.offerLast(packet)
        }
    }

    fun stop() {
        running = false
        queue.clear()
        if (Thread.currentThread() === thread) return
        thread.interrupt()
        runCatching { codec?.stop() }
        // Wait briefly so the Surface is not released while the codec still uses it.
        runCatching { thread.join(800) }
    }

    private fun decodeLoop() {
        var localCodec: MediaCodec? = null
        try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height)
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4 * 1024 * 1024)

            localCodec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec = localCodec
            localCodec.configure(format, surface, null, 0)
            localCodec.start()

            val info = MediaCodec.BufferInfo()
            var pending: ScrcpyProtocol.Packet.Media? = null

            while (running) {
                if (pending == null) {
                    pending = queue.poll(8, TimeUnit.MILLISECONDS)
                }

                val frame = pending
                if (frame != null) {
                    val inputIndex = localCodec.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val buffer = localCodec.getInputBuffer(inputIndex)
                        if (buffer == null || buffer.capacity() < frame.data.size) {
                            // The packet cannot fit; skip it rather than feeding a truncated frame.
                            pending = null
                        } else {
                            buffer.clear()
                            buffer.put(frame.data)
                            var flags = 0
                            if (frame.isConfig) flags = flags or MediaCodec.BUFFER_FLAG_CODEC_CONFIG
                            if (frame.isKeyFrame) flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
                            localCodec.queueInputBuffer(
                                inputIndex,
                                0,
                                frame.data.size,
                                if (frame.isConfig) 0L else frame.ptsMicros,
                                flags
                            )
                            pending = null
                        }
                    }
                }

                var outputIndex = localCodec.dequeueOutputBuffer(info, 0)
                while (outputIndex >= 0) {
                    localCodec.releaseOutputBuffer(outputIndex, true)
                    outputIndex = localCodec.dequeueOutputBuffer(info, 0)
                }
            }
        } catch (t: Throwable) {
            if (running) {
                running = false
                onError(t)
            }
        } finally {
            runCatching { localCodec?.stop() }
            runCatching { localCodec?.release() }
            codec = null
        }
    }
}
