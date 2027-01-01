// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import wtf.metio.pasejo.core.FillCredential
import wtf.metio.pasejo.core.HotpFill
import wtf.metio.pasejo.core.TotpCode

class CoreValuesTest {
    private fun assertCleared(bytes: ByteArray) = assertArrayEquals(ByteArray(bytes.size), bytes)

    @Test
    fun aTextIsDecodedAndItsBytesAreCleared() {
        val bytes = "pässwörd 鍵\nuser: me".toByteArray()
        assertEquals("pässwörd 鍵\nuser: me", bytes.takeText())
        assertCleared(bytes)
    }

    @Test
    fun aCodeIsDecodedAndItsBytesAreCleared() {
        val code = TotpCode("012345".toByteArray(), 20u)
        assertEquals(OtpCode("012345", 20u), code.taken())
        assertCleared(code.code)
    }

    @Test
    fun aCredentialIsDecodedAndItsBytesAreCleared() {
        val filled = FillCredential("me", "hunter2".toByteArray(), "123456".toByteArray(), null)
        assertEquals(Credential("me", "hunter2", "123456", null), filled.taken())
        assertCleared(filled.password)
        assertCleared(requireNotNull(filled.totp))
    }

    @Test
    fun aCredentialWithoutATotpCodeKeepsWhatTheFillDidToTheHotpEntry() =
        assertEquals(Credential("me", "hunter2", null, HotpFill.Advanced), FillCredential("me", "hunter2".toByteArray(), null, HotpFill.Advanced).taken())
}
