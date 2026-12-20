package se.trackky.ui.setup

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/** Reads a QR code from the luminance (Y) plane of a camera frame with zxing-core. Not thread safe. */
class QrDecoder {
    private val reader = QRCodeReader()
    private val hints =
        mapOf(
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
            DecodeHintType.TRY_HARDER to true,
        )

    /**
     * [luma] holds [height] rows of [rowStride] bytes, the first [width] of each being pixels. Returns the text,
     * or null when no readable code is in the frame. Light-on-dark codes are tried too.
     */
    fun decode(
        luma: ByteArray,
        width: Int,
        height: Int,
        rowStride: Int = width,
    ): String? {
        val source = PlanarYUVLuminanceSource(luma, rowStride, height, 0, 0, width, height, false)
        return try1(source) ?: try1(source.invert())
    }

    private fun try1(source: LuminanceSource): String? =
        try {
            reader.decode(BinaryBitmap(HybridBinarizer(source)), hints).text
        } catch (_: NotFoundException) {
            null
        } catch (_: ReaderException) {
            null
        } finally {
            reader.reset()
        }
}
