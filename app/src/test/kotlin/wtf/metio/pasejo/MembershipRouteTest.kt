// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.FakeDevice.Joined
import wtf.metio.pasejo.core.Founding
import wtf.metio.pasejo.core.FoundingRefusal
import wtf.metio.pasejo.core.FoundingRequestState
import wtf.metio.pasejo.core.InvalidReason
import wtf.metio.pasejo.core.MobileException

/** How the main screen gives a signed-in phone its organization: founding, joining, and what stays reachable meanwhile. */
class MembershipRouteTest {
    private val server = "https://pasejo.example"
    private val token = "pasejo-invite-" + "t".repeat(43)
    private val invitation = "$server $ORG_ID $GENESIS $token"
    private val mayFound = Founding(mayFound = true, request = null, inviteOnly = false, mayRequest = false)
    private val personal = StoreFile("file-1", "content://1", "Personal", "personal.age")
    private val unreachable = MobileException.Network("offline")

    private fun device() = FakeDevice().apply {
        organization = null
        enrollment = null
        unlocked = false
        founding = mayFound
    }

    private fun start(
        device: FakeDevice = device(),
        vararg files: StoreFile,
        setup: SetupValues = SetupValues(server, "", "", ""),
        prepare: FakeEnvironment.() -> Unit = {},
    ): Pair<MainModel, FakeEnvironment> {
        val env = FakeEnvironment(device, *files)
        env.setup = setup
        files.forEach { env.documents[it.uri] = "mail=hunter2" }
        env.periodOpen = false
        env.prepare()
        val model = MainModel(env)
        env.redraw = model::render
        model.render()
        env.finishAll()
        return model to env
    }

    private fun MainModel.choice() = ui.route as? Route.Choice ?: throw AssertionError("no choice: ${ui.route}")
    private fun MainModel.form() = ui.route as? Route.JoinOrganization ?: throw AssertionError("no join form: ${ui.route}")
    private fun invalid(reason: InvalidReason) = MobileException.Invalid(reason)

    /** The join form, filled from the invitation. */
    private fun filled(device: FakeDevice = device(), vararg files: StoreFile): Pair<MainModel, FakeEnvironment> {
        val (model, env) = start(device, *files)
        if (files.isNotEmpty()) model.openChoice()
        env.finishAll()
        model.openJoin()
        assertTrue(model.pasteInvitation(invitation))
        assertEquals(JoinDraft(ORG_ID, GENESIS, token), model.form().draft)
        return model to env
    }

    @Test
    fun aPhoneWithoutAnOrganizationIsOfferedTheChoiceInEveryBuild() {
        for (signUp in listOf(true, false)) {
            val device = device()
            val (model, _) = start(device) { signUpAvailable = signUp }
            assertEquals(Route.Choice(server, mayFound, asking = false), model.ui.route)
            assertFalse(model.ui.navigable)
            assertEquals(0, device.joins)
        }
    }

    @Test
    fun theChoiceIsDrawnBeforeTheServerSaysWhetherTheAccountMayFound() {
        val env = FakeEnvironment(device()).apply { setup = SetupValues(server, "", "", "") }
        val model = MainModel(env)
        env.redraw = model::render
        model.render()
        assertEquals(Route.Choice(server, null, asking = true), model.ui.route)
        // Joining waits for no answer about founding.
        model.openJoin()
        env.finishAll()
        assertTrue("${model.ui.route}", model.ui.route is Route.JoinOrganization)
    }

    @Test
    fun aKnownOrganizationIsJoinedWithoutTheChoice() {
        val managed = device()
        start(managed) { this.managed = ManagedConfig(organization = "company", genesisHash = "hash") }
        assertEquals(listOf(Joined("company", "hash", null)), managed.joined)
        val setUp = device()
        start(setUp, setup = SetupValues(server, "acme", "genesis", ""))
        assertEquals(listOf(Joined("acme", "genesis", null)), setUp.joined)
    }

    @Test
    fun halfAManagedOrganizationOpensTheFormWithThatHalfLockedAndOffersNoFounding() {
        val organization = device()
        val (model, _) = start(organization) { managed = ManagedConfig(organization = "company") }
        assertEquals(Route.JoinOrganization(server, JoinDraft(org = "company"), orgManaged = true, cancellable = false), model.ui.route)
        assertFalse(model.ui.navigable)
        model.openFounding()
        assertTrue("${model.ui.route}", model.ui.route is Route.JoinOrganization)
        assertEquals(0, organization.foundingAsked)
        model.editJoin(JoinDraft("other", "typed"))
        model.render()
        assertEquals("company", model.form().draft.org)

        val (second, _) = start { managed = ManagedConfig(genesisHash = "hash") }
        assertEquals(Route.JoinOrganization(server, JoinDraft(fingerprint = "hash"), fingerprintManaged = true, cancellable = false), second.ui.route)
    }

