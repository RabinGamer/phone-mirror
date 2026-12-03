package dev.phonemirror.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

class ScrcpyProtocolTest {
    @Test
    fun parsesDeviceNameAndPackets() {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)

        val name = "Phone A".toByteArray(Charsets.UTF_8)
        out.write(name)
        out.write(ByteArray(ScrcpyProtocol.DEVICE_NAME_LENGTH - name.size))
        out.writeInt(ScrcpyProtocol.CODEC_ID_H264)

        // Session packet: bit 63 set, width 1080, height 2400.
        out.writeByte(0x80)
        out.write(ByteArray(3))
        out.writeInt(1080)
        out.writeInt(2400)

        // Config packet: bit 62 set, 3 bytes of SPS/PPS.
        out.writeLong(1L shl 62)
        out.writeInt(3)
        out.write(byteArrayOf(0x67, 0x42, 0x00))

        // Key frame: bit 61 set + PTS 12345.
        out.writeLong((1L shl 61) or 12345L)
        out.writeInt(4)
        out.write(byteArrayOf(0x65, 1, 2, 3))

        val input = DataInputStream(ByteArrayInputStream(bytes.toByteArray()))
        assertEquals("Phone A", ScrcpyProtocol.readDeviceName(input))
        assertEquals(ScrcpyProtocol.CODEC_ID_H264, input.readInt())

        val session = ScrcpyProtocol.readPacket(input) as ScrcpyProtocol.Packet.Session
        assertEquals(1080, session.width)
        assertEquals(2400, session.height)

        val config = ScrcpyProtocol.readPacket(input) as ScrcpyProtocol.Packet.Media
        assertTrue(config.isConfig)
        assertFalse(config.isKeyFrame)
        assertArrayEquals(byteArrayOf(0x67, 0x42, 0x00), config.data)

        val frame = ScrcpyProtocol.readPacket(input) as ScrcpyProtocol.Packet.Media
        assertFalse(frame.isConfig)
        assertTrue(frame.isKeyFrame)
        assertEquals(12345L, frame.ptsMicros)
        assertArrayEquals(byteArrayOf(0x65, 1, 2, 3), frame.data)
    }
}
