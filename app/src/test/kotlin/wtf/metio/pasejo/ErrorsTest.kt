// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import wtf.metio.pasejo.core.InvalidReason
import wtf.metio.pasejo.core.MobileException

class ErrorsTest {
    @Test
    fun everyReasonThisAppCanMeetHasATextOfItsOwn() {
        for (reason in InvalidReason.entries - InvalidReason.UNSUPPORTED) {
            assertNotEquals(reason.name, R.string.error_unexpected, invalidText(reason))
        }
    }

    @Test
    fun theCoresInvalidReasonsAreWordedByTheApp() {
        assertEquals(
            R.string.invalid_server_https to emptyList<Any>(),
            errorText(MobileException.Invalid(InvalidReason.SERVER_NOT_HTTPS)),
        )
    }

    @Test
    fun anExceptionWithoutATextOfItsOwnIsUnexpected() {
        assertEquals(R.string.error_unexpected to emptyList<Any>(), errorText(java.io.FileNotFoundException("/data/user/0/secret")))
    }
}
