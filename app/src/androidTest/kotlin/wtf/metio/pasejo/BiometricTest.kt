// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.os.CancellationSignal
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import wtf.metio.pasejo.core.DecryptionIdentity
import wtf.metio.pasejo.core.Device
import wtf.metio.pasejo.core.FileStores

/**
 * The age identity of both tiers opens only after the person authenticates
 * in the system prompt. A person at a phone with a secure lock screen runs
 * it with `-Pandroid.testInstrumentationRunnerArguments.biometric=true` and
 * authenticates whenever the prompt appears; otherwise every test skips.
 */
@RunWith(AndroidJUnit4::class)
class BiometricTest {
    private lateinit var dir: File
    private lateinit var keys: DeviceKeys

    @Before
    fun setUp() {
        assumeTrue(
            "needs a person at the phone",
            InstrumentationRegistry.getArguments().getString("biometric") == "true",
        )
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        dir = File(context.noBackupFilesDir, "biometric-keys").apply { deleteRecursively() }
        keys = DeviceKeys(dir, TEST_ALIAS_PREFIX)
    }

    @After
    fun tearDown() {
        if (::keys.isInitialized) keys.destroy()
        if (::dir.isInitialized) dir.deleteRecursively()
    }

    private fun authenticate(cipher: Cipher?): Cipher? {
        val done = CountDownLatch(1)
        var outcome: Result<Cipher?> = Result.failure(IllegalStateException("no answer"))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                Unlocker.authenticate(activity, cipher) {
                    outcome = it
                    done.countDown()
                }
            }
            assertTrue("nobody authenticated", done.await(PROMPT_SECONDS, TimeUnit.SECONDS))
        }
        return outcome.getOrThrow()
    }

    /** Whether `identity` opens a store file encrypted to the recipient the keys advertise. */
    private fun opensWhatTheRecipientReceives(identity: DecryptionIdentity): Boolean {
        val bytes = FileStores().create("probe", "Probe", "phone", keys.enrollmentIdentity())
        return FileStores().open("probe", "Probe", bytes, identity).label == "Probe"
    }

    @Test
    fun theHardwareTierOpensOnlyAfterAnAuthentication() {
        keys.create(Tier.HARDWARE, ::authenticate)
        // An earlier unlock of the phone opens the keys for the window too.
        Thread.sleep((DeviceKeys.AUTHENTICATION_WINDOW_SECONDS + 1) * 1000L)
        assertThrows(Exception::class.java) { keys.identity(null) }
        authenticate(null)
        assertTrue(opensWhatTheRecipientReceives(keys.identity(null)))
    }

    @Test
    fun theSealedTierOpensOnlyWithTheAuthenticatedCipher() {
        keys.create(Tier.SEALED, ::authenticate)
        assertThrows(Exception::class.java) { keys.identity(keys.unsealCipher()) }
        val cipher = authenticate(keys.unsealCipher())
        assertTrue(opensWhatTheRecipientReceives(keys.identity(cipher)))
    }

    @Test
    fun theSealedTierMovesAndLaterDropsItsClassicIdentityWithOneMorePromptEach() {
        keys.createClassic(Tier.SEALED)
        val classic = keys.recipient()
        val moved = keys.identities(authenticate(keys.unsealCipher()), ::authenticate)
        assertEquals(classic, moved.previous?.recipient())
        keys.retirePrevious()
        val dropped = keys.identities(authenticate(keys.unsealCipher()), ::authenticate)
        assertNull(dropped.previous)
        assertFalse(keys.retireDue)
        assertTrue(opensWhatTheRecipientReceives(keys.identity(authenticate(keys.unsealCipher()))))
    }

    @Test
    fun theSigningKeySignsWithoutAnAuthenticationInBothTiers() {
        for (tier in Tier.entries) {
            keys.create(tier, ::authenticate)
            // Past the hardware tier's window, so only keys free of the authentication requirement work.
            Thread.sleep((DeviceKeys.AUTHENTICATION_WINDOW_SECONDS + 1) * 1000L)
            Device.create("https://pasejo.example", "phone", keys.signer(), keys.enrollmentIdentity(), emptyList())
            keys.destroy()
        }
    }

    @Test
    fun anEd25519SigningKeyIsReplacedWithoutAPrompt() {
        for (tier in Tier.entries) {
            keys.createClassic(tier)
            keys.replaceSigningKey()
            assertFalse("$tier", keys.legacySigning)
            Device.create("https://pasejo.example", "phone", keys.signer(), keys.enrollmentIdentity(), emptyList())
            keys.destroy()
        }
    }

    /** What [MainActivity.confirm] answers while the activity goes through `then`, or `null` for no answer within `seconds`. */
    private fun confirmed(seconds: Long, then: (ActivityScenario<MainActivity>) -> Unit): Result<Unit>? {
        val done = CountDownLatch(1)
        var outcome: Result<Unit>? = null
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.confirm(R.string.change_confirm_subtitle) {
                    outcome = it
                    done.countDown()
                }
            }
            then(scenario)
            done.await(seconds, TimeUnit.SECONDS)
        }
        return outcome
    }

    @Test
    fun aChangeIsConfirmedByAnAuthentication() {
        assertTrue(confirmed(PROMPT_SECONDS) {}?.isSuccess == true)
    }

    private fun awaitFocus(scenario: ActivityScenario<MainActivity>, focused: Boolean) {
        val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(PROMPT_SECONDS)
        var current = !focused
        while (current != focused && SystemClock.elapsedRealtime() < deadline) {
            scenario.onActivity { current = it.hasWindowFocus() }
            if (current != focused) SystemClock.sleep(200)
        }
        assertEquals("window focus", focused, current)
    }

    @Test
    fun aClosedPromptIsACancel() {
        val done = CountDownLatch(1)
        var outcome: Result<Cipher?>? = null
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            awaitFocus(scenario, focused = true)
            lateinit var prompt: CancellationSignal
            scenario.onActivity { activity ->
                prompt = Unlocker.authenticate(activity, cipher = null) {
                    outcome = it
                    done.countDown()
                }
            }
            // Android loses a cancel that comes before it opened the prompt, which then takes the focus.
            awaitFocus(scenario, focused = false)
            prompt.cancel()
            assertTrue("no answer", done.await(PROMPT_SECONDS, TimeUnit.SECONDS))
        }
        assertTrue("$outcome", outcome?.exceptionOrNull() is AuthenticationCancelled)
    }

    @Test
    fun aRecreatedActivityGetsNoAnswer() {
        assertNull(confirmed(5) { it.recreate() })
    }

    private companion object {
        const val PROMPT_SECONDS = 60L
    }
}
