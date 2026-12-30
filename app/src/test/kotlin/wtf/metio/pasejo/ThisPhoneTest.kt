// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.ServerInfo

class ThisPhoneTest {
    private val personal = StoreFile("file-1", "content://personal", "Personal")

    /** A model on the stores screen with one open store file. */
    private fun stores(): Pair<MainModel, FakeEnvironment> {
        val env = FakeEnvironment(null, personal)
        val model = MainModel(env)
        env.redraw = model::render
        env.documents[personal.uri] = "mail=pw"
        env.periodOpen = false
        model.render()
        model.unlock()
        env.finishAll()
        assertTrue(model.ui.route is Route.Stores)
        return model to env
    }

    @Test
    fun thisPhoneShowsItsRecipientNameAndCommand() {
        val (model, env) = stores()
        model.openPhone()
        assertTrue(model.ui.route is Route.Busy)
        env.finishAll()
        assertEquals(
            Route.ThisPhone(
                "age1phone",
                "Pixel 9a",
                "pasejo recipient add --public-key age1phone --name 'Pixel 9a'",
                emptyList(),
                AutofillStatus(ServiceStatus.Active, ChromeStatus.Absent),
            ),
            model.ui.route,
        )
        assertTrue(model.ui.navigable)
        model.back()
        assertTrue(model.ui.route is Route.Stores)
    }

    @Test
    fun theRecipientIsReadOnce() {
        val (model, env) = stores()
        model.openPhone()
        env.finishAll()
        model.back()
        model.openPhone()
        assertEquals("age1phone", (model.ui.route as Route.ThisPhone).recipient)
        assertTrue(env.queue.isEmpty())
    }

    @Test
    fun withoutKeysThisPhoneOffersNothingToCopy() {
        val (model, env) = stores()
        env.keyTier = null
        model.openPhone()
        assertEquals(Route.ThisPhone(null, "Pixel 9a", null, emptyList(), AutofillStatus(ServiceStatus.Active, ChromeStatus.Absent)), model.ui.route)
        assertTrue(env.queue.isEmpty())
        assertEquals(0, env.keysEnsured)
    }

    @Test
    fun thisPhoneListsTheRepositoriesWithTheirDeployKeys() {
        val (model, env) = stores()
        val (file, _) = env.repositoryStore("mail=pw")
        model.openPhone()
        env.finishAll()
        val phone = model.ui.route as Route.ThisPhone
        assertEquals(listOf(RepositoryRow(file.id, "Team", KeyFingerprints.short("ssh-ed25519 AAAAdeploy pasejo"))), phone.repositories)
        model.openSync(file.id)
        assertEquals(file.id, (model.ui.route as Route.Sync).store)
        model.back()
        assertTrue("back leads to this phone", model.ui.route is Route.ThisPhone)
    }

    @Test
    fun aLockLeadsToTheLockedScreen() {
        val (model, env) = stores()
        model.openPhone()
        env.finishAll()
        model.lock()
        assertEquals(Route.FilesLocked(Tier.HARDWARE), model.ui.route)
    }

    @Test
    fun replacingTheKeyAsksForARotationAuthenticatesOnceAndReadsTheRecipientAgain() {
        val (model, env) = stores()
        model.openPhone()
        env.finishAll()
        val authentications = env.authentications
        model.rotateKey()
        assertTrue(model.ui.route is Route.Busy)
        env.finishAll()
        assertEquals(1, env.rotationsRequested)
        assertEquals(authentications + 1, env.authentications)
        val phone = model.ui.route as Route.ThisPhone
        assertEquals("age1phone", phone.recipient)
        // The fake app runs no rotation, so there is nothing to report.
        assertEquals(null, phone.rotation)
        assertTrue(env.queue.isEmpty())
    }

    /** A model on this phone's screen with a server device, whose server did not answer yet. */
    private fun phoneWithServer(): Pair<MainModel, FakeEnvironment> {
        val env = FakeEnvironment(FakeDevice())
        val model = MainModel(env)
        env.redraw = model::render
        model.render()
        model.openPhone()
        env.finishAll()
        assertEquals(1, env.serverQuestions.size)
        return model to env
    }

