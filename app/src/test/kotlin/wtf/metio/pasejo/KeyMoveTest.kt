// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.DecryptionIdentity
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.generateSecret
import wtf.metio.pasejo.core.softwareAgreement

class KeyMoveTest {
    private val current = pqIdentity()
    private val previous = DecryptionIdentity.classic(softwareAgreement(generateSecret()))

    @Test
    fun storeFilesOpenWithThePreviousIdentityWhileItIsKept() {
        assertSame(previous, Identities(current, previous).files)
        assertSame(current, Identities(current).files)
    }

    @Test
    fun aDeviceOpensWithTheCurrentIdentityFirst() {
        val device = FakeDevice()
        Identities(current, previous).unlock(device)
        assertEquals(listOf(current), device.unlockedWith)
    }

    @Test
    fun aDeviceEnrolledBeforeTheMoveOpensWithThePreviousIdentity() {
        val device = FakeDevice()
        device.refusals[current] = MobileException.Key("no wrapping for this recipient")
        Identities(current, previous).unlock(device)
        assertEquals(listOf(current, previous), device.unlockedWith)
        assertTrue(device.unlocked)
    }

    @Test
    fun withoutAPreviousIdentityTheCurrentOnesFailureStands() {
        val device = FakeDevice()
        val refusal = MobileException.Key("refused")
        device.refusals[current] = refusal
        val thrown = runCatching { Identities(current).unlock(device) }.exceptionOrNull()
        assertSame(refusal, thrown)
        assertEquals(listOf(current), device.unlockedWith)
    }

    @Test
    fun whenBothFailThePreviousFailureCarriesTheCurrentOne() {
        val device = FakeDevice()
        val first = MobileException.Key("current")
        val second = MobileException.Key("previous")
        device.refusals[current] = first
        device.refusals[previous] = second
        val thrown = runCatching { Identities(current, previous).unlock(device) }.exceptionOrNull()
        assertSame(second, thrown)
        assertEquals(listOf<Throwable>(first), thrown?.suppressed?.toList())
    }

    @Test
    fun anUnlockHandsTheDeviceAndTheFilesTheirIdentities() {
        val device = FakeDevice()
        device.refusals[current] = MobileException.Key("classic device")
        val env = FakeEnvironment(device)
        env.periodOpen = false
        env.authentication = Result.success { current }
        env.previous = { previous }
        val model = MainModel(env)
        env.redraw = model::render
        model.render()
        env.finishAll()
        model.unlock()
        env.finishAll()
        assertTrue("${model.ui.route}", model.ui.route is Route.Stores)
        assertEquals(listOf(current, previous), device.unlockedWith)
    }

    @Test
    fun aDeviceThatMustEnrollAgainSaysSoWhileLockedAndOffersASetUp() {
        val env = FakeEnvironment(FakeDevice())
        env.periodOpen = false
        env.reenrollRequired = true
        val model = MainModel(env)
        env.redraw = model::render
        model.render()
        val route = model.ui.route as Route.Locked
        assertTrue(route.reenroll)
        assertEquals("text ${R.string.reenroll_required} []", model.ui.lockStatus?.text)
        assertEquals(Tone.WARNING, model.ui.lockStatus?.tone)
        assertEquals(false, model.ui.lockStatus?.canUnlock)
        model.enrollAgain()
        env.finishAll()
        assertNull(env.device)
        assertTrue("${model.ui.route}", model.ui.route is Route.Setup)
    }

    @Test
    fun anOpenDeviceThatMustEnrollAgainNamesTheReasonBesideItsStores() {
        val env = FakeEnvironment(FakeDevice())
        env.reenrollRequired = true
        val model = MainModel(env)
        env.redraw = model::render
        model.render()
        env.finishAll()
        val route = model.ui.route as Route.Stores
        assertTrue(route.reenroll)
        assertEquals("text ${R.string.reenroll_required} []", route.deviceProblem)
    }

    @Test
    fun aDeviceThatNeedNotEnrollAgainOffersNothing() {
        val env = FakeEnvironment(FakeDevice())
        val model = MainModel(env)
        env.redraw = model::render
        model.render()
        env.finishAll()
        val route = model.ui.route as Route.Stores
        assertFalse(route.reenroll)
        assertNull(route.deviceProblem)
    }
}
