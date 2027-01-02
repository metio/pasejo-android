// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.ApprovalLink

class OwnDevicesTest {
    private val link = ApprovalLink("acme", "device-2", "3520")

    @Test
    fun aScanMatchesOnlyThisOrganizationAndTheChosenDevice() {
        assertEquals(ScanCheck.Matches, checkScan(link, "acme", "device-2"))
        assertEquals(ScanCheck.OtherDevice, checkScan(link, "acme", "device-3"))
        assertEquals(ScanCheck.OtherOrganization, checkScan(link, "umbrella", "device-2"))
        assertEquals(ScanCheck.OtherOrganization, checkScan(link, null, "device-2"))
        assertEquals(ScanCheck.NotALink, checkScan(null, "acme", "device-2"))
    }

    @Test
    fun anyOtherQrCodeIsNoLink() {
        assertNull(approvalLinkOf("https://pasejo.example"))
        assertNull(approvalLinkOf("pasejo-approve:2:a:b:c"))
    }

    private val row = PendingRow("device-2", "Laptop", 700, automatic = false)
    private var time = 0L
    private val pending = PendingDevices { time }

    private fun answered(locks: Int = 0) {
        pending.asking(locks)
        pending.answered(locks, listOf(row))
    }

    @Test
    fun theServerIsAskedAgainAfterTheInterval() {
        assertTrue(pending.due(0))
        pending.asking(0)
        assertFalse(pending.due(0))
        pending.answered(0, listOf(row))
        time = PendingDevices.INTERVAL - 1
        assertFalse(pending.due(0))
        time = PendingDevices.INTERVAL
        assertTrue(pending.due(0))
        assertEquals(listOf(row), pending.rows(0))
    }

    @Test
    fun aLockDropsTheListAndAsksAgain() {
        answered()
        assertEquals(emptyList<PendingRow>(), pending.rows(1))
        assertTrue(pending.due(1))
    }

    @Test
    fun anAnswerFromBeforeALockIsDropped() {
        pending.asking(0)
        pending.asking(1)
        pending.answered(0, listOf(row))
        assertEquals(emptyList<PendingRow>(), pending.rows(1))
    }

    @Test
    fun aDecisionTakesItsDeviceOffTheListAndAsksAgain() {
        answered()
        pending.expire(0, settled = "device-2")
        assertEquals(emptyList<PendingRow>(), pending.rows(0))
        assertTrue(pending.due(0))
    }

    @Test
    fun forgettingDropsAnAnswerOnItsWay() {
        pending.asking(0)
        pending.forget()
        pending.answered(0, listOf(row))
        assertEquals(emptyList<PendingRow>(), pending.rows(0))
    }
}
