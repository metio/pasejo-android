// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.app.PendingIntent
import android.content.Intent
import android.view.View
import android.view.autofill.AutofillId
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfferTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun theOfferIsOneDatasetThatAuthenticates() {
        val host = View(context)
        val targets = Targets(AutofillId.create(host, 1), AutofillId.create(host, 2), AutofillId.create(host, 3))
        val sender = PendingIntent.getActivity(
            context,
            0,
            Intent(context, FillActivity::class.java),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_CANCEL_CURRENT,
        ).intentSender
        assertNotNull(offer(context, targets, sender))
    }

    @Test
    fun aPasswordFieldDeclaresWhatToSave() {
        val host = View(context)
        val fields = SaveFields.of(Targets(AutofillId.create(host, 1), AutofillId.create(host, 2), null))
        assertNotNull(saveInfo(requireNotNull(fields)))
    }
}