    @Test
    fun aManagedOrganizationTakesNoInvitationToAnother() {
        val (model, env) = start { managed = ManagedConfig(organization = "company") }
        assertTrue(model.pasteInvitation(invitation))
        assertEquals(env.text(R.string.paste_other_organization), model.form().pasteProblem)
        assertEquals(JoinDraft(org = "company"), model.form().draft)
    }

    @Test
    fun aSingleValueOfTheSetUpPrefillsTheForm() {
        val (model, _) = start(setup = SetupValues(server, "acme", "", ""))
        model.choice()
        model.openJoin()
        assertEquals(JoinDraft(org = "acme"), model.form().draft)
    }

    @Test
    fun everyAnswerAboutFoundingIsShownAndAskedAgainOnReturn() {
        val answers = listOf(
            mayFound,
            Founding(mayFound = false, request = null, inviteOnly = false, mayRequest = false),
            Founding(mayFound = false, request = FoundingRequestState.NONE, inviteOnly = true, mayRequest = true),
            Founding(mayFound = false, request = FoundingRequestState.PENDING, inviteOnly = true, mayRequest = false),
            Founding(mayFound = false, request = FoundingRequestState.DECLINED, inviteOnly = true, mayRequest = true),
        )
        val device = device()
        val (model, env) = start(device)
        for ((index, answer) in answers.withIndex()) {
            device.founding = answer
            model.resume()
            env.finishAll()
            assertEquals(answer, model.choice().founding)
            assertEquals(index + 2, device.foundingAsked)
        }
        model.render()
        env.finishAll()
        assertEquals("a redraw does not ask again", answers.size + 1, device.foundingAsked)
    }

    @Test
    fun aServerThatCannotSayLeavesFoundingToItsAnswer() {
        val (model, _) = start(device().apply { foundingError = unreachable })
        assertEquals(Route.Choice(server, null, asking = false), model.ui.route)
        model.openFounding()
        assertEquals(Route.FoundOrganization("", serverDecides = true), model.ui.route)
    }

    @Test
    fun theRequestForEarlyAccessIsSentFromTheMainScreen() {
        val device = device().apply { founding = Founding(mayFound = false, request = FoundingRequestState.NONE, inviteOnly = true, mayRequest = true) }
        val (model, env) = start(device)
        model.openFoundingRequest()
        device.requestError = unreachable
        model.sendFoundingRequest("a team")
        env.finishAll()
        val failed = model.ui.route as Route.RequestFounding
        assertEquals("a team", failed.note)
        assertEquals(env.describe(unreachable), failed.problem)
        device.requestError = null
        model.sendFoundingRequest(" ")
        env.finishAll()
        assertEquals(listOf<String?>(null), device.requested)
        assertEquals(FoundingRequestState.PENDING, model.choice().founding?.request)
    }

    @Test
    fun foundingSavesTheStateBeforeTheRequestAndEndsAtTheLockedScreen() {
        val device = device()
        val (model, env) = start(device)
        model.openFounding()
        val saves = env.saves
        model.found(" Acme ")
        assertTrue(model.ui.route is Route.Busy)
        env.finish()
        assertEquals("before and after the request", saves + 2, env.saves)
        env.finishAll()
        assertEquals("org-1", device.organization)
        assertTrue("${model.ui.route}", model.ui.route is Route.Locked)
        assertEquals(MembershipStep.Closed, env.membership)
    }

    @Test
    fun aLostAnswerLeavesTheFoundingToFinishAndCreatesNoSecondOne() {
        val device = device().apply { finishErrors += unreachable }
        val (model, env) = start(device)
        model.openFounding()
        model.found("Acme")
        env.finishAll()
        assertEquals("Acme", model.choice().pendingFounding)
        assertEquals(env.describe(unreachable), model.choice().problem)
        model.openJoin()
        env.finishAll()
        assertEquals("joining would leave the organization behind", "Acme", model.choice().pendingFounding)
        // The app ends and starts again.
        val (restarted, again) = start(device)
        assertEquals("Acme", restarted.choice().pendingFounding)
        restarted.finishFounding()
        again.finishAll()
        assertEquals("org-1", device.organization)
        assertNull(device.waitingFounding)
    }

    @Test
    fun aFoundingThatWaitsComesBeforeAManagedOrSetUpOrganization() {
        for (managed in listOf(true, false)) {
            val device = device().apply { waitingFounding = "Acme" }
            val (model, _) = start(device, setup = SetupValues(server, "acme", "genesis", "")) {
                if (managed) this.managed = ManagedConfig(organization = "company", genesisHash = "hash")
            }
            assertEquals("Acme", model.choice().pendingFounding)
            assertEquals(0, device.joins)
            assertEquals(0, device.foundingAsked)
        }
    }

