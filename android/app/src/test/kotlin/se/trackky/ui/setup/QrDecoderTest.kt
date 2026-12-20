package se.trackky.ui.setup

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QrDecoderTest {
    private val text =
        "trackky://setup?v=1&url=https%3A%2F%2F192.168.1.50%3A8443&token=" + "ab".repeat(32) + "&ca=" + "0f".repeat(32)

    /** Luma bytes (0 dark, 255 light) of [text] drawn at [scale] pixels per module with a quiet zone, row stride [stride] >= width. */
    private fun frame(
        content: String,
        scale: Int = 4,
        extraStride: Int = 0,
        invert: Boolean = false,
    ): Triple<ByteArray, Int, Int> {
        val m = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0)
        val quiet = 4
        val w = (m.width + 2 * quiet) * scale
        val h = (m.height + 2 * quiet) * scale
        val stride = w + extraStride
        val bytes = ByteArray(stride * h) { if (invert) 0 else 255.toByte() }
        for (y in 0 until h) {
            for (x in 0 until w) {
                val mx = x / scale - quiet
                val my = y / scale - quiet
                val dark = mx in 0 until m.width && my in 0 until m.height && m.get(mx, my)
                if (dark) bytes[y * stride + x] = if (invert) 255.toByte() else 0
            }
        }
        return Triple(bytes, w, h)
    }

    @Test
    fun decodesTheSetupLink() {
        val (b, w, h) = frame(text)
        assertEquals(text, QrDecoder().decode(b, w, h))
    }

    @Test
    fun honoursTheRowStride() {
        val (b, w, h) = frame(text, extraStride = 24)
        assertEquals(text, QrDecoder().decode(b, w, h, rowStride = w + 24))
    }

    @Test
    fun decodesALightOnDarkCode() {
        val (b, w, h) = frame(text, invert = true)
        assertEquals(text, QrDecoder().decode(b, w, h))
    }

    @Test
    fun aFrameWithoutACode_givesNull() {
        assertNull(QrDecoder().decode(ByteArray(200 * 200) { 128.toByte() }, 200, 200))
    }
}
