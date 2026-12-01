package com.onelifestack.android.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Owner ruling (phase 2c): ZXing reads the pairing QR from the camera's Y plane, no ML Kit. */
class QrImageTest {
    private val payload = PairQr.build("pair-123", "ABCD2345", ByteArray(32) { (it * 9).toByte() })

    /** The app's own QR, as a camera's Y (luminance) plane: [rowStride] ≥ the frame width, the QR at ([left], [top]). */
    private fun frame(width: Int, height: Int, rowStride: Int, left: Int, top: Int, shortLastRow: Boolean = false): ByteArray {
        val q = QrImage.render(payload)
        val y = ByteArray(rowStride * height) { 0xC8.toByte() } // a light grey background
        for (r in 0 until q.size) for (c in 0 until q.size) {
            y[(top + r) * rowStride + left + c] = if (q.argb[r * q.size + c] == QrImage.BLACK) 0x10 else 0xF0.toByte()
        }
        // CameraX planes may end right after the last row's pixels, before its padding
        return if (shortLastRow) y.copyOf(rowStride * (height - 1) + width) else y
    }

    @Test fun decodesTheAppsOwnQrFromATightYPlane() {
        val size = QrImage.render(payload).size
        assertEquals(payload, QrImage.decode(frame(size + 40, size + 40, size + 40, 20, 20), size + 40, size + 40, size + 40))
    }

    @Test fun decodesWhenRowsArePaddedAndTheLastRowIsShort() {
        val size = QrImage.render(payload).size
        val w = size + 100
        val h = size + 60
        val stride = w + 64
        assertEquals(payload, QrImage.decode(frame(w, h, stride, 70, 10), stride, w, h))
        assertEquals(payload, QrImage.decode(frame(w, h, stride, 70, 10, shortLastRow = true), stride, w, h))
    }

    @Test fun aFrameWithoutACodeIsNull() {
        assertNull(QrImage.decode(ByteArray(640 * 480) { 0x80.toByte() }, 640, 640, 480))
    }

    /** Second review L1: a camera frame must never throw on the analyzer thread (that kills the app). */
    @Test fun oddOrRandomFramesNeverThrow() {
        val r = java.util.Random(7)
        repeat(200) {
            val w = 1 + r.nextInt(64)
            val h = 1 + r.nextInt(64)
            val stride = w + r.nextInt(8)
            assertNull(QrImage.decode(ByteArray(r.nextInt(stride * h + 1)).also { r.nextBytes(it) }, stride, w, h))
        }
        assertNull(QrImage.decode(ByteArray(10), rowStride = 2, width = 5, height = 2)) // stride below width
        assertNull(QrImage.decode(ByteArray(0), 0, 0, 0))
    }

    @Test fun theRenderIsBlackOnWhiteWithAQuietZone() {
        val q = QrImage.render(payload)
        assertEquals(q.size * q.size, q.argb.size)
        assertEquals(QrImage.WHITE, q.argb[0]) // quiet zone corner
        assertEquals(QrImage.BLACK, q.argb[(4 * 8) * q.size + 4 * 8]) // a finder pattern's corner module
    }
}
