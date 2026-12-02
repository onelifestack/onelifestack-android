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

    /**
     * A phone's screen seen by the camera: the QR (quiet zone included) covers [cover] of the frame's height, scaled
     * by area averaging (so module edges are grey, as through a lens), centred on a light grey background.
     * [rotate90]: the frame as a sensor mounted sideways delivers it (CameraX doesn't rotate analysis frames).
     */
    private fun cameraFrame(width: Int, height: Int, cover: Double, rotate90: Boolean = false): Triple<ByteArray, Int, Int> {
        val q = QrImage.render(payload, scale = 1, quiet = 4)
        val side = (height * cover).toInt()
        val left = (width - side) / 2
        val top = (height - side) / 2
        val y = ByteArray(width * height) { 0xB4.toByte() }
        val k = q.size.toDouble() / side
        for (r in 0 until side) for (c in 0 until side) {
            // the average of the source modules this pixel covers
            val x0 = c * k
            val y0 = r * k
            var sum = 0.0
            var area = 0.0
            var sy = y0
            while (sy < y0 + k - 1e-9) {
                val ny = minOf(Math.floor(sy) + 1, y0 + k)
                var sx = x0
                while (sx < x0 + k - 1e-9) {
                    val nx = minOf(Math.floor(sx) + 1, x0 + k)
                    val a = (nx - sx) * (ny - sy)
                    val dark = q.argb[minOf(q.size - 1, sy.toInt()) * q.size + minOf(q.size - 1, sx.toInt())] == QrImage.BLACK
                    sum += a * (if (dark) 0x18 else 0xE8)
                    area += a
                    sx = nx
                }
                sy = ny
            }
            y[(top + r) * width + left + c] = (sum / area).toInt().toByte()
        }
        if (!rotate90) return Triple(y, width, height)
        val rot = ByteArray(width * height)
        for (r in 0 until height) for (c in 0 until width) rot[c * height + (height - 1 - r)] = y[r * width + c]
        return Triple(rot, height, width)
    }

    /**
     * Review follow-up 1 (PR #11): a QR on another phone's screen covers only part of the frame. The analysis
     * frame is 1280x720 where the camera has it ([QrImage.ANALYSIS_WIDTH]); at a 640x480 fallback the same code is
     * half as many pixels a module, and the decoder must try harder to read it. Both sizes, both orientations.
     */
    @Test fun decodesAScreenSizedQrIn640x480And1280x720FramesAtAnyRotation() {
        assertEquals(1280 to 720, QrImage.ANALYSIS_WIDTH to QrImage.ANALYSIS_HEIGHT)
        // the same physical QR covers the same share of the frame's height whatever the resolution: a phone held
        // close (25%: ~2.9 px a module at 480 rows) and one held far (14%: ~1.6 px; only TRY_HARDER reads the
        // rotated frames at that size)
        for (cover in listOf(0.25, 0.14)) for ((w, h) in listOf(640 to 480, 1280 to 720)) for (rot in listOf(false, true)) {
            val (y, fw, fh) = cameraFrame(w, h, cover, rotate90 = rot)
            assertEquals("${w}x$h cover=$cover rotated=$rot", payload, QrImage.decode(y, fw, fw, fh))
        }
    }

    @Test fun theRenderIsBlackOnWhiteWithAQuietZone() {
        val q = QrImage.render(payload)
        assertEquals(q.size * q.size, q.argb.size)
        assertEquals(QrImage.WHITE, q.argb[0]) // quiet zone corner
        assertEquals(QrImage.BLACK, q.argb[(4 * 8) * q.size + 4 * 8]) // a finder pattern's corner module
    }
}
