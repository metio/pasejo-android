// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import wtf.metio.pasejo.core.Device
import wtf.metio.pasejo.core.GrantHolder
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.ReviewDecision

/**
 * Access reviews from a phone against a pasejo server each test starts with
 * an organization of its own. Alice founded it on a computer, and the phone
 * is Bob's, who reads the store `team`.
 */
class ReviewsServerTest {
    private lateinit var provider: OidcProvider
    private lateinit var server: LocalServer
    private lateinit var alice: CommandLine
    private lateinit var env: FakeEnvironment
    private lateinit var model: MainModel

    private fun binary(property: String) = File(requireNotNull(System.getProperty(property)) { "$property is not set" })

    @Before
    fun start() {
        provider = OidcProvider()
        server = LocalServer(binary("pasejo.server"), provider)
        alice = CommandLine(binary("pasejo.cli"), server, provider)
        alice.login("alice")
        val (org, genesis) = alice.createOrg("acme")
        alice.ok("store", "create-remote", "team", "--default")

        val identity = pqIdentity()
        val device = Device.create(server.url, "Bob's phone", softwareSigner(), identity, emptyList())
        device.connect(null)
        provider.subject = "bob"
        device.finishSignIn(requireNotNull(server.followToCallback(device.startSignIn(MainActivity.REDIRECT)).location))
        device.join(org, genesis)
        alice.ok("org", "role", BOB_EMAIL, "member")
        alice.ok("org", "approve", device.deviceId(), "--fingerprint", device.fingerprint())
        alice.ok("store", "grant", BOB_EMAIL, "reader")
        alice.ok("org", "actions", "--run")
        device.unlock(identity)

        env = FakeEnvironment(device).also {
            it.authentication = Result.success { identity }
            it.time = System.currentTimeMillis()
        }
        model = MainModel(env)
        env.redraw = model::render
    }

    @After
    fun stop() {
        if (::alice.isInitialized) alice.close()
        if (::server.isInitialized) server.close()
        if (::provider.isInitialized) provider.close()
    }

    private fun openReviews(): Route.Reviews {
        model.openOrganization()
        env.finishAll()
        model.openReviews()
        env.finishAll()
        return model.ui.route as Route.Reviews
    }

    private val shown get() = model.ui.route as Route.Review

    @Test
    fun aReviewOpenedOnTheComputerIsDecidedOnThePhone() {
        val day = LocalDate.now(ZoneOffset.UTC).plusDays(7)
        alice.ok("org", "review", "open", "--reviewer", BOB_EMAIL, "--due", "$day")
        val listed = openReviews()
        val board = requireNotNull(listed.board) { "${listed.problem}" }
        assertTrue("a reader opens no review", board.openable.isEmpty())
        val row = board.reviews.single()
        assertEquals("team", row.storeLabel)
        assertEquals(dueOf(day.toEpochDay() * 86_400_000), row.due)
        assertEquals(ReviewState.OPEN, row.state)
        assertEquals(1, row.waitingForYou)
        assertTrue(row.items.none { it.gone })

        model.showReview(row.review)
        val founder = shown.row.items.single { it.decidable }
        val own = shown.row.items.single { it.yours }
        model.decide(row.review, founder.holder, ReviewDecision.KEEP)
        env.finishAll()
        assertEquals("${shown.problem}", ReviewDecision.KEEP, shown.row.items.single { it.key == founder.key }.decision)
        model.decide(row.review, founder.holder, ReviewDecision.REVOKE)
        env.finishAll()
        assertTrue(shown.row.items.single { it.key == founder.key }.revokePending)
        assertTrue(alice.ok("org", "review", "list").contains("revoke"))

        // The screen offers no decision on one's own access; the server refuses it too.
        val refusal = runCatching { env.device!!.decideReview(row.review, own.holder, ReviewDecision.KEEP) }.exceptionOrNull()
        assertTrue("$refusal", refusal is MobileException.Refused)
        assertEquals(R.string.review_decide_refused, reviewErrorText(R.string.review_decide_refused, requireNotNull(refusal))?.text)
    }

    @Test
    fun anAdminOpensAReviewOnThePhone() {
        alice.ok("org", "role", BOB_EMAIL, "admin")
        openReviews()
        model.startReview()
        val form = model.ui.route as Route.OpenReview
        assertEquals("the only store comes chosen", form.stores.single().store, form.draft.store)
        val founder = form.reviewers.single { !it.you }
        model.toggleReviewer(founder.user)
        model.chooseReviewDay(utcDayOf(env.time))
        model.submitReview()
        env.finishAll()
        assertEquals(listOf(founder.name), shown.row.reviewers)
        assertTrue(alice.ok("org", "review", "list").contains(shown.row.review))
        assertEquals(setOf(GrantHolder.User(founder.user), GrantHolder.User(requireNotNull(form.reviewers.single { it.you }).user)), shown.row.items.map { it.holder }.toSet())
    }

    private companion object {
        const val BOB_EMAIL = "bob@example.com"
    }
}
