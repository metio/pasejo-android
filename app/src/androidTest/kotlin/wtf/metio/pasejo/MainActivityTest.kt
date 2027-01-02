// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.view.View
import android.view.WindowManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MainActivityTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @Test
    fun theSignInRedirectOpensThisBuildOnly() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val redirect = Intent(Intent.ACTION_VIEW, Uri.parse(MainActivity.REDIRECT))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        val handlers = context.packageManager.queryIntentActivities(redirect, PackageManager.ResolveInfoFlags.of(0))
            .map { it.activityInfo.packageName to it.activityInfo.name }
        assertEquals(listOf(context.packageName to MainActivity::class.java.name), handlers)
        assertEquals(context.packageName, MainActivity.REDIRECT_SCHEME)
    }

    @Test
    fun aFreshInstallationWelcomesAndKeepsScreenshotsOut() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val app = activity.application as PasejoApp
                assertNull(app.device)
                val flags = activity.window.attributes.flags
                assertTrue(flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
                assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, activity.window.decorView.importantForAutofill)
            }
            val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
            compose.onNodeWithText(context.getString(R.string.welcome_title)).assertIsDisplayed()
        }
    }

    @Test
    fun aPhoneWithoutAScreenLockGetsNoKeys() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        assumeFalse("the phone has a screen lock", context.getSystemService(KeyguardManager::class.java).isDeviceSecure)
        val app = context.applicationContext as PasejoApp
        assertThrows(NoScreenLockException::class.java) { app.create("https://pasejo.example") { it } }
        assertNull(app.keys.tier)
        assertNull(app.device)
    }

    @Test
    fun anEndedUnlockPeriodTellsTheOpenScreen() {
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as PasejoApp
        val told = java.util.concurrent.CountDownLatch(1)
        instrumentation.runOnMainSync {
            app.onChange = { told.countDown() }
            app.opened(1)
        }
        try {
            assertTrue("the screen was not told", told.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(!app.clock.open())
        } finally {
            instrumentation.runOnMainSync { app.onChange = null }
        }
    }

    /** A lock and a forgotten server reach a secret shown once although no screen is open. */
    @Test
    fun theAppTellsTheAdministrationOfALockAndAForgottenServer() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as PasejoApp
        assertNull("the phone has a server device", app.device)
        val desk = app.adminDesk
        fun reveal(): ByteArray = byteArrayOf(1, 2, 3).also { bytes ->
            desk.send(AdminEvent.Open(AdminSection.SCIM))
            desk.send { AdminEvent.Ask(AdminAction.CreateScimToken, it) }
            desk.send { AdminEvent.Answered(AdminAnswer.Secret(ShownSecret(SecretKind.SCIM_TOKEN, bytes, "t", copyAllowed = true)), it) }
        }
        instrumentation.runOnMainSync {
            try {
                val locked = reveal()
                val before = app.locks
                app.lock()
                assertEquals(before + 1, app.locks)
                assertEquals(listOf<Byte>(0, 0, 0), locked.toList())
                assertEquals(AdminPhase.Listing(AdminSection.SCIM, LostSecret(SecretKind.SCIM_TOKEN, "t")), desk.phase)
                app.forgetServer()
                assertEquals(AdminPhase.Closed, desk.phase)
            } finally {
                desk.send(AdminEvent.Forgotten)
            }
        }
    }

    @Test
    fun theFillActivityCannotBeStartedByOtherApps() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val info = context.packageManager.getActivityInfo(
            android.content.ComponentName(context, FillActivity::class.java),
            android.content.pm.PackageManager.ComponentInfoFlags.of(0),
        )
        assertTrue(!info.exported)
    }

    @Test
    fun nothingIsBackedUp() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val flags = context.applicationInfo.flags
        assertTrue(flags and android.content.pm.ApplicationInfo.FLAG_ALLOW_BACKUP == 0)
    }
}
