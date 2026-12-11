// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.app.assist.AssistStructure
import android.content.Intent
import android.os.SystemClock
import android.view.autofill.AutofillManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import wtf.metio.pasejo.core.DecryptionIdentity
import wtf.metio.pasejo.core.FileStores
import wtf.metio.pasejo.core.FillRequest
import wtf.metio.pasejo.core.SaveOutcome
import wtf.metio.pasejo.core.generateSecret
import wtf.metio.pasejo.core.softwareXwing
import wtf.metio.pasejo.testapp.CodeActivity
import wtf.metio.pasejo.testapp.LoginActivity
import wtf.metio.pasejo.testapp.SearchActivity
import wtf.metio.pasejo.testapp.WebLoginActivity

/**
 * pasejo as the system's autofill service, against forms of another app
 * (the test APK). The device under test has no pasejo device set up, so a
 * chosen entry must fill nothing.
 */
@RunWith(AndroidJUnit4::class)
class AutofillTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val ui = UiDevice.getInstance(instrumentation)
    private val testPackage = instrumentation.context.packageName
    private val entry get() = instrumentation.targetContext.getString(R.string.autofill_entry)

    @Before
    fun noDevice() = assertNull((instrumentation.targetContext.applicationContext as PasejoApp).device)

    @After
    fun dismiss() {
        ui.pressBack()
    }

    /**
     * Starts the form and waits for its window, so a field found afterwards
     * belongs to it rather than to the form an earlier test left on screen.
     */
    private fun open(activity: Class<*>, extras: (Intent) -> Unit = {}) {
        val start = Intent().setClassName(testPackage, activity.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        extras(start)
        assertTrue("no window for ${activity.simpleName}", ui.performActionAndWait({ instrumentation.context.startActivity(start) }, Until.newWindow(), TIMEOUT))
        assertNotNull(ui.wait(Until.hasObject(By.pkg(testPackage).depth(0)), TIMEOUT))
        ui.waitForIdle()
    }

    private fun focus(description: String) {
        val field = ui.wait(Until.findObject(By.desc(description)), TIMEOUT)
        assertNotNull("no field $description", field)
        field.click()
    }

    /**
     * pasejo's entry on the login form. On a slow emulator a single focus
     * does not always bring up the suggestion, so the form opens again
     * before the entry counts as missing.
     */
    private fun loginEntry(): UiObject2? {
        repeat(ATTEMPTS) {
            open(LoginActivity::class.java)
            focus("username")
            ui.wait(Until.findObject(By.text(entry)), TIMEOUT)?.let { return it }
        }
        return null
    }

    @Test
    fun theFillScreenSurvivesARotation() {
        val context = instrumentation.targetContext
        val info = context.packageManager.getActivityInfo(
            android.content.ComponentName(context, FillActivity::class.java),
            android.content.pm.PackageManager.ComponentInfoFlags.of(0),
        )
        val rotation = android.content.pm.ActivityInfo.CONFIG_ORIENTATION or android.content.pm.ActivityInfo.CONFIG_SCREEN_SIZE
        assertEquals(rotation, info.configChanges and rotation)
    }

    @Test
    fun aLoginFormOffersPasejo() {
        assertNotNull("no autofill entry", loginEntry())
    }

    @Test
    fun choosingTheEntryWithoutDeviceFillsNothing() {
        val offered = loginEntry()
        assertNotNull("no autofill entry", offered)
        offered!!.click()
        // The fill activity opens and, without a device, finishes at once.
        assertNotNull(ui.wait(Until.hasObject(By.desc("username")), TIMEOUT))
        ui.waitForIdle()
        // Accessibility reports an empty field as no text or as its hint.
        assertTrue(ui.findObject(By.desc("username")).text in setOf(null, "", "Username"))
        assertTrue(ui.findObject(By.desc("password")).text in setOf(null, "", "Password"))
    }

    /** What became of a login typed into the form. */
    private sealed interface Submission {
        data object Offered : Submission
        data object NotOffered : Submission
        data object SessionLost : Submission
    }

    /**
     * Types a login into the form and ends it, until Android offered to
     * save it or ended a session that held it without an offer. Android
     * can drop the autofill session of an open form on its own, as it does
     * for every session when it resets its autofill services, and a
     * dropped session ends without an offer whatever pasejo answered. Only
     * a session that held the typed login up to the end of the form
     * counts, so a dropped one closes the form and starts it over.
     */
    private fun submitLogin(): Submission {
        repeat(ATTEMPTS) {
            assertNotNull("no autofill entry", loginEntry())
            ui.findObject(By.desc("username")).text = LOGIN.first
            ui.findObject(By.desc("password")).text = LOGIN.second
            val submitted = submit()
            if (submitted != Submission.SessionLost) return submitted
            repeat(LAYERS) { if (ui.hasObject(FORM)) back() }
        }
        return Submission.SessionLost
    }

    /**
     * Ends the login form with the back key, pressed only while the
     * system still holds the session with the typed login.
     */
    private fun submit(): Submission {
        if (!until { holdsLogin() }) return Submission.SessionLost
        repeat(LAYERS) {
            if (!ui.hasObject(FORM) || ui.hasObject(SAVE_BUTTON)) return@repeat
            if (!holdsLogin()) return Submission.SessionLost
            back()
        }
        assertTrue("the back key left the login form open", ui.wait(Until.gone(FORM), TIMEOUT))
        if (!ui.wait(Until.hasObject(SAVE_BUTTON), TIMEOUT)) return Submission.NotOffered
        return Submission.Offered
    }

    /**
     * Presses the back key once and waits until it closed something: the
     * keyboard, the autofill suggestions or the form itself.
     */
    private fun back() {
        val before = screen()
        ui.pressBack()
        assertTrue("the back key closed nothing", until { !ui.hasObject(FORM) || screen() != before })
    }

    /**
     * The kinds and titles of the windows on screen, and whether the
     * keyboard shows. The windows accessibility lists do not always change
     * when the keyboard closes, so the input method service tells.
     */
    private fun screen(): Pair<Set<Pair<Int, String?>>, Boolean> =
        instrumentation.uiAutomation.windows.map { it.type to it.title?.toString() }.toSet() to
            ("mInputShown=true" in shell("dumpsys input_method"))

    /**
     * Whether the system's autofill session of the login form holds the
     * typed login. `dumpsys autofill` lists each value by its length only.
     * What pasejo answered stays out of the check, so a response without
     * a save still ends as no offer.
     */
    private fun holdsLogin(): Boolean = shell("dumpsys autofill")
        .split(SESSION)
        .drop(1)
        .map { it.substringBefore("\n    Clients:") }
        .any { session ->
            "${LoginActivity::class.java.name}}" in session &&
                "mDestroyed: false" in session &&
                "value=${LOGIN.first.length}_chars]" in session &&
                "value=${LOGIN.second.length}_chars]" in session
        }

    /** Whether `condition` holds within [TIMEOUT]. */
    private fun until(condition: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + TIMEOUT
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return true
            SystemClock.sleep(POLL)
        }
        return condition()
    }

    /**
     * Accepts the save dialog through its accessibility node and returns
     * [screen] once it appears, or `null` when the dialog went away
     * without opening it. The click is an accessibility action on the
     * button, so it does not depend on where the dialog is while it slides
     * in, and the dialog is accepted as soon as it exists, well inside the
     * time the system keeps it. A button still on screen after the action
     * means the dialog was not ready for it, so the action is repeated.
     */
    private fun acceptSave(screen: androidx.test.uiautomator.BySelector): UiObject2? {
        val deadline = SystemClock.uptimeMillis() + TIMEOUT
        while (SystemClock.uptimeMillis() < deadline) {
            if (!clickSave()) return ui.wait(Until.findObject(screen), ABSENCE)
            ui.wait(Until.findObject(screen), SETTLE)?.let { return it }
        }
        return null
    }

    /** Performs the click action on the dialog's accept button; `false` when the dialog shows none. */
    private fun clickSave(): Boolean = instrumentation.uiAutomation.windows
        .mapNotNull { it.root }
        .flatMap { it.findAccessibilityNodeInfosByViewId("android:id/autofill_save_yes") }
        .any { it.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) }

    @Test
    fun aSubmittedLoginIsOfferedToPasejoAndNeedsAStoreFile() {
        val app = instrumentation.targetContext.applicationContext as PasejoApp
        assertTrue("store files are listed on the device under test", app.vault.files.listed().isEmpty())
        val pasejo = instrumentation.targetContext.packageName
        val message = instrumentation.targetContext.getString(R.string.save_no_store_file)
        var screen: UiObject2? = null
        // A save dialog that closes without opening pasejo's screen is
        // offered again by submitting the login anew.
        for (attempt in 1..ATTEMPTS) {
            val submitted = submitLogin()
            assertNotEquals("the system kept no autofill session with the typed login", Submission.SessionLost, submitted)
            assertEquals("Android offered no save", Submission.Offered, submitted)
            screen = acceptSave(By.pkg(pasejo).text(message))
            if (screen != null) break
            ui.pressBack()
        }
        assertNotNull("no save screen", screen)
        ui.findObject(By.pkg(pasejo).text(instrumentation.targetContext.getString(android.R.string.cancel))).click()
        assertTrue(ui.wait(Until.gone(By.pkg(pasejo).text(message)), TIMEOUT))
    }

    /**
     * pasejo's entry on the form with only a code field, opened again as
     * [loginEntry] does when a slow emulator misses the first focus.
     */
    private fun codeEntry(): UiObject2? {
        repeat(ATTEMPTS) {
            open(CodeActivity::class.java)
            focus("code")
            ui.wait(Until.findObject(By.text(entry)), TIMEOUT)?.let { return it }
        }
        return null
    }

    @Test
    fun aFormWithOnlyACodeFieldOffersPasejo() {
        assertNotNull("no autofill entry on the code form", codeEntry())
    }

    @Test
    fun choosingTheEntryOnACodeFormWithoutDeviceFillsNothing() {
        val offered = codeEntry()
        assertNotNull("no autofill entry on the code form", offered)
        offered!!.click()
        assertNotNull(ui.wait(Until.hasObject(By.desc("code")), TIMEOUT))
        ui.waitForIdle()
        assertTrue(ui.findObject(By.desc("code")).text in setOf(null, "", "Code"))
    }

    /**
     * The caller [FillActivity] reads from the structure the system hands
     * it when pasejo's entry is chosen on a form reporting `page`. The
     * system can still hold the suggestions of the form that was on screen
     * before, and choosing one of those starts the fill screen with that
     * form's structure, which reports no page. Only a structure of the web
     * form counts; any other closes the screen and tries again.
     *
     * The structure is read on the main thread before [FillActivity]'s
     * `onCreate`. The test and the activity share the intent and with it
     * one [AssistStructure], whose views arrive over binder on the first
     * read, and the structure counts as complete from the moment that read
     * starts. A read on the test thread while the activity's own read is
     * still under way therefore sees no windows at all.
     */
    private fun callerOn(page: String): Caller? {
        val seen = AtomicReference<Seen>()
        val monitor = ActivityLifecycleCallback { activity, stage ->
            if (activity is FillActivity && stage == Stage.PRE_ON_CREATE) {
                val structure = structureOf(activity.intent)
                seen.set(Seen(structure?.activityComponent?.className, structure?.let { Forms.read(instrumentation.targetContext, it)?.caller }))
            }
        }
        ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(monitor)
        try {
            repeat(ATTEMPTS) {
                seen.set(null)
                open(WebLoginActivity::class.java) { it.putExtra(WebLoginActivity.EXTRA_PAGE, page) }
                focus("username")
                val offered = ui.wait(Until.findObject(By.text(entry)), TIMEOUT) ?: return@repeat
                offered.click()
                if (!until { seen.get() != null }) return@repeat
                seen.get().takeIf { it.activity == WebLoginActivity::class.java.name }?.let { return it.caller }
            }
        } finally {
            ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(monitor)
        }
        fail("no structure of the web form for $page")
        return null
    }

    /** The activity a fill screen's structure belongs to and the caller read from it. */
    private class Seen(val activity: String?, val caller: Caller?)

    private fun structureOf(intent: Intent): AssistStructure? =
        intent.getParcelableExtra(AutofillManager.EXTRA_ASSIST_STRUCTURE, AssistStructure::class.java)

    /**
     * Android derives the web scheme from the page a form reports, and a
     * page reported without a scheme leaves it unknown. A browser's request
     * carries the scheme, so the core refuses a credential stored for
     * https on a page on http and fills it on the others.
     */
    @Test
    fun aWebPageReportsItsSchemeAndAPlainTextPageGetsNoCredentialStoredForHttps() {
        val core = FileStores()
        val identity = DecryptionIdentity.postQuantum(softwareXwing(generateSecret()))
        val created = core.create("s", "Saved", "test", identity)
        core.setSecret("s", "bank", "pw\nurl: https://bank.example")
        core.committed("s", (core.save("s", created, identity) as SaveOutcome.Write).bytes)
        val cases = listOf(
            Triple("http://bank.example/login", "http", emptyList()),
            Triple("https://bank.example/login", "https", listOf("bank")),
            Triple("bank.example", null, listOf("bank")),
        )
        for ((page, scheme, found) in cases) {
            val caller = callerOn(page)
            assertEquals(page, "bank.example", caller?.webDomain)
            assertEquals(page, scheme, caller?.webScheme)
            val request = Requests.build(caller!!, browser = true) { true }
            assertEquals(page, FillRequest(listOf("bank.example"), scheme, null), request)
            assertEquals(page, found, core.query(request!!, null).matches.map { it.name })
            ui.pressBack()
        }
    }

    @Test
    fun aFormWithoutLoginFieldsOffersNothing() {
        assertNotNull("no autofill entry on the control form", loginEntry())
        open(SearchActivity::class.java)
        focus("search")
        assertNull(ui.wait(Until.findObject(By.text(entry)), ABSENCE))
    }

    @Test
    fun pasejoOffersNothingOnItsOwnScreens() {
        assertNotNull("no autofill entry on the control form", loginEntry())
        instrumentation.targetContext.startActivity(
            Intent(instrumentation.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        val pasejo = instrumentation.targetContext.packageName
        val add = instrumentation.targetContext.getString(R.string.action_add_store)
        val welcome = ui.wait(Until.findObject(By.pkg(pasejo).text(add)), TIMEOUT)
        assertNotNull("no welcome screen", welcome)
        welcome.click()
        val connect = instrumentation.targetContext.getString(R.string.add_store_server)
        val server = ui.wait(Until.findObject(By.pkg(pasejo).text(connect)), TIMEOUT)
        assertNotNull("no add-store sheet", server)
        server.click()
        val field = ui.wait(Until.findObject(By.pkg(pasejo).clazz("android.widget.EditText")), TIMEOUT)
        assertNotNull(field)
        field.click()
        assertNull(ui.wait(Until.findObject(By.text(entry)), ABSENCE))
    }

    companion object {
        private const val TIMEOUT = 10_000L
        private const val ABSENCE = 3_000L
        private const val ATTEMPTS = 3
        private const val SETTLE = 300L
        private const val POLL = 100L
        private const val LAYERS = 4
        private val LOGIN = "me" to "hunter2"
        private val SAVE_BUTTON = By.res("android", "autofill_save_yes")
        private val FORM = By.pkg(InstrumentationRegistry.getInstrumentation().context.packageName).depth(0)
        private val SESSION = Regex("\n    #\\d+\n")
        private var previous = ""
        private var previousLogLevel = ""

        private fun shell(command: String): String =
            UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).executeShellCommand(command).trim()

        /**
         * The user the tests run as. The `settings` command addresses the
         * foreground user unless told otherwise, and in a work profile that
         * is the personal profile, whose autofill service the tests must
         * leave alone.
         */
        private val user get() = android.os.Process.myUid() / PER_USER_RANGE
        private const val PER_USER_RANGE = 100_000

        /** Puts `value` back into the setting `name`, or removes it where it was unset. */
        private fun putBack(name: String, value: String, options: String = "") {
            if (value.isEmpty() || value == "null") shell("settings $options delete $name") else shell("settings $options put $name $value")
        }

        /**
         * pasejo stays the autofill service for the whole class, and the
         * tests start only once the system's autofill manager reports
         * pasejo's service enabled. The autofill log level is debug, the
         * default of debuggable builds, under which `dumpsys autofill`
         * lists the length of each value a session holds and logcat carries
         * the system's debug messages about sessions.
         */
        @BeforeClass
        @JvmStatic
        fun usePasejo() {
            val target = InstrumentationRegistry.getInstrumentation().targetContext
            previousLogLevel = shell("settings get global autofill_logging_level")
            shell("cmd autofill set log_level debug")
            previous = shell("settings --user $user get secure autofill_service")
            shell("settings --user $user put secure autofill_service ${target.packageName}/${PasejoAutofillService::class.java.name}")
            val autofill = target.getSystemService(AutofillManager::class.java)
            val deadline = SystemClock.uptimeMillis() + TIMEOUT
            while (!autofill.hasEnabledAutofillServices() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(100)
            assertTrue("pasejo is not the autofill service", autofill.hasEnabledAutofillServices())
        }

        @AfterClass
        @JvmStatic
        fun restore() {
            putBack("secure autofill_service", previous, "--user $user")
            putBack("global autofill_logging_level", previousLogLevel)
        }
    }
}
