// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.content.pm.PackageManager
import android.os.SystemClock
import android.view.autofill.AutofillManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The phone's own answers about autofill, read the way the app reads them. */
@RunWith(AndroidJUnit4::class)
class AutofillSettingsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val autofill = target.getSystemService(AutofillManager::class.java)
    private var previous = ""

    // The settings command addresses the foreground user unless told
    // otherwise, which in a work profile is the personal profile.
    private val user = android.os.Process.myUid() / 100_000

    private fun shell(command: String): String = UiDevice.getInstance(instrumentation).executeShellCommand(command).trim()

    private fun waitFor(active: Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (autofill.hasEnabledAutofillServices() != active && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(100)
    }

    @Before
    fun remember() {
        previous = shell("settings --user $user get secure autofill_service")
    }

    @After
    fun restore() {
        if (previous.isEmpty() || previous == "null") {
            shell("settings --user $user delete secure autofill_service")
        } else {
            shell("settings --user $user put secure autofill_service $previous")
        }
    }

    @Test
    fun pasejoAsTheServiceReadsActive() {
        shell("settings --user $user put secure autofill_service ${target.packageName}/${PasejoAutofillService::class.java.name}")
        waitFor(active = true)
        val reading = AutofillSettings.service(target)
        assertEquals(AutofillReading(supported = true, active = true, another = false), reading)
        assertEquals(AutofillStatus(ServiceStatus.Active, ChromeStatus.Absent), autofillStatus(reading))
    }

    /**
     * Without pasejo the step is choosing it. Whether another service is
     * reported depends on the image: after the setting is removed the
     * system may fall back to a default service.
     */
    @Test
    fun withoutPasejoTheStepIsChoosingIt() {
        shell("settings --user $user delete secure autofill_service")
        waitFor(active = false)
        val reading = AutofillSettings.service(target)
        assertEquals(AutofillReading(supported = true, active = false, another = reading.another), reading)
        assertEquals(AutofillStep.ChooseService(another = reading.another), autofillStatus(reading).step)
    }

    @Test
    fun everyInstalledChromeChannelIsAsked() {
        val installed = CHROME_CHANNELS.filter {
            try {
                target.packageManager.getApplicationInfo(it, 0).enabled
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        }
        val readings = AutofillSettings.chrome(target)
        assertEquals(installed, readings.map { it.packageName })
        assertFalse(readings.any { it.packageName !in CHROME_CHANNELS })
    }

    /**
     * Chrome from release 135 on answers through its provider; an image
     * without Chrome, or with an older one, skips this test.
     */
    @Test
    fun aCurrentChromeAnswersItsSetting() {
        val chrome = try {
            target.packageManager.getPackageInfo(CHROME, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
        assumeTrue("Chrome is not installed", chrome != null && chrome.applicationInfo?.enabled == true)
        val major = chrome!!.versionName.orEmpty().substringBefore('.').toIntOrNull() ?: 0
        assumeTrue("Chrome ${chrome.versionName} predates the settings provider", major >= 135)
        val reading = AutofillSettings.chrome(target).single { it.packageName == CHROME }
        assertNotEquals(ChromeMode.UNKNOWN, reading.mode)
    }

    private companion object {
        const val CHROME = "com.android.chrome"
    }
}