    private fun FakeEnvironment.answer(passkeys: Boolean) =
        serverQuestions.removeFirst()(Result.success(ServerInfo("1", "key", oidc = true, passkeys = passkeys)))

    private fun FakeEnvironment.answerNothing() = serverQuestions.removeFirst()(Result.failure(MobileException.Network("offline")))

    private val MainModel.phone get() = ui.route as Route.ThisPhone
    private val page = "https://pasejo.example/auth/account"

    @Test
    fun aServerWithPasskeysAddsTheAccountPageWhichOpensInTheBrowser() {
        val (model, env) = phoneWithServer()
        assertEquals(null, model.phone.accountPage)
        model.openAccountPage()
        assertEquals(emptyList<String>(), env.browsed)
        env.answer(passkeys = true)
        assertEquals(page, model.phone.accountPage)
        model.openAccountPage()
        assertEquals(listOf(page), env.browsed)
        assertEquals("the device is read only while no request holds it", emptyList<String>(), env.fake.outsideCalls)
    }

    @Test
    fun aServerWithoutPasskeysOrADeviceWithoutServerHasNoAccountPage() {
        val (model, env) = phoneWithServer()
        env.answer(passkeys = false)
        assertEquals(null, model.phone.accountPage)
        model.back()
        model.openPhone()
        assertTrue(env.serverQuestions.isEmpty())

        val (files, filesEnv) = stores()
        files.openPhone()
        filesEnv.finishAll()
        assertEquals(null, files.phone.accountPage)
        assertTrue(filesEnv.serverQuestions.isEmpty())
    }

    @Test
    fun theScreenWorksWhileTheServerDoesNotAnswer() {
        val (model, env) = phoneWithServer()
        assertEquals("age1phone", model.phone.recipient)
        model.rotateKey()
        env.finishAll()
        assertEquals(1, env.rotationsRequested)
        assertEquals("age1phone", model.phone.recipient)
        model.back()
        assertTrue(model.ui.route is Route.Stores)
        model.openPhone()
        assertEquals("one question at a time", 1, env.serverQuestions.size)
    }

    @Test
    fun theServerIsAskedOncePerUnlock() {
        val (model, env) = phoneWithServer()
        env.answer(passkeys = true)
        model.back()
        model.openPhone()
        assertEquals(page, model.phone.accountPage)
        assertTrue(env.serverQuestions.isEmpty())
        env.lock()
        env.periodOpen = true
        env.fake.unlocked = true
        model.render()
        assertEquals(null, model.phone.accountPage)
        assertEquals(1, env.serverQuestions.size)
    }

    @Test
    fun aServerThatDidNotAnswerIsAskedAgainAtTheNextOpeningOnly() {
        val (model, env) = phoneWithServer()
        env.answerNothing()
        model.render()
        assertEquals(null, model.phone.accountPage)
        assertTrue(env.serverQuestions.isEmpty())
        model.back()
        model.openPhone()
        env.answer(passkeys = true)
        assertEquals(page, model.phone.accountPage)
    }

    @Test
    fun anAnswerOnAnotherScreenLeavesARevealedValueAlone() {
        val (model, env) = phoneWithServer()
        model.back()
        model.openStore(teamStore)
        model.openEntry("mail")
        model.reveal(teamStore, "mail")
        env.finishAll()
        val shown = model.ui
        assertTrue("${shown.value}", shown.value is Shown.Value)
        env.answer(passkeys = true)
        assertEquals(shown, model.ui)
    }

    @Test
    fun anAnswerForAReplacedDeviceIsDropped() {
        val (model, env) = phoneWithServer()
        env.device = FakeDevice()
        model.render()
        assertEquals(2, env.serverQuestions.size)
        env.answer(passkeys = true)
        assertEquals(null, model.phone.accountPage)
        env.answer(passkeys = true)
        assertEquals(page, model.phone.accountPage)
    }

    @Test
    fun aPhoneWithoutABrowserSaysSo() {
        val (model, env) = phoneWithServer()
        env.answer(passkeys = true)
        env.browseError = android.content.ActivityNotFoundException()
        model.openAccountPage()
        assertEquals(Route.Failed("text ${R.string.error_no_browser} []"), model.ui.route)
    }
}
