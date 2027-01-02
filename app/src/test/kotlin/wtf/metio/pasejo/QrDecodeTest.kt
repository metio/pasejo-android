// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QrDecodeTest {
    private val link = approvalLink("5a".repeat(16), "05".repeat(16), FAKE_FINGERPRINT)

    @Test
    fun theLinkOnTheNewDevicesScreenDecodesFromAFrame() {
        val modules = qrModules(link)
        val scale = 6
        val side = (modules.size + 2 * QR_QUIET_ZONE) * scale
        // Camera rows are often longer than the picture; a dark padding would show if it were read.
        val stride = side + 24
        val frame = ByteArray(stride * (side - 1) + side)
        for (y in 0 until side) for (x in 0 until side) {
            val dark = modules.getOrNull(y / scale - QR_QUIET_ZONE)?.getOrNull(x / scale - QR_QUIET_ZONE) ?: false
            frame[y * stride + x] = if (dark) 20 else 230.toByte()
        }
        assertEquals(link, decodeQr(frame, side, side, stride))
    }

    @Test
    fun aBlankFrameHoldsNothing() = assertNull(decodeQr(ByteArray(640 * 480) { 120 }, 640, 480, 640))
}
