// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The audit screen on the phones of Alice, an admin, and of Bob, a member,
 * against a pasejo server each test starts with an organization of its own.
 * The phones reach it through a proxy that can alter what it answers.
 */
class ServerAuditTest {
    private lateinit var provider: OidcProvider
    private lateinit var server: LocalServer
    private lateinit var proxy: TamperingProxy
    private lateinit var alice: CommandLine
    private lateinit var org: String
    private lateinit var genesis: String

    private fun binary(property: String) = File(requireNotNull(System.getProperty(property)) { "$property is not set" })

    @Before
    fun start() {
        provider = OidcProvider()
        server = LocalServer(binary("pasejo.server"), provider)
        proxy = TamperingProxy(server)
        alice = CommandLine(binary("pasejo.cli"), server, provider)
        alice.login("alice")
        alice.createOrg("acme").let { (id, hash) ->
            org = id
            genesis = hash
        }
        alice.ok("store", "create-remote", "team", "--default")
    }

    @After
    fun stop() {
        if (::alice.isInitialized) alice.close()
        if (::proxy.isInitialized) proxy.close()
        if (::server.isInitialized) server.close()
        if (::provider.isInitialized) provider.close()
    }

    private fun phone(subject: String) = server.enrolled(provider, subject, org, genesis, address = proxy.url)

    /** The audit screen on `phone`, opened on the organization's trail. */
    private class Screen(val phone: Phone) {
        val env = FakeEnvironment(phone.device)
        val model = MainModel(env)

        init {
            env.redraw = model::render
            phone.device.unlock(phone.identity)
            model.render()
            env.finishAll()
            model.openAudit()
            env.finishAll()
        }

        val chain get() = (model.ui.route as Route.Audit).chain
        val events get() = requireNotNull(chain.pages.events) { "${chain.pages}" }

        fun select(tab: AuditTab) {
            model.selectAudit(tab)
            env.finishAll()
        }

        fun refresh() {
            model.refreshAudit()
            env.finishAll()
        }

        fun verify(): AuditCheck {
            model.verifyAudit()
            env.finishVerifications()
            env.finishAll()
            return chain.check
        }

        fun summary(): AuditSummary = verify().let { (it as? AuditCheck.Verified ?: error("$it")).summary }
    }

    @Test
    fun anAdminReadsAndVerifiesBothTrailsAndTheNextCheckCoversOnlyNewEvents() {
        val phone = phone("alice").also(alice::approve)
        val screen = Screen(phone)
        assertEquals(1L, screen.events.rows.first().seq)
        assertTrue("${screen.events.rows}", screen.events.rows.any { it.actor?.startsWith("alice", ignoreCase = true) == true })
        assertEquals(emptyList<OfflinePeriod>(), screen.events.periods)

        val before = phone.device.state()
        val first = screen.summary()
        assertNotNull(first.cosignatures)
        assertTrue("$first", first.events >= screen.events.rows.size)
        assertNotEquals(before, phone.device.state())
        assertEquals(phone.device.state(), screen.env.saved)
        // The server records the reads of the first check as events of their own.
        val second = screen.summary()
        assertTrue("$first, then $second", second.events in 1 until first.events)
        assertEquals(first.lastSeq!! + second.events, second.lastSeq)

        screen.select(AuditTab.ACCOUNT)
        assertTrue(screen.events.rows.isNotEmpty())
        assertEquals(null, screen.summary().cosignatures)
    }

    @Test
    fun aMemberIsRefusedTheOrganizationsTrailAndVerifiesTheirOwn() {
        val phone = phone("bob")
        alice.ok("org", "role", "bob@example.com", "member")
        alice.approve(phone)
        alice.ok("store", "grant", "bob@example.com", "reader")
        val screen = Screen(phone)
        assertEquals(AuditPages.Unavailable(AuditUnavailable.NOT_PERMITTED), screen.chain.pages)
        screen.select(AuditTab.ACCOUNT)
        assertTrue(screen.events.rows.isNotEmpty())
        assertTrue(screen.summary().events > 0)
    }

    @Test
    fun aPeriodOfOfflineReadsShowsFromWhenToWhen() {
        val screen = Screen(phone("alice").also(alice::approve))
        alice.ok("org", "settings", "--offline-reads", "true")
        screen.refresh()
        assertEquals(null, screen.events.periods.single().until)
        alice.ok("org", "settings", "--offline-reads", "false")
        screen.refresh()
        assertNotNull(screen.events.periods.single().until)
    }

    @Test
    fun anAlteredEventFailsTheCheckAndAnIntactTrailTakesThatBack() {
        val screen = Screen(phone("alice").also(alice::approve))
        proxy.rewriteEvents = { events -> if (events.length() > 0) events.getJSONObject(0).put("action", "nothing.happened") }
        assertTrue("${screen.verify()}", screen.chain.check is AuditCheck.Untrusted)
        proxy.rewriteEvents = {}
        assertTrue(screen.summary().events > 0)
    }
}
