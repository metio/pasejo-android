// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.MobileException

class MainModelTest {
    private val store = teamStore

    /** The main screen's environment over the shared fake app. */
    private class FakeEnvironment(device: DeviceInterface?, vararg files: StoreFile) : FakePlatform(device, *files), MainEnvironment {
        val copied = mutableListOf<String>()
        var createError: Throwable? = null
        var browseError: Throwable? = null
        val browsed = mutableListOf<String>()
        var resetInsideRequest: Boolean? = null

        override var restoreError: String? = null
        var restoreFails = false
        var restores = 0

        override fun restore() {
            restores++
            restoreError = if (restoreFails) "key store refused" else null
        }
        override var managed = ManagedConfig()
        override val keyTier: Tier? = Tier.HARDWARE
        override val supportedTier = Tier.HARDWARE
        override var chosenUnlockSeconds = 300
        override var setup = SetupValues("https://pasejo.example", "acme", "genesis", "")

        override fun unlockSeconds() = managed.unlockSeconds(chosenUnlockSeconds)
        var keysDeleted = false

        override fun reset() {
            keysDeleted = true
            device = null
            vault.forget()
        }
        var keysEnsured = 0
        var keysError: Throwable? = null
        override fun ensureKeys() {
            keysError?.let { throw it }
            keysEnsured++
        }
        override fun recipient() = "age1phone"
        override val deviceName = "Pixel 9a"
        override fun forgetServer() {
            resetInsideRequest = inRequest
            device = null
        }
        override fun browse(url: String) {
            browseError?.let { throw it }
            browsed += url
            savesBeforeBrowsing = saves
        }
        var savesBeforeBrowsing = -1
        override fun create(server: String): DeviceInterface = FakeDevice().also {
            it.connectError = createError
            device = it
        }
        override fun autofillMissing() = false
        override fun copy(value: String) {
            copied += value
        }
    }

    private fun model(device: FakeDevice? = FakeDevice(), vararg files: StoreFile): Pair<MainModel, FakeEnvironment> {
        val env = FakeEnvironment(device, *files)
        val model = MainModel(env)
        env.redraw = model::render
        return model to env
    }

    private fun MainModel.openEntryOf(name: String) {
        openStore(store)
        openEntry(name)
    }

    @Test
    fun aFreshInstallationWelcomes() {
        val (model, _) = model(device = null)
        model.render()
        assertEquals(Route.Welcome, model.ui.route)
    }

    @Test
    fun connectingShowsTheSetupWithTheSavedValuesAndGoesBack() {
        val (model, _) = model(device = null)
        model.render()
        model.connect()
        val route = model.ui.route as Route.Setup
        assertEquals(SetupField("https://pasejo.example"), route.server)
        assertEquals(SetupField("acme"), route.org)
        assertTrue(model.ui.navigable)
        model.back()
        assertEquals(Route.Welcome, model.ui.route)
    }

    @Test
    fun managedValuesFixTheSetupFields() {
        val (model, env) = model(device = null)
        env.managed = ManagedConfig(serverUrl = "https://policy.example")
        model.render()
        val route = model.ui.route as Route.Setup
        assertEquals(SetupField("https://policy.example", managed = true), route.server)
        assertEquals(false, route.cancellable)
        assertEquals(false, model.ui.navigable)
    }

    @Test
    fun anOpenDeviceShowsItsStores() {
        val (model, _) = model()
        model.render()
        assertTrue(model.ui.route is Route.Stores)
    }

    @Test
    fun aDeviceWithoutASessionAsksForSignIn() {
        val (model, env) = model()
        env.fake.signedIn = false
        model.render()
        assertEquals(Route.SignIn("https://pasejo.example"), model.ui.route)
    }

    @Test
    fun aRevealedValueIsShownOnItsEntry() {
        val (model, env) = model()
        model.openEntryOf("mail")
        model.reveal(store, "mail")
        env.finish()
        assertEquals(Shown.Value("hunter2\nuser: me"), model.ui.value)
        assertEquals(1, env.saves)
    }

    @Test
    fun anEndedUnlockPeriodHidesARevealedValue() {
        val (model, env) = model()
        model.openEntryOf("mail")
        model.reveal(store, "mail")
        env.finish()
        env.lock()
        // PasejoApp calls render through onChange when the period ends.
        model.render()
        assertEquals(Shown.Hidden, model.ui.value)
        assertTrue(model.ui.route is Route.Locked)
    }

    @Test
    fun goingBackDuringARevealLeavesTheEntryAndDropsTheValue() {
        val (model, env) = model()
        model.openEntryOf("mail")
        model.reveal(store, "mail")
        model.back()
        env.finishAll()
        assertEquals(Route.Entries(store), model.ui.route)
        assertEquals(Shown.Hidden, model.ui.value)
    }

