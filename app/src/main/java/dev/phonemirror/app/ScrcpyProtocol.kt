package dev.phonemirror.app

import java.io.DataInputStream

/**
 * Constants and parsing for the scrcpy 5.0.1 wire protocol.
 *
 * Video socket layout (with audio disabled, forward tunnel, metadata enabled):
 *   64 bytes  device name (UTF-8, NUL padded)
 *   4 bytes   codec id ("h264" = 0x68323634)
 *   packets, each starting with a 12-byte header:
 *     - session:  bit 63 set, width at +4, height at +8
 *     - media:    bit 62 = config packet, bit 61 = key frame,
 *                 lower 61 bits = PTS (microseconds), size at +8
 */
object ScrcpyProtocol {
    const val VERSION = "5.0.1"
    const val REMOTE_JAR = "/data/local/tmp/scrcpy-server.jar"
    const val DEVICE_NAME_LENGTH = 64
    const val CODEC_ID_H264 = 0x68323634

    private const val FLAG_SESSION = 1L shl 63
    private const val FLAG_CONFIG = 1L shl 62
    private const val FLAG_KEY_FRAME = 1L shl 61
    private const val PTS_MASK = (1L shl 61) - 1

    sealed class Packet {
        data class Session(val width: Int, val height: Int) : Packet()
        data class Media(
            val data: ByteArray,
            val ptsMicros: Long,
            val isConfig: Boolean,
            val isKeyFrame: Boolean
        ) : Packet()
    }

    fun readDeviceName(input: DataInputStream): String {
        val raw = ByteArray(DEVICE_NAME_LENGTH)
        input.readFully(raw)
        val end = raw.indexOf(0.toByte()).let { if (it < 0) raw.size else it }
        return String(raw, 0, end, Charsets.UTF_8)
    }

    fun readPacket(input: DataInputStream): Packet {
        val header = ByteArray(12)
        input.readFully(header)
        val flags = readLong(header, 0)

        return if (flags and FLAG_SESSION != 0L) {
            Packet.Session(readInt(header, 4), readInt(header, 8))
        } else {
            val size = readInt(header, 8)
            require(size in 0..64 * 1024 * 1024) { "Invalid packet size: $size" }
            val data = ByteArray(size)
            input.readFully(data)
            Packet.Media(
                data = data,
                ptsMicros = flags and PTS_MASK,
                isConfig = flags and FLAG_CONFIG != 0L,
                isKeyFrame = flags and FLAG_KEY_FRAME != 0L
            )
        }
    }

    private fun readInt(bytes: ByteArray, offset: Int): Int {
        return ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
    }

    private fun readLong(bytes: ByteArray, offset: Int): Long {
        var value = 0L
        for (i in 0 until 8) {
            value = (value shl 8) or (bytes[offset + i].toLong() and 0xFF)
        }
        return value
    }
}