    @Test
    fun aRefusedFoundingReturnsToTheChoiceAndABadNameToTheForm() {
        val refused = MobileException.Refused("no")
        val device = device().apply { finishErrors += refused }
        val (model, env) = start(device)
        model.openFounding()
        model.found("Acme")
        env.finishAll()
        assertEquals(env.describe(refused), model.choice().problem)
        assertNull(model.choice().pendingFounding)
        val clock = MobileException.Founding(FoundingRefusal.CLOCK_SET_BACK)
        device.finishErrors += clock
        model.openFounding()
        model.found("Acme")
        env.finishAll()
        assertEquals(Route.FoundOrganization("Acme", env.describe(clock)), model.ui.route)
    }

    @Test
    fun anInvitationIsRedeemedOnceAndTheWaitNamesTheAdmin() {
        val device = device()
        val (model, env) = filled(device)
        model.joinOrganization()
        assertFalse("the token leaves before it is sent", "${(env.membership as MembershipStep.Joining).draft.token}".isNotEmpty())
        device.orgActive = false
        env.finishAll()
        assertEquals(listOf(Joined(ORG_ID, GENESIS, token)), device.joined)
        assertEquals(R.string.locked_invited, (model.ui.route as Route.Locked).membership)
        assertEquals("the values stay out of the set-up", SetupValues(server, "", "", ""), env.setup)
        device.orgActive = true
        model.checkAgain()
        env.finishAll()
        assertNull((model.ui.route as Route.Locked).membership)
        assertEquals(MembershipStep.Closed, env.membership)
    }

    @Test
    fun withoutATokenThePhoneAsksNobodyAboutAnInvitation() {
        val device = device()
        val (model, env) = start(device)
        model.openJoin()
        model.editJoin(JoinDraft(" $ORG_ID ", " $FINGERPRINT "))
        device.orgActive = false
        model.joinOrganization()
        env.finishAll()
        assertEquals(listOf(Joined(ORG_ID, FINGERPRINT, null)), device.joined)
        assertEquals(R.string.locked_not_invited, (model.ui.route as Route.Locked).membership)
    }

    @Test
    fun aFailureBeforeTheRedeemingPutsTheTokenBack() {
        val errors = listOf(
            invalid(InvalidReason.NOT_AN_IDENTIFIER),
            invalid(InvalidReason.NOT_A_FINGERPRINT),
            invalid(InvalidReason.FINGERPRINT_MISMATCH),
            invalid(InvalidReason.OTHER_ORGANIZATION),
            MobileException.Founding(FoundingRefusal.WAITING),
        )
        for (error in errors) {
            val (model, env) = filled(device().apply { joinError = error })
            model.joinOrganization()
            env.finishAll()
            assertEquals(Route.JoinOrganization(server, JoinDraft(ORG_ID, GENESIS, token), problem = env.describe(error)), model.ui.route)
        }
    }

    @Test
    fun aFailureAfterwardsDropsTheTokenAndOffersTheJoinWithoutIt() {
        val cases = mapOf(
            invalid(InvalidReason.INVITATION_UNUSABLE) to SpentToken.UNUSABLE,
            invalid(InvalidReason.INVITATION_FOR_OTHER_ORGANIZATION) to SpentToken.OTHER_ORGANIZATION,
            unreachable to SpentToken.UNKNOWN,
            MobileException.Refused("no") to SpentToken.UNKNOWN,
        )
        for ((error, spent) in cases) {
            val device = device().apply { joinError = error }
            val (model, env) = filled(device)
            model.joinOrganization()
            env.finishAll()
            assertEquals(Route.JoinOrganization(server, JoinDraft(ORG_ID, GENESIS), problem = env.describe(error), spent = spent), model.ui.route)
            device.joinError = null
            model.joinWithoutInvitation()
            env.finishAll()
            assertEquals(Joined(ORG_ID, GENESIS, null), device.joined.last())
            assertTrue("${model.ui.route}", model.ui.route is Route.Locked)
        }
    }

    @Test
    fun anInvitationOfAnotherServerLeavesNothingBehind() {
        val device = device()
        val (model, env) = start(device)
        model.openJoin()
        assertTrue(model.pasteInvitation(invitation.replace(server, "https://other.example")))
        assertEquals(JoinDraft(), model.form().draft)
        assertEquals(env.text(R.string.paste_other_server, "https://other.example", server), model.form().pasteProblem)
        assertEquals(0, device.joins)
        assertFalse("half a text stays in the field", model.pasteInvitation("$server $ORG_ID"))
        assertEquals(env.text(R.string.paste_incomplete), model.form().pasteProblem)
        assertFalse(model.pasteInvitation("$invitation https://other.example"))
        assertEquals(env.text(R.string.paste_ambiguous), model.form().pasteProblem)
    }