    @Test
    fun aPolicyChangeDuringARequestAppliesOnceItFinished() {
        val (model, env) = model()
        model.openEntryOf("mail")
        model.reveal(store, "mail")
        env.managed = ManagedConfig(allowCopy = false)
        model.render()
        env.finishAll()
        assertEquals(false, (model.ui.route as Route.Entry).allowCopy)
    }

    @Test
    fun theDeviceIsNotReadOutsideARunningRequest() {
        val (model, env) = model()
        model.openEntryOf("mail")
        model.reveal(store, "mail")
        model.render()
        model.back()
        model.copyPassword(store, "mail")
        env.finishAll()
        assertEquals(emptyList<String>(), env.fake.outsideCalls)
    }

    @Test
    fun unlockingRunsAsARequestSoTheScreenWaitsForIt() {
        val (model, env) = model()
        env.periodOpen = false
        env.authentication = Result.success { unusedIdentity }
        model.render()
        env.finishAll()
        model.unlock()
        // The activity resumes when the system prompt closes.
        model.render()
        assertEquals(emptyList<String>(), env.fake.outsideCalls)
        env.finishAll()
        assertTrue(model.ui.route is Route.Stores)
    }

    @Test
    fun aCancelledPromptShowsTheError() {
        val (model, env) = model()
        env.periodOpen = false
        env.authentication = Result.failure(SecurityException("cancelled"))
        model.render()
        env.finishAll()
        model.unlock()
        assertEquals(Route.Failed("error cancelled"), model.ui.route)
    }

    @Test
    fun theLockedScreenShowsTheApprovalStatus() {
        val (model, env) = model()
        env.periodOpen = false
        model.render()
        val route = model.ui.route as Route.Locked
        assertEquals("pasejo org approve device-1 --fingerprint 'ABCD 1234' --org acme", route.command)
        env.finishAll()
        assertEquals(true, model.ui.lockStatus?.canUnlock)
    }

    @Test
    fun copyingThePasswordCopiesItsFirstLine() {
        val (model, env) = model()
        model.openEntryOf("mail")
        model.copyPassword(store, "mail")
        env.finishAll()
        assertEquals(listOf("hunter2"), env.copied)
    }

    @Test
    fun aCodeIsShownWithANewGeneration() {
        val (model, env) = model()
        model.openEntryOf("mail")
        model.showCode(store, "mail")
        env.finishAll()
        model.nextCode()
        env.finishAll()
        assertEquals("123456", model.ui.liveCode?.code)
        assertEquals(2, model.ui.codeGeneration)
    }

    @Test
    fun aFailedSetupForgetsTheDevice() {
        val (model, env) = model(device = null)
        env.createError = IllegalStateException("offline")
        model.create(SetupValues("https://pasejo.example", "acme", "genesis", ""))
        env.finishAll()
        assertEquals(null, env.device)
        assertEquals(Route.Failed("error offline"), model.ui.route)
    }

    @Test
    fun aRecreatedScreenWaitsForTheRequestOfTheOldOne() {
        val (old, env) = model()
        old.openEntryOf("mail")
        old.reveal(store, "mail")
        // Rotation: a new activity with its own model, on the same app.
        val recreated = MainModel(env)
        env.redraw = recreated::render
        recreated.render()
        assertEquals(emptyList<String>(), env.fake.outsideCalls)
        env.finishAll()
        assertTrue(recreated.ui.route is Route.Stores)
    }

    @Test
    fun withoutTheServerTheLockedScreenStillOffersUnlock() {
        val (model, env) = model()
        env.periodOpen = false
        env.fake.refreshError = MobileException.Network("unreachable")
        model.render()
        env.finishAll()
        assertEquals(true, model.ui.lockStatus?.canUnlock)
    }

    @Test
    fun otherFailuresOfTheCheckKeepUnlockClosed() {
        val (model, env) = model()
        env.periodOpen = false
        env.fake.refreshError = MobileException.Refused("removed")
        model.render()
        env.finishAll()
        assertEquals(false, model.ui.lockStatus?.canUnlock)
    }

    @Test
    fun aFailedSetupIsUndoneInsideItsRequest() {
        val (model, env) = model(device = null)
        env.createError = IllegalStateException("checkpoint mismatch")
        model.create(SetupValues("https://pasejo.example", "acme", "genesis", "key"))
        env.finishAll()
        assertEquals(true, env.resetInsideRequest)
        assertEquals(0, env.saves)
        assertEquals(false, env.keysDeleted)
    }

    @Test
    fun aLockWhileUnlockingClosesTheStoresAgain() {
        val (model, env) = model()
        env.periodOpen = false
        model.render()
        env.finishAll()
        model.unlock()
        // The screen turns off before the queued unlock ran.
        env.lock()
        env.finishAll()
        assertTrue(model.ui.route is Route.Failed)
        assertEquals(false, env.unlocked())
        assertEquals(false, env.fake.unlocked)
    }

