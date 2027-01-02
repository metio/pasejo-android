// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RepositorySetupTest {
    private val url = "git@example.org:me/team.git"

    private fun setup(): Pair<MainModel, FakeEnvironment> {
        val env = FakeEnvironment(null)
        env.git.hosts[url] = FakeGitHost("mail=pw")
        val model = MainModel(env)
        env.redraw = model::render
        model.render()
        assertEquals(Route.Welcome, model.ui.route)
        return model to env
    }

    private val MainModel.step get() = ui.route as Route.AddRepository

    /** The set-up past the form, with its deploy key shown. */
    private fun keyShown(): Pair<MainModel, FakeEnvironment> {
        val (model, env) = setup()
        model.addRepository()
        model.submitRepository(" Team ", url, "main", "/team.age")
        env.finishAll()
        assertEquals(RepositoryStep.DEPLOY_KEY, model.step.step)
        return model to env
    }

    /** The set-up with the host key fetched and the deploy key accepted by the host. */
    private fun hostKeyShown(): Pair<MainModel, FakeEnvironment> {
        val (model, env) = keyShown()
        model.connectRepository()
        env.finishAll()
        assertEquals(RepositoryStep.HOST_KEY, model.step.step)
        return model to env
    }

    private fun FakeEnvironment.authorize() = git.hosts.getValue(url).authorize(seeds.seed(pendingRepositories.load()!!.id))

    @Test
    fun theFormStartsOnTheMainBranch() {
        val (model, _) = setup()
        model.addRepository()
        assertEquals(Route.AddRepository(RepositoryStep.FORM, "", "", "main", ""), model.ui.route)
        assertTrue(model.ui.navigable)
    }

    @Test
    fun theFormCreatesADeployKeyNamingThePhoneAndTheStore() {
        val (model, env) = keyShown()
        val pending = requireNotNull(env.pendingRepositories.load())
        assertEquals("Team", pending.label)
        assertEquals("team.age", pending.path)
        assertEquals("ssh-ed25519 AAAAseed1 pasejo Pixel 9a / Team", pending.publicKey)
        assertEquals(listOf(pending.id), env.seeds.seeds.keys.toList())
        assertEquals(pending.publicKey, model.step.publicKey)
        assertEquals(KeyFingerprints.short(pending.publicKey), model.step.keyFingerprint)
        assertEquals(1, env.keysEnsured)
        assertNull("nothing is trusted yet", pending.hostKey)
    }

    @Test
    fun theSetUpOutlivesTheScreen() {
        val (_, env) = keyShown()
        val key = env.pendingRepositories.load()!!.publicKey
        val again = MainModel(env)
        again.render()
        assertEquals(Route.Welcome, again.ui.route)
        again.addRepository()
        assertEquals(RepositoryStep.DEPLOY_KEY, again.step.step)
        assertEquals(key, again.step.publicKey)
        assertEquals("no second key", 1, env.seeds.seeds.size)
    }

    @Test
    fun anAddressTheCoreRefusesStaysOnTheFormWithoutAKey() {
        val (model, env) = setup()
        model.addRepository()
        model.submitRepository("Team", "not an address", "main", "team.age")
        env.finishAll()
        val step = model.step
        assertEquals(RepositoryStep.FORM, step.step)
        assertEquals(Concern.URL, step.problem?.concern)
        assertEquals("text ${R.string.git_remote_invalid} []", step.problem?.text)
        assertEquals("not an address", step.url)
        assertTrue(env.seeds.seeds.isEmpty())
        assertNull(env.pendingRepositories.load())
    }

    @Test
    fun anUnreachableHostStillGetsItsKeyPrepared() {
        val (model, env) = setup()
        env.git.hosts.getValue(url).offline = true
        model.addRepository()
        model.submitRepository("Team", url, "main", "team.age")
        env.finishAll()
        assertEquals(RepositoryStep.DEPLOY_KEY, model.step.step)
        model.connectRepository()
        env.finishAll()
        assertEquals(RepositoryStep.DEPLOY_KEY, model.step.step)
        assertEquals(RepositoryProblem(Concern.URL, "text ${R.string.git_unreachable} []"), model.step.problem)
    }

    @Test
    fun connectingShowsTheHostKeyAndTrustsNothingYet() {
        val (model, env) = hostKeyShown()
        assertEquals(KeyFingerprints.ssh(HOST_KEY), model.step.hostFingerprint)
        assertTrue(model.step.hostFingerprint!!.startsWith("SHA256:"))
        assertNull(env.pendingRepositories.load()!!.hostKeyConfirmed)
        assertTrue("nothing connected with the key", env.git.opens.isEmpty())
        val again = MainModel(env)
        again.addRepository()
        assertEquals("the fetched key waits for confirmation after a restart", RepositoryStep.HOST_KEY, again.step.step)
    }

    @Test
    fun confirmingTheHostKeyPinsItAndOpensTheStore() {
        val (model, env) = hostKeyShown()
        env.authorize()
        env.time = 4_242L
        model.confirmHostKey()
        env.finishAll()
        val entries = model.ui.route as Route.Entries
        assertEquals("Team", entries.store.label)
        assertTrue(entries.repository)
        val file = env.vault.files.listed().single()
        assertEquals(GitSettings(url, "main", "team.age", file.git!!.publicKey, HOST_KEY, 4_242L, lastSync = 4_242L), file.git)
        assertNull(env.pendingRepositories.load())
        assertEquals(1, env.authentications)
    }

    @Test
    fun keysThatDifferDropTheHostKey() {
        val (model, env) = hostKeyShown()
        model.rejectHostKey()
        assertEquals(RepositoryStep.DEPLOY_KEY, model.step.step)
        assertEquals(Concern.HOST_KEY, model.step.problem?.concern)
        assertNull(env.pendingRepositories.load()!!.hostKey)
        assertTrue(env.git.opens.isEmpty())
    }

    @Test
    fun aRefusedDeployKeyPointsAtTheDeployKey() {
        val (model, env) = hostKeyShown()
        model.confirmHostKey()
        env.finishAll()
        assertEquals(RepositoryStep.DEPLOY_KEY, model.step.step)
        assertEquals(RepositoryProblem(Concern.DEPLOY_KEY, "text ${R.string.git_authentication_failed} []"), model.step.problem)
        assertTrue(env.vault.files.listed().isEmpty())
        env.authorize()
        val fetches = env.hostKeyFetches.size
        model.connectRepository()
        env.finishAll()
        assertTrue(model.ui.route is Route.Entries)
        assertEquals("the confirmed key is not fetched again", fetches, env.hostKeyFetches.size)
    }

    @Test
    fun aHostKeyMismatchShowsThePresentedFingerprint() {
        val (model, env) = hostKeyShown()
        env.authorize()
        val other = "ssh-ed25519 AAAAotherHostKey"
        env.git.hosts.getValue(url).hostKey = other
        model.confirmHostKey()
        env.finishAll()
        val step = model.step
        assertEquals(RepositoryStep.HOST_KEY, step.step)
        assertEquals(KeyFingerprints.ssh(other), step.hostFingerprint)
        assertEquals(RepositoryProblem(Concern.HOST_KEY, "text ${R.string.git_host_key_mismatch} [${KeyFingerprints.ssh(other)}]"), step.problem)
        assertNull("the presented key is not trusted", env.pendingRepositories.load()!!.hostKeyConfirmed)
    }

    @Test
    fun aMissingFileGoesBackToThePathKeepingTheKey() {
        val (model, env) = hostKeyShown()
        env.authorize()
        env.git.hosts.getValue(url).path = "stores/team.age"
        model.confirmHostKey()
        env.finishAll()
        val step = model.step
        assertEquals(RepositoryStep.FORM, step.step)
        assertEquals(Concern.PATH, step.problem?.concern)
        assertEquals("team.age", step.path)
        assertNotNull(step.publicKey)
        model.submitRepository("Team", url, "main", "stores/team.age")
        env.finishAll()
        assertEquals(RepositoryStep.DEPLOY_KEY, model.step.step)
        assertEquals(1, env.seeds.seeds.size)
        model.connectRepository()
        env.finishAll()
        assertTrue(model.ui.route is Route.Entries)
        assertEquals("stores/team.age", env.vault.files.listed().single().git?.path)
    }

    @Test
    fun aMissingBranchPointsAtTheBranch() {
        val (model, env) = hostKeyShown()
        env.authorize()
        env.git.hosts.getValue(url).branch = "trunk"
        model.confirmHostKey()
        env.finishAll()
        assertEquals(RepositoryStep.FORM, model.step.step)
        assertEquals(Concern.BRANCH, model.step.problem?.concern)
    }

    @Test
    fun startingOverDeletesTheDeployKey() {
        val (model, env) = keyShown()
        model.cancelRepository()
        env.finishAll()
        assertTrue(env.seeds.seeds.isEmpty())
        assertNull(env.pendingRepositories.load())
        assertEquals(Route.Welcome, model.ui.route)
    }

    @Test
    fun editingKeepsTheKeyAndBackReturnsToIt() {
        val (model, env) = keyShown()
        model.editRepository()
        assertEquals(RepositoryStep.FORM, model.step.step)
        assertEquals("Team", model.step.label)
        model.back()
        assertEquals(RepositoryStep.DEPLOY_KEY, model.step.step)
        model.back()
        assertEquals(Route.Welcome, model.ui.route)
        assertEquals(1, env.seeds.seeds.size)
    }

    /**
     * A lock while the repository's store opens fails the request after the
     * store got listed: the set-up is done, and Start over leaves the
     * store's deploy key.
     */
    @Test
    fun aSetUpWhoseStoreGotListedBeforeALockKeepsTheStoresDeployKey() {
        val device = FakeDevice().apply { unlocked = false }
        val env = FakeEnvironment(device)
        env.git.hosts[url] = FakeGitHost("mail=pw")
        env.periodOpen = false
        val model = MainModel(env)
        env.redraw = model::render
        model.render()
        env.finishAll()
        model.addRepository()
        model.submitRepository("Team", url, "main", "team.age")
        env.finishAll()
        val id = env.pendingRepositories.load()!!.id
        env.git.hosts.getValue(url).authorize(env.seeds.seed(id))
        model.connectRepository()
        env.finishAll()
        // The screen turns off while the stores open.
        device.onUnlock = { env.session.locked() }
        model.confirmHostKey()
        env.finishAll()
        assertTrue("the store is listed", env.vault.files.listed().any { it.id == id })
        assertNull(env.pendingRepositories.load())
        model.cancelRepository()
        env.finishAll()
        assertTrue("a listed store lost its deploy key", id in env.seeds.seeds)
    }

    /** A set-up kept beside the store it listed, as when the app ended in between, gives up without the store's deploy key. */
    @Test
    fun startingOverASetUpWhoseStoreIsListedKeepsTheStoresDeployKey() {
        val env = FakeEnvironment(null)
        val (file, _) = env.repositoryStore("mail=pw")
        env.pendingRepositories.save(PendingRepository(file.id, "Team", url, "main", "team.age", "ssh-ed25519 AAAAdeploy", HOST_KEY, 500L))
        val model = MainModel(env)
        env.redraw = model::render
        model.render()
        model.addRepository()
        model.cancelRepository()
        env.finishAll()
        assertNull(env.pendingRepositories.load())
        assertTrue(file.id in env.seeds.seeds)
    }

    /** A set-up whose repository was cloned, but whose store is not encrypted to this phone and did not open. */
    private fun storeNotOpened(): Pair<MainModel, FakeEnvironment> {
        val (model, env) = hostKeyShown()
        env.authorize()
        env.core.refused += "mail=pw"
        model.confirmHostKey()
        env.finishAll()
        val id = env.pendingRepositories.load()!!.id
        assertTrue("the store did not open", env.vault.files.listed().isEmpty())
        assertTrue("the repository was cloned", env.git.kept(id))
        return model to env
    }

    @Test
    fun startingOverASetUpWhoseStoreDidNotOpenRemovesItsLocalRepository() {
        val (model, env) = storeNotOpened()
        val id = env.pendingRepositories.load()!!.id
        model.cancelRepository()
        env.finishAll()
        assertTrue("the deploy key is gone", id !in env.seeds.seeds)
        assertTrue("the local clone of the given-up set-up is gone", !env.git.kept(id))
    }

    @Test
    fun resetRemovesTheLocalRepositoryOfAPendingSetUp() {
        val (model, env) = storeNotOpened()
        val id = env.pendingRepositories.load()!!.id
        model.reset()
        env.finishAll()
        assertNull(env.pendingRepositories.load())
        assertTrue("the local clone of the pending set-up is gone", !env.git.kept(id))
    }
}
