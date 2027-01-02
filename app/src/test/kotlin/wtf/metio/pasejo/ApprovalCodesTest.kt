// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import wtf.metio.pasejo.core.ApprovalLink
import wtf.metio.pasejo.core.parseApprovalLink

/** The approval code and link of a pending phone, held to the core's own vector and parser. */
class ApprovalCodesTest {
    private val org = "5a".repeat(16)
    private val device = "05".repeat(16)
    private val digits = FAKE_FINGERPRINT.replace(" ", "")

    /** `approval_code` and `approval_link` of the core's `crates/pasejo-protocol/vectors/console.json`. */
    @Test
    fun theCoresVectorHolds() {
        assertEquals("6MG1-DA22-31Z6-TJB0", approvalCode(FAKE_FINGERPRINT))
        assertEquals("pasejo-approve:1:$org:$device:352016a842187e6d4960d597e0d7afc9092119bd", approvalLink(org, device, FAKE_FINGERPRINT))
    }

    @Test
    fun theCodeSpellsTheFirst80BitsOnly() {
        assertEquals("0000-0000-0000-0000", approvalCode("0".repeat(20) + "f".repeat(20)))
        assertEquals("ZZZZ-ZZZZ-ZZZZ-ZZZZ", approvalCode("f".repeat(20) + "0".repeat(20)))
        assertEquals("0000-0000-0000-0001", approvalCode("0".repeat(19) + "1" + "0".repeat(20)))
    }

    @Test
    fun theCoreReadsTheLinkBack() =
        assertEquals(ApprovalLink(org, device, parseApprovalLink("pasejo-approve:1:$org:$device:$digits").fingerprint), parseApprovalLink(approvalLink(org, device, FAKE_FINGERPRINT.uppercase())))

    @Test
    fun whatIsNoFingerprintHasNoCode() {
        for (text in listOf("", "ABCD 1234", "g".repeat(40), digits + "0")) {
            assertThrows(text, IllegalArgumentException::class.java) { approvalCode(text) }
        }
    }
}
