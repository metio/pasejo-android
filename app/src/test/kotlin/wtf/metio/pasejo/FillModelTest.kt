// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.FileRefusal
import wtf.metio.pasejo.core.FillMatch
import wtf.metio.pasejo.core.MobileException

class FillModelTest {
    private class FakeFillEnvironment(device: DeviceInterface?, override val browser: Boolean, vararg files: StoreFile) :
        FakePlatform(device, *files), FillEnvironment<String> {
        val delivered = mutableListOf<List<Pair<String, String>>>()
        var closed = false

        override fun verified(domain: String) = false
        override fun deliver(values: List<Pair<String, String>>) {
            delivered += values
        }
        override fun close() {
            closed = true
        }
    }

    private val targets = Targets("u", "p", "o")
    private val site = Caller("com.android.chrome", listOf("AB"), "bank.example", "https")

    private fun model(
        device: FakeDevice? = FakeDevice(),
        caller: Caller = site,
        browser: Boolean = true,
        vararg files: StoreFile,
        targets: Targets<String> = this.targets,
    ): Pair<FillModel<String>, FakeFillEnvironment> {
        val env = FakeFillEnvironment(device, browser, *files)
        return FillModel(env, targets, caller) to env
    }

    @Test
    fun withoutADeviceTheScreenCloses() {
        val (model, env) = model(device = null)
        model.start()
        assertTrue(env.closed)
    }

    @Test
    fun aBrowserWithoutADomainHasNothingToFill() {
        val (model, env) = model(caller = site.copy(webDomain = null))
        model.start()
        env.finishAll()
        assertEquals("text ${R.string.fill_nothing} []", model.ui.text)
        assertEquals(emptyList<Any>(), env.fake.queries)
    }

    @Test
    fun anOpenDeviceListsTheMatchesForTheSite() {
        val (model, env) = model()
        model.start()
        env.finishAll()
        assertEquals(listOf("bank.example"), model.ui.found?.request?.domains)
        assertEquals(listOf("mail"), model.ui.found?.matches?.map { it.name })
        assertEquals(0, env.authentications)
        assertEquals(emptyList<String>(), env.fake.outsideCalls)
    }

    @Test
    fun aClosedDeviceAuthenticatesBeforeTheQuery() {
        val (model, env) = model()
        env.periodOpen = false
        model.start()
        env.finishAll()
        assertEquals(1, env.authentications)
        assertTrue(env.periodOpen)
        assertEquals(1, env.fake.queries.size)
    }

    @Test
    fun aCancelledPromptShowsTheError() {
        val (model, env) = model()
        env.periodOpen = false
        env.authentication = Result.failure(SecurityException("cancelled"))
        model.start()
        env.finishAll()
        assertEquals("text ${R.string.error_unexpected} []", model.ui.text)
        assertEquals(emptyList<Any>(), env.fake.queries)
    }

    @Test
    fun choosingAMatchDeliversItsValues() {
        val (model, env) = model()
        model.start()
        env.finishAll()
        model.choose(match("mail"))
        env.finishAll()
        assertEquals(listOf(listOf("u" to "me", "p" to "hunter2", "o" to "123456")), env.delivered)
        assertEquals(1, env.saves)
    }

