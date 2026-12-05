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
    fun aFileOpensWithTheIdentityItsRecipientBelongsTo() {
        assertSame(previous, Identities(current, previous).forRecipient(previous.recipient()))
        assertSame(current, Identities(current, previous).forRecipient(current.recipient()))
        assertSame(current, Identities(current, previous).forRecipient(null))
        assertSame(current, Identities(current).forRecipient(previous.recipient()))
    }

    @Test
    fun aDeviceWithThePreviousRecipientMovesToTheCurrentOneAndOpensWithBoth() {
        val device = FakeDevice().apply { state = """{"recipient":"${previous.recipient()}"}""" }
        val identities = Identities(current, previous)
        assertTrue(identities.moveDevice(device))
        assertEquals(listOf(current.recipient()), device.changedTo)
        assertEquals(current.recipient(), device.recipient())
        identities.unlock(device)
        assertEquals(current to previous, device.unlockedMoving)
        assertEquals(emptyList<DecryptionIdentity>(), device.unlockedWith)
        // A moved device changes nothing more.
        assertFalse(identities.moveDevice(device))
        assertEquals(1, device.changedTo.size)
    }

    @Test
    fun aDeviceMovesOnlyFromThePreviousRecipient() {
        val other = FakeDevice().apply { state = """{"recipient":"age1someoneelse"}""" }
        assertFalse(Identities(current, previous).moveDevice(other))
        val classic = FakeDevice().apply { state = """{"recipient":"${previous.recipient()}"}""" }
        assertFalse(Identities(current).moveDevice(classic))
        assertEquals(emptyList<String>(), other.changedTo + classic.changedTo)
    }

    @Test
    fun anUnlockOfTheAppMovesTheDeviceAndSaysWhatWaitsForAnAdmin() {
        val device = FakeDevice().apply {
            state = """{"recipient":"${previous.recipient()}"}"""
            keysMoved = false
        }
        val env = FakeEnvironment(device)
        env.periodOpen = false
        env.authentication = Result.success { current }
        env.previous = { previous }
        env.move = true
        val model = MainModel(env)
        env.redraw = model::render
        model.render()
        env.finishAll()
        model.unlock()
        env.finishAll()
        assertEquals(listOf(current.recipient()), device.changedTo)
        assertEquals(current to previous, device.unlockedMoving)
        val route = model.ui.route as Route.Stores
        assertEquals(listOf("text ${R.string.keys_move_server_waiting} []"), route.keyMove)
        assertEquals(KeyMove(emptyList(), serverWaiting = true, done = false, deviceRecipient = current.recipient()), env.vault.keyMove)
    }

    @Test
    fun aMoveIsDoneOnceNoStoreKeepsKeysForThePreviousRecipient() {
        val device = FakeDevice().apply { state = """{"recipient":"${current.recipient()}"}""" }
        val vault = Vault({ device }, FileSource(FakeFileStores(), FakeStoreFileList(), FakeDocuments()))
        vault.open(Identities(current, previous, move = true))
        assertEquals(KeyMove(emptyList(), serverWaiting = false, done = true, deviceRecipient = current.recipient()), vault.keyMove)
        assertTrue(device.changedTo.isEmpty())
    }

    @Test
    fun aFailedChangeOfKeysLeavesTheDeviceOpenAndTheMoveUndone() {
        val device = FakeDevice().apply {
            state = """{"recipient":"${previous.recipient()}"}"""
            changeKeysError = MobileException.Network("offline")
        }
        val vault = Vault({ device }, FileSource(FakeFileStores(), FakeStoreFileList(), FakeDocuments()))
        vault.open(Identities(current, previous, move = true))
        assertTrue(device.unlocked)
        assertEquals(listOf(current), device.unlockedWith)
        assertEquals(false, vault.keyMove?.done)
        assertEquals(false, vault.keyMove?.serverWaiting)
    }

    @Test
    fun autofillMovesNothing() {
        val device = FakeDevice().apply { state = """{"recipient":"${previous.recipient()}"}""" }
        val vault = Vault({ device }, FileSource(FakeFileStores(), FakeStoreFileList(), FakeDocuments()))
        vault.open(Identities(current, previous))
        assertTrue(device.changedTo.isEmpty())
        assertNull(vault.keyMove)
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
