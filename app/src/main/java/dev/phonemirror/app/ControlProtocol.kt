package dev.phonemirror.app

/**
 * scrcpy 5.0.1 control-message serializer.
 *
 * The server reads these messages from the second socket (after the video
 * socket) with a DataInputStream, so every integer is big-endian.
 *
 * Layouts (from server/.../control/ControlMessageReader.java and
 * app/src/control_msg.c):
 *
 *   touch  (32 bytes): u8 type, u8 action, i64 pointerId,
 *                      i32 x, i32 y, u16 screenW, u16 screenH,
 *                      u16 pressure, i32 actionButton, i32 buttons
 *   key    (14 bytes): u8 type, u8 action, i32 keycode, i32 repeat, i32 meta
 *   text   (5 + n)   : u8 type, i32 byteLength, UTF-8 bytes
 *   scroll (21 bytes): u8 type, i32 x, i32 y, u16 screenW, u16 screenH,
 *                      i16 hScroll, i16 vScroll, i32 buttons
 */
object ControlProtocol {
    // ControlMessage.TYPE_*
    const val TYPE_INJECT_KEYCODE = 0
    const val TYPE_INJECT_TEXT = 1
    const val TYPE_INJECT_TOUCH_EVENT = 2
    const val TYPE_INJECT_SCROLL_EVENT = 3
    const val TYPE_BACK_OR_SCREEN_ON = 4
    const val TYPE_SET_DISPLAY_POWER = 10
    const val TYPE_ROTATE_DEVICE = 11

    // MotionEvent actions.
    const val ACTION_DOWN = 0
    const val ACTION_UP = 1
    const val ACTION_MOVE = 2
    const val ACTION_CANCEL = 3

    // KeyEvent actions.
    const val KEY_ACTION_DOWN = 0
    const val KEY_ACTION_UP = 1

    // control_msg.h SC_POINTER_ID_GENERIC_FINGER, used for finger touches.
    const val POINTER_ID_GENERIC_FINGER = -2L

    // Android key codes.
    const val KEYCODE_HOME = 3
    const val KEYCODE_BACK = 4
    const val KEYCODE_POWER = 26
    const val KEYCODE_APP_SWITCH = 187

    private const val MAX_TEXT_BYTES = 300

    fun touchMessage(
        action: Int,
        pointerId: Long,
        x: Int,
        y: Int,
        screenWidth: Int,
        screenHeight: Int,
        pressure: Float = 1f,
        actionButton: Int = 0,
        buttons: Int = 0
    ): ByteArray {
        val buffer = ByteArray(32)
        buffer[0] = TYPE_INJECT_TOUCH_EVENT.toByte()
        buffer[1] = action.toByte()
        putLong(buffer, 2, pointerId)
        putInt(buffer, 10, x)
        putInt(buffer, 14, y)
        putShort(buffer, 18, screenWidth)
        putShort(buffer, 20, screenHeight)
        putShort(buffer, 22, u16FixedPoint(pressure))
        putInt(buffer, 24, actionButton)
        putInt(buffer, 28, buttons)
        return buffer
    }

    fun keyMessage(
        action: Int,
        keycode: Int,
        repeat: Int = 0,
        metaState: Int = 0
    ): ByteArray {
        val buffer = ByteArray(14)
        buffer[0] = TYPE_INJECT_KEYCODE.toByte()
        buffer[1] = action.toByte()
        putInt(buffer, 2, keycode)
        putInt(buffer, 6, repeat)
        putInt(buffer, 10, metaState)
        return buffer
    }

    fun textMessage(text: String): ByteArray {
        val raw = text.toByteArray(Charsets.UTF_8)
        val length = utf8PrefixLength(raw, MAX_TEXT_BYTES)
        val buffer = ByteArray(5 + length)
        buffer[0] = TYPE_INJECT_TEXT.toByte()
        putInt(buffer, 1, length)
        System.arraycopy(raw, 0, buffer, 5, length)
        return buffer
    }

    fun scrollMessage(
        x: Int,
        y: Int,
        screenWidth: Int,
        screenHeight: Int,
        hScroll: Float,
        vScroll: Float,
        buttons: Int = 0
    ): ByteArray {
        val buffer = ByteArray(21)
        buffer[0] = TYPE_INJECT_SCROLL_EVENT.toByte()
        putInt(buffer, 1, x)
        putInt(buffer, 5, y)
        putShort(buffer, 9, screenWidth)
        putShort(buffer, 11, screenHeight)
        putShort(buffer, 13, i16FixedPoint(hScroll / 16f))
        putShort(buffer, 15, i16FixedPoint(vScroll / 16f))
        putInt(buffer, 17, buttons)
        return buffer
    }

    /** Messages with no payload, such as [TYPE_ROTATE_DEVICE]. */
    fun simpleMessage(type: Int): ByteArray = byteArrayOf(type.toByte())

    /** TYPE_SET_DISPLAY_POWER: u8 type, u8 on. */
    fun displayPowerMessage(on: Boolean): ByteArray =
        byteArrayOf(TYPE_SET_DISPLAY_POWER.toByte(), if (on) 1 else 0)

    /** Matches sc_float_to_u16fp(): u16 fixed point in [0, 1]. */
    private fun u16FixedPoint(value: Float): Int {
        val scaled = (value.coerceIn(0f, 1f) * 65536f).toInt()
        return if (scaled >= 0xFFFF) 0xFFFF else scaled
    }

    /** Matches sc_float_to_i16fp(): i16 fixed point in [-1, 1]. */
    private fun i16FixedPoint(value: Float): Int {
        return (value.coerceIn(-1f, 1f) * 32768f).toInt().coerceIn(-32768, 32767)
    }

    private fun utf8PrefixLength(bytes: ByteArray, max: Int): Int {
        if (bytes.size <= max) return bytes.size
        var end = max
        // Do not cut in the middle of a multi-byte UTF-8 character.
        while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) {
            end--
        }
        return end
    }

    private fun putShort(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value ushr 8).toByte()
        bytes[offset + 1] = value.toByte()
    }

    private fun putInt(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value ushr 24).toByte()
        bytes[offset + 1] = (value ushr 16).toByte()
        bytes[offset + 2] = (value ushr 8).toByte()
        bytes[offset + 3] = value.toByte()
    }

    private fun putLong(bytes: ByteArray, offset: Int, value: Long) {
        for (i in 0 until 8) {
            bytes[offset + i] = (value ushr (56 - 8 * i)).toByte()
        }
    }
}
