package com.onelifestack.android.pairing

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter

/** The pairing QR with ZXing alone (owner ruling, phase 2c: no ML Kit), as pure Kotlin so the JVM tests run it. */
object QrImage {
    const val BLACK = 0xFF000000.toInt()
    const val WHITE = -1

    /** The analysis frame size asked of CameraX (closest higher, then lower, where the camera lacks it). */
    const val ANALYSIS_WIDTH = 1280
    const val ANALYSIS_HEIGHT = 720

    /** [size] × [size] ARGB pixels, row by row. */
    class Pixels(val size: Int, val argb: IntArray)

    /** Black on white, [scale] pixels a module, a [quiet]-module white border (scanners need it). */
    fun render(payload: String, scale: Int = 8, quiet: Int = 4): Pixels {
        // MARGIN 0: ZXing's own default border would double [quiet]
        val m = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0))
        val size = (m.width + quiet * 2) * scale
        val px = IntArray(size * size) { WHITE }
        for (y in 0 until m.height) for (x in 0 until m.width) if (m.get(x, y)) {
            for (dy in 0 until scale) for (dx in 0 until scale) {
                px[((y + quiet) * scale + dy) * size + (x + quiet) * scale + dx] = BLACK
            }
        }
        return Pixels(size, px)
    }

    // TRY_HARDER: a QR on another phone's screen is often small in the frame (review follow-up 1, PR #11)
    private val HINTS = mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true)

    /**
     * The text of a QR in a camera frame's luminance (Y) plane, or null. [y] is the plane with [rowStride] bytes a
     * row (pixel stride 1, as in YUV_420_888); its last row may stop at [width] without the padding. Never throws:
     * it runs on the camera's analyzer thread, where an uncaught exception would end the app.
     */
    fun decode(y: ByteArray, rowStride: Int, width: Int, height: Int): String? {
        if (width <= 0 || height <= 0 || rowStride < width) return null
        val reader = MultiFormatReader().apply { setHints(HINTS) }
        return try {
            val full = rowStride * height
            val data = if (y.size >= full) y else y.copyOf(full)
            val source = PlanarYUVLuminanceSource(data, rowStride, height, 0, 0, width, height, false)
            reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
        } catch (e: ReaderException) { // not found, checksum, format
            null
        } catch (e: RuntimeException) { // an odd frame ZXing doesn't expect: skip it, the next one comes
            null
        } finally {
            reader.reset()
        }
    }
}
