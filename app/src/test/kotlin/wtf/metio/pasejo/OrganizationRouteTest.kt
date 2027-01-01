// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.MobileException

/** Opening, loading, refreshing and leaving the organization screen. */
class OrganizationRouteTest {
    private val personal = StoreFile("file-1", "content://personal", "Personal")

    /** A model over `device` and `files`, rendered once `prepare` ran; with files, the stores are still locked. */
    private fun model(device: FakeDevice? = FakeDevice(), vararg files: StoreFile, prepare: FakeEnvironment.() -> Unit = {}): Triple<MainModel, FakeEnvironment, FakeDevice?> {
        val env = FakeEnvironment(device, *files)
        if (files.isNotEmpty()) {
            env.periodOpen = false
            device?.unlocked = false
            files.forEach { env.documents[it.uri] = "mail=pw" }
        }
        env.prepare()
        val model = MainModel(env)
        env.redraw = model::render
        env.time = 600
        model.render()
        env.finishAll()
        return Triple(model, env, device)
    }

    private fun MainModel.org() = ui.route as Route.Organization

    @Test
    fun theStoresScreenOffersTheOrganizationOnlyWithAnOpenJoinedDevice() {
        val (model, _, _) = model()
        assertTrue((model.ui.route as Route.Stores).organization)

        val (withoutDevice, env, _) = model(null, personal)
        withoutDevice.unlock()
        env.finishAll()
        assertFalse((withoutDevice.ui.route as Route.Stores).organization)

        val signedOut = FakeDevice().apply { signedIn = false }
        val (signedOutModel, signedOutEnv, _) = model(signedOut, personal)
        signedOutModel.unlock()
        signedOutEnv.finishAll()
        assertFalse((signedOutModel.ui.route as Route.Stores).organization)

        // Only the store files opened: the device's own unlock failed.
        val closed = FakeDevice().apply { unlockError = MobileException.Refused("removed") }
        val (closedModel, closedEnv, _) = model(closed, personal)
        closedModel.unlock()
        closedEnv.finishAll()
        assertFalse((closedModel.ui.route as Route.Stores).organization)
    }

    @Test
    fun openingLoadsOnceInsideARequestAndSavesTheState() {
        val (model, env, device) = model()
        val saves = env.saves
        model.openOrganization()
        assertEquals(Route.Organization(null, loading = true, problem = null), model.ui.route)
        assertEquals(0, device!!.adminViews)
        env.finishAll()
        assertEquals(1, device.adminViews)
        assertTrue(device.outsideCalls.none { it == "adminView" })
        assertEquals(saves + 1, env.saves)
        val shown = model.org()
        assertFalse(shown.loading)
        assertEquals(organizationOf(orgView(), mapOf(teamStore.id to teamStore.label), "device-1", 600).copy(waitingProposals = 0), shown.org)
        assertTrue(model.ui.navigable)
        model.render()
        assertTrue(env.queue.isEmpty())
    }

    @Test
    fun refreshReadsAgainAndKeepsTheContentWhileLoading() {
        val (model, env, device) = model()
        model.openOrganization()
        env.finishAll()
        val first = model.org().org
        device!!.adminView = orgView().copy(name = "Acme Corp")
        model.refreshOrganization()
        assertEquals(Route.Organization(first, loading = true, problem = null), model.ui.route)
        env.finishAll()
        assertEquals(2, device.adminViews)
        assertEquals("Acme Corp", model.org().org?.name)
    }

    @Test
    fun aFailureShowsBesideTheOldContentAndIsNotRetriedByARender() {
        val (model, env, device) = model()
        model.openOrganization()
        env.finishAll()
        val first = model.org().org
        device!!.adminViewError = MobileException.Network("down")
        model.refreshOrganization()
        env.finishAll()
        val failed = model.org()
        assertEquals(first, failed.org)
        assertNotNull(failed.problem)
        model.render()
        assertTrue(env.queue.isEmpty())
        assertEquals(2, device.adminViews)
    }

    @Test
    fun aLockWhileLoadingDropsTheResultAndTheNextUnlockLoadsAfresh() {
        val (model, env, device) = model()
        model.openOrganization()
        env.lock()
        env.finishAll()
        assertTrue(model.ui.route is Route.Locked)
        assertEquals(1, device!!.adminViews)
        model.unlock()
        env.finishAll()
        assertEquals(2, device.adminViews)
        assertNotNull(model.org().org)

        env.lock()
        model.render()
        assertTrue(model.ui.route is Route.Locked)
        env.finishAll()
        model.unlock()
        // The view left memory with the lock: the screen comes back empty and loads again.
        while (model.ui.route is Route.Locked) env.finish()
        assertEquals(Route.Organization(null, loading = true, problem = null), model.ui.route)
        env.finishAll()
        assertEquals(3, device.adminViews)
    }

    @Test
    fun aResultFromBeforeALockNeverShowsAfterTheStoresOpenedAgain() {
        val (model, env, device) = model()
        model.openOrganization()
        env.lock()
        // Another screen, such as autofill, opens the stores while the load still runs.
        device!!.unlocked = true
        env.opened()
        env.finish()
        assertEquals(Route.Organization(null, loading = true, problem = null), model.ui.route)
        device.adminView = orgView().copy(name = "Acme Corp")
        env.finishAll()
        assertEquals("Acme Corp", model.org().org?.name)
        assertEquals(2, device.adminViews)
    }

    @Test
    fun theSessionEndingLeadsToTheStoresScreen() {
        val (model, env, device) = model(FakeDevice(), personal)
        model.unlock()
        env.finishAll()
        model.openOrganization()
        env.finishAll()
        device!!.signedIn = false
        model.render()
        assertTrue(model.ui.route is Route.Stores)
    }

    @Test
    fun backAndResetLeaveTheScreen() {
        val (model, env, _) = model()
        model.openOrganization()
        env.finishAll()
        model.back()
        assertTrue(model.ui.route is Route.Stores)

        model.openOrganization()
        env.finishAll()
        model.reset()
        env.finishAll()
        assertEquals(Route.Welcome, model.ui.route)
        // A device set up afterwards starts on the stores screen.
        env.device = FakeDevice()
        model.render()
        env.finishAll()
        assertTrue(model.ui.route is Route.Stores)
    }
}
