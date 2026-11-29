// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import wtf.metio.pasejo.core.MobileException

class ErrorsTest {
    @Test
    fun everyKnownInvalidReasonHasATextOfItsOwn() {
        for (reason in InvalidReasons.TEXTS.keys) {
            assertNotEquals(reason, R.string.error_unexpected, invalidText(reason))
        }
    }

    @Test
    fun theCoresInvalidReasonsAreNotShownAsTheyCame() {
        val reason = InvalidReasons.SERVER_NOT_HTTPS
        assertEquals(R.string.invalid_server_https to emptyList<Any>(), errorText(MobileException.Invalid(reason)))
    }

    @Test
    fun anUnknownInvalidReasonIsUnexpectedAndStaysOffTheScreen() {
        assertEquals(R.string.error_unexpected to emptyList<Any>(), errorText(MobileException.Invalid("a reason no one mapped")))
    }

    @Test
    fun anExceptionWithoutATextOfItsOwnIsUnexpected() {
        assertEquals(R.string.error_unexpected to emptyList<Any>(), errorText(java.io.FileNotFoundException("/data/user/0/secret")))
    }
}
