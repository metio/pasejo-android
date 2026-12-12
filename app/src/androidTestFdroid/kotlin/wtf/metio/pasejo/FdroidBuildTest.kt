// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The F-Droid flavor has no sign-up: nothing resolves, and neither the welcome screen nor the add-store sheet offers it. */
@RunWith(AndroidJUnit4::class)
class FdroidBuildTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun theSignUpActivityDoesNotResolve() {
        assertNull(context.packageManager.resolveActivity(Intent().setClassName(context, "wtf.metio.pasejo.hosted.SignUpActivity"), 0))
    }

    @Test
    fun theWelcomeAndTheAddStoreSheetOfferNoSignUp() {
        val app = context.applicationContext as PasejoApp
        assumeTrue("a fresh installation", app.device == null && app.vault.files.listed().isEmpty())
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.onNodeWithTag("add-store").assertIsDisplayed()
            compose.onNodeWithTag("sign-up").assertDoesNotExist()
            compose.onNodeWithTag("add-store").performClick()
            compose.waitUntil(5_000) {
                runCatching { compose.onNodeWithTag("add-store-server").assertIsDisplayed() }.isSuccess
            }
            compose.onNodeWithTag("add-store-sign-up").assertDoesNotExist()
        }
    }
}