    @Test
    fun theFormSurvivesANewActivityAndNotItsEnd() {
        val (_, env) = filled()
        val rotated = MainModel(env)
        rotated.render()
        assertEquals(token, rotated.form().draft.token)
        env.redraw = rotated::render
        rotated.back()
        env.finishAll()
        rotated.choice()
        rotated.openJoin()
        assertEquals(JoinDraft(), rotated.form().draft)
    }

    @Test
    fun aFailedJoinOfTheSetUpOpensTheFormAndBackLeadsToTheChoice() {
        val error = invalid(InvalidReason.FINGERPRINT_MISMATCH)
        val device = device().apply { joinError = error }
        val (model, env) = start(device, setup = SetupValues(server, "acme", "genesis", "key"))
        assertEquals(Route.JoinOrganization(server, JoinDraft("acme", "genesis"), problem = env.describe(error)), model.ui.route)
        model.render()
        env.finishAll()
        assertEquals("a redraw does not join again", 1, device.joins)
        model.back()
        env.finishAll()
        model.choice()
        assertEquals(SetupValues(server, "", "", "key"), env.setup)
    }

    @Test
    fun theStoreFilesStayReachableFromEveryStep() {
        val (model, env) = start(device(), personal)
        assertTrue((model.ui.route as Route.FilesLocked).choose)
        val steps = listOf({}, model::openFounding, model::openFoundingRequest, model::openJoin)
        for ((index, open) in steps.withIndex()) {
            model.openChoice()
            env.finishAll()
            open()
            env.finishAll()
            assertTrue("$index", model.ui.navigable)
            var backs = 0
            while (model.ui.route !is Route.FilesLocked) {
                check(backs++ < 3) { "no way back from step $index: ${model.ui.route}" }
                model.back()
                env.finishAll()
            }
        }
        model.unlock()
        env.finishAll()
        val stores = model.ui.route as Route.Stores
        assertTrue(stores.choose)
        assertFalse(stores.join)
        assertEquals(listOf("Personal"), stores.stores.map { it.label })
    }

    @Test
    fun aSignInOpensTheChoiceBesideStoreFiles() {
        val device = device().apply { signedIn = false }
        val (model, env) = start(device, personal)
        assertTrue((model.ui.route as Route.FilesLocked).signIn)
        device.signedIn = true
        model.finishSignIn("redirect")
        env.finishAll()
        assertTrue(model.choice().cancellable)
    }

    @Test
    fun aSignInAgainKeepsAMemberWhereItWas() {
        val device = FakeDevice().apply {
            signedIn = false
            unlocked = false
        }
        val (model, env) = start(device)
        device.signedIn = true
        model.finishSignIn("redirect")
        env.finishAll()
        assertTrue("${model.ui.route}", model.ui.route is Route.Locked)
        assertEquals(MembershipStep.Closed, env.membership)
    }

    @Test
    fun aFoundingThatWaitsIsNamedBesideTheStoreFiles() {
        val (model, env) = start(device().apply { waitingFounding = "Acme" }, personal)
        val locked = model.ui.route as Route.FilesLocked
        assertTrue(locked.choose)
        assertEquals(env.describe(MobileException.Founding(FoundingRefusal.WAITING)), locked.deviceProblem)
    }

    @Test
    fun anEnrollmentThatVanishedJoinsWithThePinnedValues() {
        val device = device()
        val (model, env) = start(device)
        model.openFounding()
        model.found("Acme")
        env.finishAll()
        device.enrollment = null
        device.joined.clear()
        model.checkAgain()
        env.finishAll()
        assertEquals(listOf(Joined("org-1", "founded", null)), device.joined)
        assertTrue("${model.ui.route}", model.ui.route is Route.Locked)
    }

    @Test
    fun forgettingTheServerTakesTheOrganizationAndTheToken() {
        for (forget in listOf(MainModel::forgetServer, MainModel::reset)) {
            val (model, env) = filled()
            env.setup = SetupValues(server, "acme", "genesis", "key")
            forget(model)
            env.finishAll()
            assertEquals(MembershipStep.Closed, env.membership)
            assertEquals(SetupValues(server, "", "", "key"), env.setup)
        }
    }

    @Test
    fun aSetUpThatFailsKeepsWhatWasEntered() {
        val env = FakeEnvironment(null).apply { createError = unreachable }
        val model = MainModel(env)
        env.redraw = model::render
        val values = SetupValues(server, "acme", "genesis", "key")
        model.create(values)
        env.finishAll()
        assertTrue(model.ui.route is Route.Failed)
        assertEquals(values, env.setup)
    }
}
