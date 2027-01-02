// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import wtf.metio.pasejo.core.FoundingRefusal
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.hosted.SignUpModel
import wtf.metio.pasejo.hosted.SignUpUi

/** The steps around a founding that a real server does not bring about at will. */
class SignUpFoundingTest {
    private val device = FakeDevice().apply { organization = null }
    private val phone = SignUpPhone("https://pasejo.example").also { it.device = device }
    private val model = SignUpModel(phone)

    @Test
    fun aClockThatWasSetBackReturnsToTheFormWithTheName() {
        device.waitingFounding = "acme"
        val error = MobileException.Founding(FoundingRefusal.CLOCK_SET_BACK)
        device.finishErrors += error
        model.render()
        model.finishFounding()
        assertEquals(SignUpUi.Found("acme", phone.describe(error), device.founding), model.ui)
        model.found("acme")
        assertEquals(SignUpUi.Done("acme", SignUpModel.PASSKEYS), model.ui)
    }

    @Test
    fun anOrganizationThatExistsIsDoneAlthoughTheSaveAfterItFailed() {
        phone.saves += listOf(null, IOException("disk full"))
        model.render()
        model.found("acme")
        assertEquals(SignUpUi.Done("acme", SignUpModel.PASSKEYS), model.ui)
        assertEquals(1, phone.locks)
    }

    @Test
    fun whetherTheAccountMayFoundIsAskedOnlyOnceNoFoundingWaits() {
        device.waitingFounding = "acme"
        device.finishErrors += MobileException.Network("offline")
        device.finishErrors += MobileException.Refused("no founding")
        model.render()
        assertEquals(SignUpUi.FoundingWaits("acme", null), model.ui)
        model.finishFounding()
        model.resumed()
        assertEquals(SignUpUi.FoundingWaits("acme", phone.describe(MobileException.Network("offline"))), model.ui)
        assertEquals(0, device.foundingAsked)
        model.finishFounding()
        assertEquals(SignUpUi.Found("acme", phone.describe(MobileException.Refused("no founding")), device.founding), model.ui)
        assertEquals(1, device.foundingAsked)
        assertNull(device.waitingFounding)
    }
}
