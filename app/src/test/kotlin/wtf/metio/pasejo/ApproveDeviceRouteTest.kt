// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.AdminRefusal
import wtf.metio.pasejo.core.ChangeOutcome
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.OrgChange

/** The person's other pending devices on the stores screen, and the approval of one of them. */
class ApproveDeviceRouteTest {
    private val org = "5a".repeat(16)
    private val laptop = "0b".repeat(16)
    private val tablet = "0c".repeat(16)
    private val link = approvalLink(org, laptop, FAKE_FINGERPRINT)

    private val device = FakeDevice().apply {
        organization = org
        pendingOwn += listOf(ownPending(laptop), ownPending(tablet, "Tablet", automatic = true))
    }
    private val env = FakeEnvironment(device)
    private val model = MainModel(env).also {
        env.redraw = it::render
        it.render()
        env.finishAll()
    }

    private val stores get() = model.ui.route as Route.Stores
    private val approval get() = model.ui.route as Route.ApproveDevice
    private fun problem() = (approval.step as ApprovalStep.Typing).problem
    private fun text(id: Int) = "text $id []"

    @Test
    fun theStoresScreenListsThePersonsPendingDevices() {
        assertEquals(listOf(laptop to false, tablet to true), stores.pending.map { it.device to it.automatic })
        assertEquals(700L, stores.pending.first().requested)
        assertEquals(1, device.pendingAsked)
    }

    @Test
    fun aLockDropsTheListAndTheNextUnlockAsksAgain() {
        model.lock()
        env.finishAll()
        device.pendingOwn.clear()
        model.unlock()
        env.finishAll()
        assertEquals(emptyList<PendingRow>(), stores.pending)
        assertEquals(2, device.pendingAsked)
    }

    @Test
    fun theListIsReadAgainAfterAMinuteAndOnReturnButNotOnEveryRedraw() {
        model.render()
        env.finishAll()
        assertEquals(1, device.pendingAsked)
        env.time += PendingDevices.INTERVAL
        model.render()
        env.finishAll()
        assertEquals(2, device.pendingAsked)
        model.resume()
        env.finishAll()
        assertEquals(3, device.pendingAsked)
    }

    @Test
    fun offlineNothingIsAsked() {
        val offline = FakeDevice().apply { offline = true }
        val env = FakeEnvironment(offline)
        MainModel(env).render()
        env.finishAll()
        assertEquals(0, offline.pendingAsked)
    }

    @Test
    fun aFailedListIsNoErrorOnTheScreen() {
        device.pendingError = MobileException.Refused("no")
        model.resume()
        env.finishAll()
        assertEquals(emptyList<PendingRow>(), stores.pending)
        assertEquals(null, stores.problem)
    }

    @Test
    fun theAnswerLeavesAStoreOpenedMeanwhileInFront() {
        model.resume()
        model.openStore(teamStore)
        env.finishAll()
        assertTrue(model.ui.route is Route.Entries)
    }

    @Test
    fun openingTheApprovalApprovesNothing() {
        model.openPending(laptop)
        env.finishAll()
        assertEquals(laptop, approval.device)
        assertTrue(approval.canScan)
        assertTrue(model.ui.navigable)
        model.approveTyped()
        env.finishAll()
        assertEquals(emptyList<OrgChange>(), device.orgChanges)
        model.back()
        assertTrue(model.ui.route is Route.Stores)
    }

    @Test
    fun aDeviceTheOrganizationApprovesByItselfHasNoApproval() {
        model.openPending(tablet)
        model.openPending("unlisted")
        assertTrue(model.ui.route is Route.Stores)
    }

    @Test
    fun aMatchingScanIsSentOnceAsTheWholeLink() {
        model.openPending(laptop)
        model.startScan()
        assertEquals(ApprovalStep.Scanning, approval.step)
        assertTrue(model.scanned(link))
        assertEquals(ApprovalStep.Sending, approval.step)
        assertTrue(model.scanned(link))
        env.finishAll()
        assertEquals(listOf(OrgChange.ApproveDevice(laptop, link)), device.orgChanges)
        assertEquals(text(R.string.approved_notice), stores.approvalNotice)
        assertEquals(listOf(tablet), stores.pending.map { it.device })
    }