    @Test
    fun aRunningVerificationOfAnAuditTrailHoldsUpNoFill() {
        val (model, env) = model()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        try {
            AuditLane(executor, Runnable::run, env::save).run({
                started.countDown()
                release.await()
                env.fake.verifyAudit(AuditTab.ORGANIZATION)
            }) {}
            assertTrue(started.await(10, TimeUnit.SECONDS))
            model.start()
            env.finishAll()
            model.choose(match("mail"))
            env.finishAll()
            assertEquals(1, env.delivered.size)
            assertEquals(emptyList<AuditTab>(), env.fake.verified)
        } finally {
            release.countDown()
            executor.shutdown()
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS))
        }
        assertEquals(listOf(AuditTab.ORGANIZATION), env.fake.verified)
    }

    @Test
    fun aSecretThatAsksIsConfirmedFirst() {
        val (model, env) = model()
        model.start()
        env.finishAll()
        model.choose(match("bank", confirm = true))
        assertEquals("bank", model.ui.confirming?.name)
        assertTrue(env.queue.isEmpty())
        model.confirm()
        env.finishAll()
        assertNull(model.ui.confirming)
        assertEquals(listOf("bank"), env.fake.fills)
    }

    @Test
    fun aDismissedConfirmationFillsNothing() {
        val (model, env) = model()
        model.start()
        env.finishAll()
        model.choose(match("bank", confirm = true))
        model.dismiss()
        model.confirm()
        env.finishAll()
        assertEquals(emptyList<String>(), env.fake.fills)
    }

    @Test
    fun storesThatClosedMeanwhileFillNothing() {
        val (model, env) = model()
        model.start()
        env.finishAll()
        env.periodOpen = false
        model.choose(match("mail"))
        env.finishAll()
        assertEquals("text ${R.string.error_locked} []", model.ui.text)
        assertEquals(emptyList<String>(), env.fake.fills)
    }

    @Test
    fun aSecondTapWhileFillingFillsOnce() {
        val (model, env) = model()
        model.start()
        env.finishAll()
        model.choose(match("mail"))
        model.choose(match("mail"))
        env.finishAll()
        assertEquals(1, env.delivered.size)
    }

    @Test
    fun aCredentialWithNothingForTheFormSaysSo() {
        val (model, env) = model()
        env.fake.credential = Credential("", "", null, null)
        model.start()
        env.finishAll()
        model.choose(match("mail"))
        env.finishAll()
        assertEquals("text ${R.string.fill_empty} []", model.ui.text)
        assertEquals(emptyList<Any>(), env.delivered)
    }

    @Test
    fun theStoresAreCheckedInsideTheRequestWhileOthersRun() {
        val (model, env) = model()
        model.start()
        // Another screen's request, still running when the build finishes.
        env.background({ }) { }
        env.finish()
        env.finishAll()
        assertEquals(emptyList<String>(), env.fake.outsideCalls)
    }

    @Test
    fun valuesGoOnlyToFieldsTheFormHas() =
        assertEquals(
            listOf("p" to "hunter2"),
            fillValues(Targets(null, "p", "o"), Credential("me", "hunter2", null, null)),
        )

    private val personal = StoreFile("file-1", "content://personal", "Personal")

    private fun fileMatch(store: String, score: Double = 1.0) =
        FillMatch(store = store, storeLabel = "Personal", name = "bank", username = "file-user", url = null, exact = true, confirm = false, score = score)

    @Test
    fun fileStoresFillWithoutADevice() {
        val (model, env) = model(device = null, files = arrayOf(personal))
        env.periodOpen = false
        env.documents[personal.uri] = "bank=s3cret"
        env.core.matches = { listOf(fileMatch(it)) }
        model.start()
        env.finishAll()
        assertEquals(1, env.authentications)
        assertEquals(listOf("bank"), model.ui.found?.matches?.map { it.name })
        model.choose(model.ui.found!!.matches.single())
        env.finishAll()
        assertEquals(listOf("file-1" to "bank"), env.core.fills)
        assertEquals(listOf(listOf("u" to "file-user", "p" to "s3cret")), env.delivered)
    }

    @Test
    fun matchesFromTheDeviceAndTheFilesAreListedTogether() {
        val (model, env) = model(files = arrayOf(personal))
        env.periodOpen = false
        env.fake.unlocked = false
        env.documents[personal.uri] = "bank=s3cret"
        env.core.matches = { listOf(fileMatch(it, score = 0.5)) }
        model.start()
        env.finishAll()
        assertEquals(listOf("s1" to "mail", "file-1" to "bank"), model.ui.found?.matches?.map { it.store to it.name })
        model.choose(match("mail"))
        env.finishAll()
        assertEquals(listOf("mail"), env.fake.fills)
        assertEquals(emptyList<Pair<String, String>>(), env.core.fills)
    }

    @Test
    fun anEndedServerSessionDoesNotCloseTheStoreFilesBetweenQueryAndFill() {
        val device = FakeDevice().apply {
            signedIn = false
            unlocked = false
        }
        val (model, env) = model(device = device, files = arrayOf(personal))
        env.periodOpen = false
        env.documents[personal.uri] = "bank=s3cret"
        env.core.matches = { listOf(fileMatch(it)) }
        model.start()
        env.finishAll()
        assertEquals(listOf("bank"), model.ui.found?.matches?.map { it.name })
        model.choose(model.ui.found!!.matches.single())
        env.finishAll()
        assertEquals("the file's credential reaches the form; ui: ${model.ui.text}", listOf(listOf("u" to "file-user", "p" to "s3cret")), env.delivered)
    }

    @Test
    fun anUnlockThatOpensNothingFailsInsteadOfStartingAPeriod() {
        // The server session ended (12 hours after the sign-in) and there are no store files.
        val device = FakeDevice().apply {
            signedIn = false
            unlocked = false
        }
        val (model, env) = model(device = device)
        env.periodOpen = false
        model.start()
        env.finishAll()
        assertEquals(1, env.authentications)
        assertNull("the person learns why nothing opened, not an empty list for a site they hold a login for", model.ui.found)
        assertEquals("text ${R.string.error_not_signed_in} []", model.ui.text)
        assertEquals("no unlock period starts for stores that did not open", false, env.periodOpen)
    }

    @Test
    fun aFailedRestoreWithoutStoreFilesSaysSoInsteadOfClosing() {
        val (model, env) = model(device = null)
        env.restoreError = java.security.KeyStoreException("key store refused")
        model.start()
        assertEquals(false, env.closed)
        assertEquals("text ${R.string.restore_failed} [text ${R.string.error_unexpected} []]", model.ui.text)
    }

    @Test
    fun aFailedRestoreIsNamedBesideTheStoreFilesMatches() {
        val (model, env) = model(device = null, files = arrayOf(personal))
        env.restoreError = java.security.KeyStoreException("key store refused")
        env.periodOpen = false
        env.documents[personal.uri] = "bank=s3cret"
        env.core.matches = { listOf(fileMatch(it)) }
        model.start()
        env.finishAll()
        assertEquals(listOf("bank"), model.ui.found?.matches?.map { it.name })
        assertEquals("text ${R.string.stores_device_problem} [text ${R.string.error_unexpected} []]", model.ui.notice)
    }

    @Test
    fun theFillScreenNamesAServerThatFailedToOpenBesideTheFilesMatches() {
        val error = MobileException.Verification("the index rolled back")
        val device = FakeDevice().apply {
            unlocked = false
            unlockError = error
        }
        val (model, env) = model(device, files = arrayOf(personal))
        env.periodOpen = false
        env.documents[personal.uri] = "bank=s3cret"
        env.core.matches = { listOf(fileMatch(it)) }
        model.start()
        env.finishAll()
        assertEquals(listOf("bank"), model.ui.found?.matches?.map { it.name })
        assertEquals(env.text(R.string.stores_device_problem, env.describe(error)), model.ui.notice)
    }
    private val codeOnly = Targets<String>(null, null, "o")

    @Test
    fun aFormWithOnlyACodeFieldGetsTheTotpCode() {
        val (model, env) = model(targets = codeOnly)
        model.start()
        env.finishAll()
        model.choose(match("mail"))
        env.finishAll()
        assertEquals(listOf(listOf("o" to "123456")), env.delivered)
    }

    @Test
    fun aFormWithOnlyACodeFieldAndNoCodeSaysTheEntryHasNoValue() {
        val (model, env) = model(targets = codeOnly)
        env.fake.credential = Credential("me", "hunter2", null, null)
        model.start()
        env.finishAll()
        model.choose(match("mail"))
        env.finishAll()
        assertEquals("text ${R.string.fill_empty} []", model.ui.text)
        assertEquals(emptyList<Any>(), env.delivered)
    }

    /** A model over the store file [personal] holding `text`, listing its secret `bank` as an exact match. */
    private fun hotpFile(text: String, targets: Targets<String> = this.targets): Pair<FillModel<String>, FakeFillEnvironment> {
        val (model, env) = model(device = null, files = arrayOf(personal), targets = targets)
        env.periodOpen = false
        env.documents[personal.uri] = text
        env.core.matches = { listOf(fileMatch(it)) }
        model.start()
        env.finishAll()
        return model to env
    }

    private fun FillModel<String>.chooseBank(env: FakeFillEnvironment) {
        choose(ui.found!!.matches.single())
        env.finishAll()
    }

    @Test
    fun aHotpCodeIsFilledOnlyOnceItsAdvancedCounterIsWritten() {
        val (model, env) = hotpFile("bank=s3cret;#bank=4;")
        env.core.onCommit = {
            assertEquals("the document holds the advanced counter before the commit", "bank=s3cret;#bank=5;", env.documents[personal.uri])
            assertEquals("nothing reaches the form before the commit", emptyList<Any>(), env.delivered)
        }
        model.chooseBank(env)
        assertEquals(listOf(listOf("u" to "file-user", "p" to "s3cret", "o" to "code-4")), env.delivered)
        assertEquals(listOf("file-1"), env.core.commits)
    }

    @Test
    fun aFormWithOnlyACodeFieldGetsTheHotpCode() {
        val (model, env) = hotpFile("bank=s3cret;#bank=4;", codeOnly)
        model.chooseBank(env)
        assertEquals(listOf(listOf("o" to "code-4")), env.delivered)
        assertEquals("bank=s3cret;#bank=5;", env.documents[personal.uri])
    }

    @Test
    fun aFillWithoutAnExactHostLeavesTheHotpCounter() {
        val (model, env) = hotpFile("bank=s3cret;#bank=4;")
        env.core.exactFills = false
        model.chooseBank(env)
        assertEquals(listOf(listOf("u" to "file-user", "p" to "s3cret")), env.delivered)
        assertEquals("bank=s3cret;#bank=4;", env.documents[personal.uri])
        assertEquals(emptyList<String>(), env.docs.writes)
    }

    @Test
    fun aFormWithOnlyACodeFieldWithoutAnExactHostSaysTheEntryHasNoValue() {
        val (model, env) = hotpFile("bank=s3cret;#bank=4;", codeOnly)
        env.core.exactFills = false
        model.chooseBank(env)
        assertEquals("text ${R.string.fill_empty} []", model.ui.text)
        assertEquals(emptyList<Any>(), env.delivered)
    }

    @Test
    fun aHotpCodeWhoseWriteFailsIsNotFilled() {
        val (model, env) = hotpFile("bank=s3cret;#bank=4;")
        env.docs.writeError = java.io.IOException("provider gone")
        model.chooseBank(env)
        assertEquals(listOf(listOf("u" to "file-user", "p" to "s3cret")), env.delivered)
        assertEquals("bank=s3cret;#bank=4;", env.documents[personal.uri])
        assertEquals(emptyList<String>(), env.core.commits)
    }

    @Test
    fun aFormWithOnlyACodeFieldSaysWhyAnUnwrittenCodeStaysOut() {
        val (model, env) = hotpFile("bank=s3cret;#bank=4;", codeOnly)
        env.docs.writeError = java.io.IOException("provider gone")
        model.chooseBank(env)
        assertEquals(emptyList<Any>(), env.delivered)
        assertEquals("text ${R.string.fill_no_code} [${env.describe(java.io.IOException("provider gone"))}]", model.ui.text)
    }

    @Test
    fun aReadOnlyStoreFillsNoHotpCodeAndSaysWhy() {
        val (model, env) = hotpFile("bank=s3cret;#bank=4;", codeOnly)
        env.core.unwritable[personal.id] = "age1plugin-token"
        model.chooseBank(env)
        assertEquals(emptyList<Any>(), env.delivered)
        assertEquals(
            "text ${R.string.fill_no_code} [${env.describe(MobileException.File(FileRefusal.READ_ONLY))}]",
            model.ui.text,
        )
        assertEquals(emptyList<String>(), env.docs.writes)
    }

    @Test
    fun aDocumentThatMovedOnIsMergedWithTheKeyBeforeTheHotpCodeIsFilled() {
        val (model, env) = hotpFile("bank=s3cret;#bank=4;", codeOnly)
        env.documents[personal.uri] = "bank=s3cret;#bank=4;mail=x;"
        model.chooseBank(env)
        assertEquals("the merge needed the key", 2, env.authentications)
        assertEquals(listOf(listOf("o" to "code-4")), env.delivered)
        assertEquals("bank=s3cret;mail=x;#bank=5;", env.documents[personal.uri])
    }

    @Test
    fun storesThatLockDuringTheMergeFillNothing() {
        val (model, env) = hotpFile("bank=s3cret;#bank=4;")
        env.documents[personal.uri] = "bank=s3cret;#bank=4;mail=x;"
        env.authentication = Result.success {
            env.lock()
            unusedIdentity
        }
        model.chooseBank(env)
        assertEquals(emptyList<Any>(), env.delivered)
        assertEquals("text ${R.string.error_locked} []", model.ui.text)
    }

    @Test
    fun aHigherCounterFromAnotherDeviceFillsNoHotpCode() {
        val (model, env) = hotpFile("bank=s3cret;#bank=4;", codeOnly)
        env.documents[personal.uri] = "bank=s3cret;#bank=9;"
        model.chooseBank(env)
        assertEquals(emptyList<Any>(), env.delivered)
        assertEquals(
            "text ${R.string.fill_no_code} [${env.describe(MobileException.File(FileRefusal.HOTP_NOT_ADVANCED))}]",
            model.ui.text,
        )
        assertEquals("bank=s3cret;#bank=9;", env.documents[personal.uri])
    }

    @Test
    fun aHotpCodeWaitingForTheRepositoryIsNotFilled() {
        val env = FakeFillEnvironment(null, true)
        val (file, host) = env.repositoryStore("bank=s3cret;#bank=4;")
        val model = FillModel(env, codeOnly, site)
        env.periodOpen = false
        env.core.matches = { listOf(fileMatch(it)) }
        model.start()
        env.finishAll()
        host.offline = true
        model.choose(model.ui.found!!.matches.single())
        env.finishAll()
        assertEquals(emptyList<Any>(), env.delivered)
        assertEquals(
            "text ${R.string.fill_no_code} [${env.describe(MobileException.File(FileRefusal.HOTP_NOT_WRITTEN))}]",
            model.ui.text,
        )
        assertEquals("bank=s3cret;#bank=4;", host.bytes)
        assertEquals(file.id, env.core.fills.single().first)
    }

    @Test
    fun aHotpCodeIsFilledOnceThePushOfItsCounterIsAccepted() {
        val env = FakeFillEnvironment(null, true)
        val (_, host) = env.repositoryStore("bank=s3cret;#bank=4;")
        val model = FillModel(env, targets, site)
        env.periodOpen = false
        env.core.matches = { listOf(fileMatch(it)) }
        model.start()
        env.finishAll()
        model.choose(model.ui.found!!.matches.single())
        env.finishAll()
        assertEquals(listOf(listOf("u" to "file-user", "p" to "s3cret", "o" to "code-4")), env.delivered)
        assertEquals("bank=s3cret;#bank=5;", host.bytes)
    }

    @Test
    fun aServerStoreFillsWithoutTouchingTheStoreFiles() {
        val (model, env) = model(files = arrayOf(personal))
        env.documents[personal.uri] = "bank=s3cret;#bank=4;"
        model.start()
        env.finishAll()
        model.choose(match("mail"))
        env.finishAll()
        assertEquals(emptyList<String>(), env.docs.writes)
        assertEquals(listOf(listOf("u" to "me", "p" to "hunter2", "o" to "123456")), env.delivered)
    }
}
