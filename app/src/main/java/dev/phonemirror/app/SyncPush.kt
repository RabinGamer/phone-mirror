package dev.phonemirror.app

import io.github.muntashirakon.adb.AdbConnection
import io.github.muntashirakon.adb.LocalServices
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Minimal implementation of the ADB "sync:" service, enough to push one file.
 */
object SyncPush {
    private const val MAX_CHUNK = 64 * 1024

    fun push(adb: AdbConnection, source: InputStream, remotePath: String, mode: Int = 0x1A4) {
        adb.open(LocalServices.SYNC).use { stream ->
            val input = DataInputStream(BufferedInputStream(stream.openInputStream()))
            val output = BufferedOutputStream(stream.openOutputStream(), MAX_CHUNK)

            val pathBytes = remotePath.toByteArray(Charsets.UTF_8)
            writeId(output, "SEND")
            writeIntLe(output, pathBytes.size)
            output.write(pathBytes)
            writeIntLe(output, mode)
            output.flush()
            checkOkay(input)

            val buffer = ByteArray(MAX_CHUNK)
            while (true) {
                val read = source.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                writeId(output, "DATA")
                writeIntLe(output, read)
                output.write(buffer, 0, read)
                output.flush()
            }

            writeId(output, "DONE")
            writeIntLe(output, 0)
            output.flush()
            checkOkay(input)
        }
    }

    private fun writeId(output: BufferedOutputStream, id: String) {
        output.write(id.toByteArray(Charsets.US_ASCII))
    }

    private fun writeIntLe(output: BufferedOutputStream, value: Int) {
        output.write(value and 0xFF)
        output.write((value ushr 8) and 0xFF)
        output.write((value ushr 16) and 0xFF)
        output.write((value ushr 24) and 0xFF)
    }

    private fun readIntLe(input: DataInputStream): Int {
        val b0 = input.readUnsignedByte()
        val b1 = input.readUnsignedByte()
        val b2 = input.readUnsignedByte()
        val b3 = input.readUnsignedByte()
        return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    }

    private fun checkOkay(input: DataInputStream) {
        val id = ByteArray(4)
        input.readFully(id)
        val response = String(id, Charsets.US_ASCII)
        if (response == "OKAY") return
        if (response == "FAIL") {
            val length = readIntLe(input)
            val message = ByteArray(length.coerceIn(0, 4096))
            input.readFully(message)
            throw IOException("ADB sync failed: ${String(message, Charsets.UTF_8)}")
        }
        throw IOException("Unexpected ADB sync response: $response")
    }
}