    @Test
    fun aScanOfAnotherDeviceOrOrganizationReachesNoCoreCall() {
        val others = mapOf(
            approvalLink(org, tablet, FAKE_FINGERPRINT) to R.string.scan_other_device,
            approvalLink("6b".repeat(16), laptop, FAKE_FINGERPRINT) to R.string.scan_other_organization,
        )
        model.openPending(laptop)
        for ((scanned, problem) in others) {
            model.startScan()
            assertTrue(model.scanned(scanned))
            env.finishAll()
            assertEquals(text(problem), problem())
        }
        assertEquals(emptyList<OrgChange>(), device.orgChanges)
    }

    @Test
    fun theCameraKeepsLookingPastOtherCodes() {
        model.openPending(laptop)
        model.startScan()
        assertFalse(model.scanned("https://pasejo.example"))
        assertEquals(ApprovalStep.Scanning, approval.step)
        model.stopScan()
        assertEquals(ApprovalStep.Typing(), approval.step)
    }

    @Test
    fun withoutTheCameraTheCodeCanStillBeTyped() {
        model.openPending(laptop)
        model.cameraUnavailable()
        assertEquals(text(R.string.scan_camera_denied), problem())
        env.hasCamera = false
        model.startScan()
        assertTrue(approval.step is ApprovalStep.Typing)
    }

    @Test
    fun typedTextIsPassedOnUnchanged() {
        model.openPending(laptop)
        model.typeApproval(" 6mg1 da22-31z6-tjb0")
        model.approveTyped()
        env.finishAll()
        assertEquals(listOf(OrgChange.ApproveDevice(laptop, " 6mg1 da22-31z6-tjb0")), device.orgChanges)
    }

    @Test
    fun aMismatchStaysOnTheScreenUntilThePersonTypesAgain() {
        device.administerError = MobileException.Admin(AdminRefusal.FingerprintMismatch)
        model.openPending(laptop)
        model.typeApproval(FAKE_CODE)
        model.approveTyped()
        env.finishAll()
        assertEquals(text(R.string.admin_fingerprint_mismatch), problem())
        assertEquals(FAKE_CODE, approval.typed)
        model.typeApproval("6")
        assertEquals(null, problem())
    }

    @Test
    fun anApprovalThatNeedsASecondAdminSaysSo() {
        device.changeOutcome = ChangeOutcome.Proposed("proposal-1")
        model.openPending(laptop)
        model.typeApproval(FAKE_CODE)
        model.approveTyped()
        env.finishAll()
        assertEquals(text(R.string.approval_proposed), stores.approvalNotice)
    }

    @Test
    fun notMineRefusesTheDeviceAndAsksAgain() {
        model.refuse(tablet)
        env.finishAll()
        assertEquals(listOf(tablet), device.refusedDevices)
        assertEquals(text(R.string.refused_notice), stores.approvalNotice)
        assertEquals(listOf(laptop), stores.pending.map { it.device })
        assertEquals(2, device.pendingAsked)
        model.openPending(laptop)
        model.refuse(laptop)
        env.finishAll()
        assertEquals(emptyList<PendingRow>(), stores.pending)
    }

    @Test
    fun aFailedRefusalShowsWhereItWasMade() {
        device.refuseError = MobileException.Admin(AdminRefusal.NotPending(laptop))
        model.refuse(laptop)
        env.finishAll()
        assertEquals(text(R.string.admin_not_pending), stores.problem)
        model.openPending(laptop)
        model.refuse(laptop)
        env.finishAll()
        assertEquals(text(R.string.admin_not_pending), problem())
    }

    @Test
    fun aLockDuringTheApprovalDropsItsResultAndTheTypedText() {
        model.openPending(laptop)
        model.typeApproval(FAKE_CODE)
        model.approveTyped()
        env.lock()
        env.finishAll()
        assertTrue(model.ui.route is Route.Locked)
        model.unlock()
        env.finishAll()
        assertEquals(null, stores.approvalNotice)
        model.openPending(tablet)
        assertTrue(model.ui.route is Route.Stores)
    }

    @Test
    fun aLockClosesTheApproval() {
        model.openPending(laptop)
        model.typeApproval(FAKE_CODE)
        model.lock()
        env.finishAll()
        model.unlock()
        env.finishAll()
        assertTrue(model.ui.route is Route.Stores)
        model.openPending(laptop)
        assertEquals("", approval.typed)
    }

    @Test
    fun theEndOfTheSessionClosesTheApproval() {
        model.openPending(laptop)
        device.signedIn = false
        model.render()
        assertFalse(model.ui.route is Route.ApproveDevice)
    }
}
