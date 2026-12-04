package dev.phonemirror.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class ControlProtocolTest {
    private fun Byte.u8(): Int = toInt() and 0xFF

    @Test
    fun touchMessageMatchesScrcpyLayout() {
        val message = ControlProtocol.touchMessage(
            action = ControlProtocol.ACTION_DOWN,
            pointerId = -2L,
            x = 0x01020304,
            y = 0x05060708,
            screenWidth = 1080,
            screenHeight = 2400,
            pressure = 1f
        )

        assertEquals(32, message.size)
        assertEquals(ControlProtocol.TYPE_INJECT_TOUCH_EVENT, message[0].u8())
        assertEquals(ControlProtocol.ACTION_DOWN, message[1].u8())
        // pointerId is an unsigned 64-bit -2.
        assertArrayEquals(
            byteArrayOf(
                0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
                0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFE.toByte()
            ),
            message.copyOfRange(2, 10)
        )
        assertEquals(0x01, message[10].u8())
        assertEquals(0x04, message[13].u8())
        assertEquals(0x08, message[17].u8())
        // 1080 = 0x0438, 2400 = 0x0960.
        assertEquals(0x04, message[18].u8())
        assertEquals(0x38, message[19].u8())
        assertEquals(0x09, message[20].u8())
        assertEquals(0x60, message[21].u8())
        // 1.0 in unsigned 16-bit fixed point is 0xFFFF.
        assertEquals(0xFF, message[22].u8())
        assertEquals(0xFF, message[23].u8())
    }

    @Test
    fun keyMessageMatchesScrcpyLayout() {
        val message = ControlProtocol.keyMessage(
            action = ControlProtocol.KEY_ACTION_DOWN,
            keycode = ControlProtocol.KEYCODE_BACK
        )

        assertEquals(14, message.size)
        assertEquals(ControlProtocol.TYPE_INJECT_KEYCODE, message[0].u8())
        assertEquals(ControlProtocol.KEY_ACTION_DOWN, message[1].u8())
        assertEquals(0, message[2].u8())
        assertEquals(0, message[3].u8())
        assertEquals(0, message[4].u8())
        assertEquals(ControlProtocol.KEYCODE_BACK, message[5].u8())
        assertEquals(0, message[13].u8())
    }

    @Test
    fun textMessageLengthIsBigEndianAndUtf8Safe() {
        val message = ControlProtocol.textMessage("hé")

        assertEquals(ControlProtocol.TYPE_INJECT_TEXT, message[0].u8())
        // "hé" is 3 UTF-8 bytes: length 1..4 = 0x00000003.
        assertEquals(0, message[1].u8())
        assertEquals(0, message[2].u8())
        assertEquals(0, message[3].u8())
        assertEquals(3, message[4].u8())
        assertEquals(3, message.size - 5)
        assertArrayEquals("hé".toByteArray(Charsets.UTF_8), message.copyOfRange(5, message.size))
    }

    @Test
    fun displayPowerMessageMatchesScrcpyLayout() {
        val off = ControlProtocol.displayPowerMessage(false)
        assertEquals(2, off.size)
        assertEquals(ControlProtocol.TYPE_SET_DISPLAY_POWER, off[0].u8())
        assertEquals(0, off[1].u8())

        val on = ControlProtocol.displayPowerMessage(true)
        assertEquals(2, on.size)
        assertEquals(ControlProtocol.TYPE_SET_DISPLAY_POWER, on[0].u8())
        assertEquals(1, on[1].u8())
    }

    @Test
    fun scrollMessageMatchesScrcpyLayout() {
        val message = ControlProtocol.scrollMessage(
            x = 10,
            y = 20,
            screenWidth = 1080,
            screenHeight = 2400,
            hScroll = 0f,
            vScroll = 16f
        )

        assertEquals(21, message.size)
        assertEquals(ControlProtocol.TYPE_INJECT_SCROLL_EVENT, message[0].u8())
        assertEquals(10, message[4].u8())
        assertEquals(20, message[8].u8())
        assertEquals(0x04, message[9].u8())
        assertEquals(0x38, message[10].u8())
        assertEquals(0x09, message[11].u8())
        assertEquals(0x60, message[12].u8())
        // Horizontal scroll is zero.
        assertEquals(0, message[13].u8())
        assertEquals(0, message[14].u8())
        // 16 scroll units normalized to 1.0, then to signed 16-bit fixed point.
        assertEquals(0x7F, message[15].u8())
        assertEquals(0xFF, message[16].u8())
    }
}
