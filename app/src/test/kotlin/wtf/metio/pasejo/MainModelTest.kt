// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.InvalidReason
import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.Enrollment
import wtf.metio.pasejo.core.FilePasskey
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.PasskeyRefusal
import wtf.metio.pasejo.core.PolicyDenial
import wtf.metio.pasejo.core.PolicyReason
import wtf.metio.pasejo.core.PolicySource
import wtf.metio.pasejo.core.ServerInfo

class MainModelTest {
    private val store = teamStore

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
        assertEquals(Route.Entries(store, Edits.Commits), model.ui.route)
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
        env.finishAll()
        assertEquals(Route.Failed("text ${R.string.error_unexpected} []"), model.ui.route)
    }

    @Test
    fun theLockedScreenShowsTheApprovalStatus() {
        val (model, env) = model()
        env.periodOpen = false
        model.render()
        val route = model.ui.route as Route.Locked
        assertEquals("pasejo org approve device-1 --fingerprint '$FAKE_CODE' --org acme", route.command)
        assertEquals(FAKE_FINGERPRINT, route.fingerprint)
        assertEquals(FAKE_CODE, route.code)
        assertEquals(approvalLink("acme", "device-1", FAKE_FINGERPRINT), route.link)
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
        assertEquals(Route.Failed("text ${R.string.error_unexpected} []"), model.ui.route)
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
    fun onlyADeviceTheServerHasNotMadeActiveShowsHowToApproveIt() {
        val (model, env) = model()
        env.periodOpen = false
        model.render()
        assertEquals("the check has not answered yet", null, model.ui.lockStatus)
        env.finishAll()
        assertEquals(false, model.ui.lockStatus?.approval)
        env.fake.orgActive = false
        env.fake.enrollment = Enrollment(pending = true, active = false)
        model.render()
        env.finishAll()
        assertEquals(true, model.ui.lockStatus?.approval)
        env.fake.refreshError = MobileException.Network("unreachable")
        model.render()
        env.finishAll()
        assertEquals("without the server the approval may still be needed", true, model.ui.lockStatus?.approval)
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
    fun aServerSigningInWithPasskeysOnlyIsSetUp() {
        val (model, env) = model(device = null)
        env.createInfo = ServerInfo("1", "key", oidc = false, passkeys = true)
        model.create(SetupValues("https://pasejo.example", "acme", "genesis", ""))
        env.finishAll()
        assertNotNull(env.device)
        assertFalse(model.ui.route is Route.Failed)
    }

    @Test
    fun aServerWithoutSignInIsNotSetUp() {
        val (model, env) = model(device = null)
        env.createInfo = ServerInfo("1", "key", oidc = false, passkeys = false)
        model.create(SetupValues("https://pasejo.example", "acme", "genesis", ""))
        env.finishAll()
        assertEquals(null, env.device)
        assertEquals(true, env.resetInsideRequest)
        assertEquals(0, env.saves)
        assertEquals(Route.Failed("text ${R.string.error_no_sign_in} [https://pasejo.example]"), model.ui.route)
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
    fun signInOnAServerWithPasskeysOnlyOpensItsPage() {
        val (model, env) = model()
        env.fake.signedIn = false
        env.fake.info = ServerInfo("1", "key", oidc = false, passkeys = true)
        model.render()
        model.signIn()
        env.finishAll()
        assertEquals(listOf("https://pasejo.example/auth"), env.browsed)
    }

    @Test
    fun signInOnAServerThatNoLongerOffersOneSaysSo() {
        val (model, env) = model()
        env.fake.signedIn = false
        env.fake.info = ServerInfo("1", "key", oidc = false, passkeys = false)
        model.render()
        model.signIn()
        env.finishAll()
        assertEquals(emptyList<String>(), env.browsed)
        assertEquals(Route.Failed("text ${R.string.error_no_sign_in} [https://pasejo.example]"), model.ui.route)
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
        assertEquals(Route.Failed("text ${R.string.error_unexpected} []"), model.ui.route)
    }

    private fun passkey(name: String, user: String = "me", rpId: String = "pasejo.example") = FilePasskey(name, rpId, user, user, "AQ", algorithm = -7, postQuantum = false)

    /** A signed-out device beside an open store file that holds `passkeys` for its server. */
    private fun withPasskeys(vararg passkeys: FilePasskey): Pair<MainModel, FakeEnvironment> {
        val (model, env) = model(FakeDevice(), personal)
        env.documents[personal.uri] = "mail=pw"
        env.periodOpen = false
        model.render()
        env.finishAll()
        model.unlock()
        env.finishAll()
        env.core.passkeys[personal.id] = passkeys.toList()
        env.fake.signedIn = false
        env.fake.info = ServerInfo("1", "key", oidc = true, passkeys = true)
        model.render()
        assertTrue("${model.ui.route}", model.ui.route is Route.Stores)
        return model to env
    }

    private val notAccepted = MobileException.Passkey(PasskeyRefusal.NOT_ACCEPTED)
    private val browserSignIn = Route.BrowserSignIn("https://pasejo.example")

    @Test
    fun aRefusedPasskeyLeadsToTheBrowserOnceThePersonContinues() {
        val (model, env) = withPasskeys(passkey("only"))
        env.passkeyRefusals["only"] = notAccepted
        model.signIn()
        env.finishAll()
        assertEquals(browserSignIn, model.ui.route)
        assertTrue(model.ui.navigable)
        assertEquals("nothing opens before the person continues", emptyList<String>(), env.browsed)
        model.render()
        assertEquals("a redraw keeps the step", browserSignIn, model.ui.route)
        val saves = env.saves
        model.continueInBrowser()
        env.finishAll()
        assertEquals(listOf("https://pasejo.example/auth"), env.browsed)
        assertEquals("the pending sign-in is saved first", saves + 1, env.savesBeforeBrowsing)
        model.render()
        assertTrue("${model.ui.route}", model.ui.route is Route.Stores)
        assertEquals(emptyList<String>(), env.fake.outsideCalls)
    }

    @Test
    fun aRedrawAskedForDuringTheAuthenticationKeepsTheBrowserStep() {
        val (model, env) = withPasskeys(passkey("only"))
        env.passkeyRefusals["only"] = notAccepted
        model.signIn()
        model.render()
        env.finishAll()
        assertEquals(browserSignIn, model.ui.route)
    }

    @Test
    fun aSecondPasskeyOfTheAccountSignsInWithoutABrowser() {
        val (model, env) = withPasskeys(passkey("old"), passkey("new"))
        env.passkeyRefusals["old"] = notAccepted
        val authentications = env.authentications
        model.signIn()
        env.finishAll()
        assertEquals(listOf("old", "new"), env.passkeysTried)
        assertEquals(authentications + 1, env.authentications)
        assertTrue(env.fake.signedIn)
        assertEquals(emptyList<String>(), env.browsed)
        assertTrue("${model.ui.route}", model.ui.route is Route.Locked)
    }

    @Test
    fun aPasskeyOfAnotherAccountIsNotTriedAfterARefusal() {
        val (model, env) = withPasskeys(passkey("mine"), passkey("theirs", user = "you"))
        env.passkeyRefusals["mine"] = notAccepted
        model.signIn()
        env.finishAll()
        assertEquals(listOf("mine"), env.passkeysTried)
        assertFalse(env.fake.signedIn)
        assertEquals(browserSignIn, model.ui.route)
    }

    @Test
    fun aPasskeyOfAnotherRelyingPartyHandsOverToTheNextOne() {
        val (model, env) = withPasskeys(passkey("host"), passkey("parent", rpId = "example"))
        env.passkeyRefusals["host"] = MobileException.Passkey(PasskeyRefusal.OTHER_RELYING_PARTY)
        model.signIn()
        env.finishAll()
        assertEquals(listOf("host", "parent"), env.passkeysTried)
        assertTrue(env.fake.signedIn)
    }

    @Test
    fun aRefusalOfAServerThatTurnedPasskeysOffLeadsToTheBrowser() {
        val (model, env) = withPasskeys(passkey("only"))
        env.passkeyRefusals["only"] = MobileException.Refused("passkeys are not enabled")
        env.fake.info = ServerInfo("1", "key", oidc = true, passkeys = false)
        model.signIn()
        env.finishAll()
        assertEquals(browserSignIn, model.ui.route)
    }

    @Test
    fun everyOtherFailureOfThePasskeyStaysAnError() {
        val (model, env) = withPasskeys(passkey("only"), passkey("second"))
        env.passkeyRefusals["only"] = MobileException.Refused("suspended")
        model.signIn()
        env.finishAll()
        assertEquals(Route.Failed("text ${R.string.error_refused} [suspended]"), model.ui.route)

        // Whether the server still takes passkeys is unknown, so the refusal stands.
        env.fake.connectError = MobileException.Network("offline")
        model.signIn()
        env.finishAll()
        assertEquals(Route.Failed("text ${R.string.error_refused} [suspended]"), model.ui.route)

        env.passkeyRefusals["only"] = MobileException.Network("offline")
        model.signIn()
        env.finishAll()
        assertEquals(Route.Failed("text ${R.string.error_network} [offline]"), model.ui.route)
        assertEquals(listOf("only", "only", "only"), env.passkeysTried)
        assertEquals(emptyList<String>(), env.browsed)
    }

    @Test
    fun backLeavesTheBrowserStep() {
        val (model, env) = withPasskeys(passkey("only"))
        env.passkeyRefusals["only"] = notAccepted
        model.signIn()
        env.finishAll()
        model.back()
        assertTrue("${model.ui.route}", model.ui.route is Route.Stores)
        assertEquals(emptyList<String>(), env.browsed)
    }

    @Test
    fun theBrowserStepOutlastsALockAndGoesWithTheServer() {
        val (model, env) = withPasskeys(passkey("only"))
        env.passkeyRefusals["only"] = notAccepted
        model.signIn()
        env.finishAll()
        model.lock()
        assertEquals(browserSignIn, model.ui.route)
        model.forgetServer()
        env.finishAll()
        assertTrue("${model.ui.route}", model.ui.route is Route.FilesLocked)
    }

    @Test
    fun continuingOnAServerWithoutAnySignInSaysSo() {
        val (model, env) = withPasskeys(passkey("only"))
        env.passkeyRefusals["only"] = MobileException.Refused("passkeys are not enabled")
        env.fake.info = ServerInfo("1", "key", oidc = false, passkeys = false)
        model.signIn()
        env.finishAll()
        model.continueInBrowser()
        env.finishAll()
        assertEquals(Route.Failed("text ${R.string.error_no_sign_in} [https://pasejo.example]"), model.ui.route)
        assertEquals(emptyList<String>(), env.browsed)
    }

    @Test
    fun aFailedRestoreCanBeRetried() {
        val (model, env) = model()
        env.restoreError = java.security.KeyStoreException("key store refused")
        env.restoreFails = true
        val failed = Route.RestoreFailed("text ${R.string.error_unexpected} []")
        model.render()
        assertEquals(failed, model.ui.route)
        model.retryRestore()
        env.finishAll()
        assertEquals(failed, model.ui.route)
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
        assertEquals("text ${R.string.error_unexpected} []", rows[1].problem)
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
        assertEquals("text ${R.string.error_refused} [removed]", route.deviceProblem)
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

    @Test
    fun aStoreWithoutItsDeployKeyIsDescribedInWords() {
        val env = FakeEnvironment(null)
        env.repositoryStore("mail=pw")
        env.fileList.add(StoreFile("file-1", "content://personal", "Personal"))
        env.documents["content://personal"] = "note=x"
        env.seeds.delete("git-1")
        val model = MainModel(env)
        env.redraw = model::render
        env.periodOpen = false
        model.render()
        model.unlock()
        env.finishAll()
        val row = (model.ui.route as Route.Stores).stores.single { it.fileId == "git-1" }
        assertEquals(env.text(R.string.error_deploy_key_missing), row.problem)
    }

    @Test
    fun anEndedServerSessionLeavesTheOpenStoreFilesReachable() {
        val (model, env) = model(FakeDevice().apply { unlocked = false }, personal)
        env.documents(personal to "bank=s3cret")
        env.periodOpen = false
        // The 12-hour session of the server ended; the store file opens without the server.
        env.fake.signedIn = false
        model.unlock()
        env.finishAll()
        assertTrue(env.vault.files.unlocked())
        val route = model.ui.route
        assertTrue("the open store file is listed, not $route", route is Route.Stores)
        assertTrue((route as Route.Stores).signIn)
        assertEquals(listOf("Personal"), route.stores.map { it.label })
    }

    @Test
    fun anEndedServerSessionOffersTheStoreFilesWhileLocked() {
        val (model, env) = model(FakeDevice().apply { signedIn = false }, personal)
        env.periodOpen = false
        model.render()
        assertEquals(Route.FilesLocked(Tier.HARDWARE, signIn = true), model.ui.route)
    }

    /** A device that, as the core does, refuses a redirect when no sign-in is in progress. */
    private class CoreLikeSignIn(val fake: FakeDevice) : DeviceInterface by fake {
        var pending = false
        override fun startSignIn(redirectUri: String) = fake.startSignIn(redirectUri).also { pending = true }
        override fun finishSignIn(redirect: String) {
            if (!pending) throw MobileException.Invalid(InvalidReason.NO_SIGN_IN)
            pending = false
            fake.finishSignIn(redirect)
            fake.signedIn = true
        }
    }

    @Test
    fun aRedirectWithoutASignInInProgressLeavesTheOpenStoresAlone() {
        val device = CoreLikeSignIn(FakeDevice())
        val env = FakeEnvironment(device)
        val model = MainModel(env)
        env.redraw = model::render
        model.render()
        assertTrue(model.ui.route is Route.Stores)
        // The activity, recreated from recents with its launching redirect, or any
        // app sending a VIEW intent to the exported redirect, hands it to the model.
        model.finishSignIn("wtf.metio.pasejo:/auth?code=old&state=old")
        env.finishAll()
        assertTrue("the stores stay on screen, not ${model.ui.route}", model.ui.route is Route.Stores)
    }

    @Test
    fun aRedirectForTheSignInInProgressFinishesIt() {
        val device = CoreLikeSignIn(FakeDevice().apply {
            signedIn = false
            unlocked = false
        })
        val env = FakeEnvironment(device)
        val model = MainModel(env)
        env.redraw = model::render
        model.render()
        model.signIn()
        env.finishAll()
        model.finishSignIn("wtf.metio.pasejo:/auth?code=new&state=new")
        env.finishAll()
        assertEquals(false, device.pending)
        assertTrue("the locked screen, got ${model.ui.route}", model.ui.route is Route.Locked)
    }

    @Test
    fun choosingAListedDocumentAgainDoesNotListItTwice() {
        val env = FakeEnvironment(null)
        val model = MainModel(env)
        env.redraw = model::render
        env.documents["content://personal"] = "bank=s3cret"
        model.render()
        model.addFile()
        env.finishAll()
        model.fileChosen("content://personal", "Personal")
        env.finishAll()
        model.addFile()
        env.finishAll()
        model.fileChosen("content://personal", "Personal")
        env.finishAll()
        val listed = env.vault.files.listed()
        assertEquals("one document, one store: ${listed.map { it.id to it.uri }}", 1, listed.size)
    }

    @Test
    fun aFailedRestoreLeavesTheStoreFilesReachable() {
        val (model, env) = model(null, personal)
        val error = java.security.KeyStoreException("key store refused")
        env.restoreError = error
        env.documents(personal to "mail=hunter2")
        env.periodOpen = false
        model.render()
        assertEquals(Route.FilesLocked(Tier.HARDWARE), model.ui.route)
        model.unlock()
        env.finishAll()
        val route = model.ui.route as Route.Stores
        assertEquals(listOf("Personal"), route.stores.map { it.label })
        assertEquals("text ${R.string.error_unexpected} []", route.deviceProblem)
        assertTrue(route.restoreFailed)
        assertEquals("a new device would replace the saved one", false, route.canConnect)
    }

    @Test
    fun comingToTheFrontRetriesAFailedRestore() {
        val (model, env) = model()
        env.restoreError = java.security.KeyStoreException("key store refused")
        model.resume()
        env.finishAll()
        assertEquals(1, env.restores)
        assertTrue(model.ui.route !is Route.RestoreFailed)
        model.resume()
        env.finishAll()
        assertEquals("a restored device is not restored again", 1, env.restores)
    }

    private val managedOrganization = ManagedConfig(organization = "company", genesisHash = "hash")

    @Test
    fun aDeviceThatCannotJoinLeavesTheStoreFilesReachableAndOffersTheJoinAgain() {
        val refusal = MobileException.Refused("unknown organization")
        val device = FakeDevice().apply {
            organization = null
            unlocked = false
            joinError = refusal
        }
        val (model, env) = model(device, personal)
        env.managed = managedOrganization
        env.documents(personal to "mail=hunter2")
        env.periodOpen = false
        model.render()
        env.finishAll()
        val locked = model.ui.route as? Route.FilesLocked
            ?: throw AssertionError("the store files are unreachable while the device cannot join: ${model.ui.route}")
        assertEquals(env.describe(refusal), locked.deviceProblem)
        assertTrue(locked.join)
        model.render()
        env.finishAll()
        assertEquals("a redraw does not join again", 1, device.joins)
        model.unlock()
        env.finishAll()
        val stores = model.ui.route as Route.Stores
        assertEquals(listOf("Personal"), stores.stores.map { it.label })
        assertEquals(env.describe(refusal), stores.deviceProblem)
        assertTrue(stores.join)
        device.joinError = null
        model.retryJoin()
        env.finishAll()
        assertEquals(2, device.joins)
        assertTrue("the open files lock, so one unlock opens them and the device: ${model.ui.route}", model.ui.route is Route.Locked)
    }

    @Test
    fun aDeviceThatCannotJoinCanBeForgottenWhileTheStoreFilesStay() {
        val refusal = MobileException.Refused("unknown organization")
        val device = FakeDevice().apply {
            organization = null
            unlocked = false
            joinError = refusal
        }
        val (model, env) = model(device, personal)
        env.managed = managedOrganization
        env.documents(personal to "mail=hunter2")
        env.periodOpen = false
        model.render()
        env.finishAll()
        model.unlock()
        env.finishAll()
        val failed = model.ui.route as Route.Stores
        assertTrue(failed.join)
        assertFalse("a device that failed to join blocks a new server: $failed", failed.canConnect)
        model.forgetServer()
        env.finishAll()
        assertTrue("the device is forgotten inside the request", env.resetInsideRequest == true)
        val stores = model.ui.route as? Route.Stores ?: throw AssertionError("the store files are gone after forgetting the server: ${model.ui.route}")
        assertEquals(listOf("Personal"), stores.stores.map { it.label })
        assertNull("the forgotten device's problem stays on screen", stores.deviceProblem)
        assertFalse(stores.join)
        assertTrue("a new server cannot be set up after forgetting the old one", stores.canConnect)
        assertEquals("forgetting does not join again", 1, device.joins)
    }

    @Test
    fun aJoinThatFailsWithoutNetworkWhileStoreFilesAreListedOffersTheJoinAgain() {
        val device = FakeDevice().apply {
            organization = null
            enrollment = null
            unlocked = false
            joinError = MobileException.Network("unreachable")
        }
        val (model, env) = model(device, personal)
        env.managed = managedOrganization
        env.documents(personal to "mail=hunter2")
        env.periodOpen = false
        model.render()
        env.finishAll()
        assertEquals(1, device.joins)
        val route = model.ui.route
        assertTrue("a failed join is named beside the store files with a way to join again: $route", route is Route.FilesLocked && route.join)
    }

    @Test
    fun retryingAJoinThatFailedWithoutStoreFilesJoinsAgain() {
        val device = FakeDevice().apply {
            organization = null
            enrollment = null
            unlocked = false
            joinError = MobileException.Network("unreachable")
        }
        val (model, env) = model(device)
        env.managed = managedOrganization
        model.render()
        env.finishAll()
        assertTrue(model.ui.route is Route.Failed)
        device.joinError = null
        // The Failed screen's Retry is render.
        model.render()
        env.finishAll()
        assertEquals("Retry runs the join again, so the device enrolls: ${model.ui.route}", 2, device.joins)
    }

    @Test
    fun aDeviceTheServerKnowsNoEnrollmentOfJoinsAgainInPlaceOfAwaitingApproval() {
        val device = FakeDevice().apply {
            enrollment = null
            unlocked = false
        }
        val (model, env) = model(device)
        model.render()
        env.finishAll()
        assertEquals("no admin can approve a device the server does not know, so it joins: ${model.ui.route}", 1, device.joins)
        assertEquals(Enrollment(pending = true, active = false), device.enrollment)
        assertTrue("the enrolled device awaits its approval: ${model.ui.route}", model.ui.route is Route.Locked)
    }

    @Test
    fun aDeviceTheServerKnowsNoEnrollmentOfOffersTheJoinBesideTheStoreFilesWhenItFails() {
        val device = FakeDevice().apply {
            enrollment = null
            unlocked = false
            joinError = MobileException.Network("unreachable")
        }
        val (model, env) = model(device, personal)
        env.documents(personal to "mail=hunter2")
        env.periodOpen = false
        model.render()
        env.finishAll()
        val route = model.ui.route
        assertTrue("the approval screen of a device the server does not know stays: $route", route is Route.FilesLocked && route.join)
        model.render()
        env.finishAll()
        assertTrue("a redraw keeps the approval screen away: ${model.ui.route}", model.ui.route is Route.FilesLocked)
        assertEquals("a redraw does not join again", 1, device.joins)
    }

    @Test
    fun removingTheDeviceWarnsThatListedStoreFilesBecomeUnreadable() {
        val unreadable = R.string.reset_message_files_unreadable
        assertTrue(unreadable in resetMessage(device = true, files = true))
        assertTrue(unreadable in resetMessage(device = false, files = true))
        assertFalse(unreadable in resetMessage(device = true, files = false))
        assertFalse(unreadable in resetMessage(device = false, files = false))
    }

    @Test
    fun aRestoreRetriedWhileFilesAreOpenLocksThemSoOneUnlockOpensTheServersStoresToo() {
        val (model, env) = model(null, personal)
        env.restoreError = java.security.KeyStoreException("key store refused")
        env.documents(personal to "mail=hunter2")
        env.periodOpen = false
        model.render()
        model.unlock()
        env.finishAll()
        assertTrue((model.ui.route as Route.Stores).restoreFailed)
        env.restored = FakeDevice().apply { unlocked = false }
        model.retryRestore()
        env.finishAll()
        assertTrue("the server's stores are offered for unlock: ${model.ui.route}", model.ui.route is Route.Locked)
        model.unlock()
        env.finishAll()
        assertEquals(listOf("Team", "Personal"), (model.ui.route as Route.Stores).stores.map { it.label })
    }

    @Test
    fun aChosenDocumentThatDoesNotOpenGivesUpItsAccess() {
        val (model, env) = model(null)
        env.documents["content://other"] = "bank=s3cret"
        env.core.refused += "bank=s3cret"
        model.render()
        model.addFile()
        env.finishAll()
        model.fileChosen("content://other", "Other")
        env.finishAll()
        assertEquals(emptyList<StoreFile>(), env.vault.files.listed())
        assertEquals(listOf("content://other"), env.docs.released)
        assertEquals("text ${R.string.add_file_not_recipient} []", (model.ui.route as Route.AddFile).problem)
    }

    @Test
    fun anOrganizationForbiddingCopyingHidesTheCopyButtonsOfItsStores() {
        val (model, env) = model()
        env.policy = env.fake.policy.copy(clipboardAllowed = false)
        model.openEntryOf("mail")
        assertFalse((model.ui.route as Route.Entry).allowCopy)
    }

    @Test
    fun aCopyTheCoreRefusesCopiesNothingAndSaysWhy() {
        val (model, env) = model()
        val refusal = MobileException.Policy(PolicyDenial("clipboard_allowed", PolicyReason.Forbidden, PolicySource.ORGANIZATION))
        env.fake.copyRefusal = refusal
        model.openEntryOf("mail")
        model.copyPassword(store, "mail")
        env.finishAll()
        assertEquals(emptyList<String>(), env.copied)
        assertEquals(Shown.Message(env.describe(refusal)), model.ui.value)
    }

    @Test
    fun theClipboardIsClearedNoLaterThanEveryLayerAllows() {
        val (model, env) = model()
        env.managed = ManagedConfig(clipboardClearSeconds = 30)
        env.fake.policy = env.fake.policy.copy(clipboardClearSeconds = 20u)
        model.openEntryOf("mail")
        model.copyCode(store, "mail")
        env.finishAll()
        assertEquals(listOf("123456"), env.copied)
        assertEquals(listOf(20), env.clearSeconds)
        assertEquals(Shown.Message(env.text(R.string.entry_copied, 20)), model.ui.code)
    }

    @Test
    fun theOrganizationsUnlockCapLimitsTheChoices() {
        val (model, env) = model()
        env.policy = env.fake.policy.copy(unlockMaxSeconds = 600u)
        model.render()
        env.finishAll()
        val route = model.ui.route as Route.Stores
        assertEquals(listOf(60, 300), route.unlockChoices)
        assertEquals(300, route.unlockSeconds)
        env.policy = env.fake.policy.copy(unlockMaxSeconds = 120u)
        assertEquals(120, env.unlockSeconds())
    }

    @Test
    fun anOutdatedReleaseNamesTheOldestAllowedOneOnTheStoresScreen() {
        val (model, env) = model()
        env.policy = env.fake.policy.copy(minClientVersion = "2026.12.7", outdated = true)
        model.render()
        env.finishAll()
        assertEquals("2026.12.7", (model.ui.route as Route.Stores).outdated)
    }
}