    @Test
    fun anExpiredCodeIsHiddenWhileAnotherRequestRuns() {
        val (model, env) = model()
        model.openEntryOf("mail")
        model.showCode(store, "mail")
        env.finishAll()
        model.reveal(store, "mail")
        model.nextCode()
        assertEquals(null, model.ui.liveCode)
        assertEquals(Shown.Hidden, model.ui.code)
    }

    @Test
    fun signInOpensTheServersPage() {
        val (model, env) = model()
        env.fake.signedIn = false
        model.render()
        model.signIn()
        env.finishAll()
        assertEquals(listOf("https://pasejo.example/auth"), env.browsed)
        assertEquals(listOf<String>(), env.fake.outsideCalls)
    }

    @Test
    fun theSignInIsSavedBeforeTheBrowserOpens() {
        val (model, env) = model()
        env.fake.signedIn = false
        model.render()
        model.signIn()
        env.finishAll()
        assertEquals(1, env.savesBeforeBrowsing)
    }

    @Test
    fun aPhoneWithoutABrowserShowsAnError() {
        val (model, env) = model()
        env.fake.signedIn = false
        env.browseError = IllegalStateException("no browser")
        model.render()
        model.signIn()
        env.finishAll()
        assertEquals(Route.Failed("error no browser"), model.ui.route)
    }

    @Test
    fun aFailedRestoreCanBeRetried() {
        val (model, env) = model()
        env.restoreError = "key store refused"
        env.restoreFails = true
        model.render()
        assertEquals(Route.RestoreFailed("key store refused"), model.ui.route)
        model.retryRestore()
        env.finishAll()
        assertEquals(Route.RestoreFailed("key store refused"), model.ui.route)
        env.restoreFails = false
        model.retryRestore()
        env.finishAll()
        assertEquals(2, env.restores)
        assertTrue(model.ui.route !is Route.RestoreFailed)
    }

    @Test
    fun hidingDropsValuesAndCodes() {
        val (model, env) = model()
        model.openEntryOf("mail")
        model.reveal(store, "mail")
        env.finishAll()
        model.hide()
        assertEquals(MainUi(route = model.ui.route), model.ui)
    }

    private val personal = StoreFile("file-1", "content://personal", "Personal")
    private val work = StoreFile("file-2", "content://work", "Work")

    private fun FakeEnvironment.documents(vararg pairs: Pair<StoreFile, String>) = pairs.forEach { (file, text) -> documents[file.uri] = text }

    private fun MainModel.rows() = (ui.route as Route.Stores).stores

    @Test
    fun addingAFileCreatesTheKeysAndShowsTheCommandThatAddsThePhone() {
        val (model, env) = model(device = null)
        model.render()
        model.addFile()
        assertTrue(model.ui.route is Route.Busy)
        env.finishAll()
        assertEquals(1, env.keysEnsured)
        assertEquals(
            Route.AddFile("age1phone", "pasejo recipient add --public-key age1phone --name 'Pixel 9a'", null),
            model.ui.route,
        )
        assertTrue(model.ui.navigable)
        model.back()
        assertEquals(Route.Welcome, model.ui.route)
    }

    @Test
    fun aPhoneWithoutKeysCannotAddAFile() {
        val (model, env) = model(device = null)
        env.keysError = NoScreenLockException()
        model.addFile()
        env.finishAll()
        assertTrue(model.ui.route is Route.Failed)
    }

    @Test
    fun aChosenFileOpensIsListedAndStartsThePeriod() {
        val (model, env) = model(device = null)
        env.periodOpen = false
        env.documents(personal to "mail=hunter2")
        model.addFile()
        env.finishAll()
        model.fileChosen(personal.uri, "Personal")
        env.finishAll()
        assertEquals(listOf("Personal"), env.fileList.files.map { it.label })
        assertEquals(1, env.authentications)
        assertTrue(env.periodOpen)
        val row = model.rows().single()
        assertEquals("Personal", row.label)
        assertTrue(row.file)
        assertEquals(listOf("mail"), row.view?.secrets)
    }

    @Test
    fun aFileNotEncryptedToThePhoneKeepsTheScreenAndSaysWhatToDo() {
        val (model, env) = model(device = null)
        env.documents(personal to "old")
        env.core.refused += "old"
        model.addFile()
        env.finishAll()
        model.fileChosen(personal.uri, "Personal")
        env.finishAll()
        val route = model.ui.route as Route.AddFile
        assertEquals("text ${R.string.add_file_not_recipient} []", route.problem)
        assertEquals(emptyList<StoreFile>(), env.fileList.files)
    }

    @Test
    fun withOnlyFilesTheLockedScreenUnlocksThem() {
        val (model, env) = model(null, personal)
        env.periodOpen = false
        env.documents(personal to "mail=hunter2")
        model.render()
        assertEquals(Route.FilesLocked(Tier.HARDWARE), model.ui.route)
        model.unlock()
        env.finishAll()
        assertEquals(1, env.authentications)
        assertEquals(listOf("Personal"), model.rows().map { it.label })
        assertEquals(true, (model.ui.route as Route.Stores).canConnect)
    }

    @Test
    fun oneAuthenticationOpensTheFilesBeforeTheDevice() {
        val (model, env) = model(FakeDevice(), personal)
        env.periodOpen = false
        env.fake.unlocked = false
        env.documents(personal to "mail=hunter2")
        var filesOpenAtDeviceUnlock = -1
        env.fake.onUnlock = { filesOpenAtDeviceUnlock = env.core.opens }
        model.render()
        env.finishAll()
        model.unlock()
        env.finishAll()
        assertEquals(1, env.authentications)
        assertEquals(1, filesOpenAtDeviceUnlock)
        assertEquals(listOf("Team" to false, "Personal" to true), model.rows().map { it.label to it.file })
        assertEquals(false, (model.ui.route as Route.Stores).canConnect)
    }

    @Test
    fun aFileThatFailsDoesNotKeepTheOthersClosed() {
        val (model, env) = model(null, personal, work)
        env.periodOpen = false
        env.documents(work to "vpn=secret")
        model.render()
        model.unlock()
        env.finishAll()
        val rows = model.rows()
        assertEquals(listOf("Work", "Personal"), rows.map { it.label })
        assertEquals(null, rows[0].problem)
        assertEquals(null, rows[1].view)
        assertEquals("error content://personal", rows[1].problem)
    }

    @Test
    fun aDeviceThatFailsWhileFilesOpenIsNamedOnTheStores() {
        val (model, env) = model(FakeDevice(), personal)
        env.periodOpen = false
        env.fake.unlocked = false
        env.fake.unlockError = MobileException.Refused("removed")
        env.documents(personal to "mail=hunter2")
        model.render()
        env.finishAll()
        model.unlock()
        env.finishAll()
        val route = model.ui.route as Route.Stores
        assertEquals("error reason=removed", route.deviceProblem)
        assertEquals(listOf("Personal"), route.stores.map { it.label })
    }

    @Test
    fun withAFileAnUnapprovedDeviceCanStillUnlock() {
        val (model, env) = model(FakeDevice(), personal)
        env.periodOpen = false
        env.fake.refreshError = MobileException.Refused("removed")
        model.render()
        env.finishAll()
        assertEquals(true, model.ui.lockStatus?.canUnlock)
    }

    @Test
    fun aFileStoreIsReadLikeAnyOther() {
        val (model, env) = model(null, personal)
        env.periodOpen = false
        env.documents(personal to "mail=hunter2")
        model.render()
        model.unlock()
        env.finishAll()
        val view = requireNotNull(model.rows().single().view)
        model.openStore(view)
        model.openEntry("mail")
        model.reveal(view, "mail")
        env.finishAll()
        assertEquals(Shown.Value("hunter2"), model.ui.value)
        model.copyPassword(view, "mail")
        env.finishAll()
        assertEquals(listOf("hunter2"), env.copied)
    }

    @Test
    fun lockingClosesTheFiles() {
        val (model, env) = model(null, personal)
        env.documents(personal to "mail=hunter2")
        env.periodOpen = false
        model.render()
        model.unlock()
        env.finishAll()
        model.lock()
        assertEquals(false, env.core.unlocked())
        assertEquals(Route.FilesLocked(Tier.HARDWARE), model.ui.route)
    }

    @Test
    fun resetForgetsTheFilesAndWelcomesAgain() {
        val (model, env) = model(null, personal)
        env.documents(personal to "mail=hunter2")
        env.periodOpen = false
        model.render()
        model.unlock()
        env.finishAll()
        model.reset()
        env.finishAll()
        assertEquals(emptyList<StoreFile>(), env.fileList.files)
        assertEquals(false, env.core.unlocked())
        assertEquals(Route.Welcome, model.ui.route)
    }

    @Test
    fun aNewServerDeviceLocksTheOpenFiles() {
        val (model, env) = model(null, personal)
        env.documents(personal to "mail=hunter2")
        env.periodOpen = false
        model.render()
        model.unlock()
        env.finishAll()
        model.connect()
        model.create(SetupValues("https://pasejo.example", "acme", "genesis", ""))
        env.finishAll()
        assertEquals(false, env.core.unlocked())
        assertTrue(model.ui.route is Route.Locked)
    }
}
