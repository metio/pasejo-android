// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.io.File
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import wtf.metio.pasejo.core.DecryptionIdentity
import wtf.metio.pasejo.core.Device
import wtf.metio.pasejo.core.OrgChange
import wtf.metio.pasejo.core.OrgRole
import wtf.metio.pasejo.core.RoleChoice

/**
 * Changes of roles and teams from the organization's screens, against a
 * pasejo server each test starts with an organization of its own. Alice is
 * its admin with a computer and a phone, and Bob's phone reads the store
 * `team` through a grant of his own.
 */
class OrganizationChangesServerTest {
    /** A phone's device and the identity that opens its store keys. */
    private class Phone(val device: Device, val identity: DecryptionIdentity)

    private lateinit var provider: OidcProvider
    private lateinit var server: LocalServer
    private lateinit var alice: CommandLine
    private lateinit var org: String
    private lateinit var genesis: String
    private lateinit var phone: Phone
    private lateinit var bobsPhone: Phone

    private fun binary(property: String) = File(requireNotNull(System.getProperty(property)) { "$property is not set" })

    /** A phone signed in as `subject` and enrolled in the organization, waiting for approval. */
    private fun enrolled(subject: String): Phone {
        val identity = pqIdentity()
        val device = Device.create(server.url, "$subject's phone", softwareSigner(), identity, emptyList())
        device.connect(null)
        provider.subject = subject
        device.finishSignIn(requireNotNull(server.followToCallback(device.startSignIn(MainActivity.REDIRECT)).location))
        device.join(org, genesis)
        return Phone(device, identity)
    }

    private fun approve(phone: Phone) {
        alice.ok("org", "approve", phone.device.deviceId(), "--fingerprint", phone.device.fingerprint())
        alice.ok("org", "actions", "--run")
    }

    @Before
    fun start() {
        provider = OidcProvider()
        server = LocalServer(binary("pasejo.server"), provider)
        alice = CommandLine(binary("pasejo.cli"), server, provider)
        alice.login("alice")
        alice.createOrg("acme").let { (id, hash) ->
            org = id
            genesis = hash
        }
        alice.ok("store", "create-remote", "team", "--default")
        alice.ok("secret", "add", "mail", input = "hunter2\n")
        phone = enrolled("alice")
        approve(phone)
        bobsPhone = enrolled("bob")
        alice.ok("org", "role", BOB, "member")
        approve(bobsPhone)
        alice.ok("store", "grant", BOB, "reader")
        phone.device.unlock(phone.identity)
        bobsPhone.device.unlock(bobsPhone.identity)
    }

    @After
    fun stop() {
        if (::alice.isInitialized) alice.close()
        if (::server.isInitialized) server.close()
        if (::provider.isInitialized) provider.close()
    }

    /** The organization screen on Alice's phone, read from the server. */
    private inner class Screen {
        val env = FakeEnvironment(phone.device).also { it.authentication = Result.success { phone.identity } }
        val model = MainModel(env)

        init {
            env.redraw = model::render
            model.openOrganization()
            env.finishAll()
        }

        val shown: Organization
            get() = when (val route = model.ui.route) {
                is Route.Organization -> requireNotNull(route.org) { "${route.problem}" }
                is Route.OrgTeam -> route.org
                else -> error("$route")
            }

        fun user(email: String) = shown.members.single { it.email == email }.user

        fun change(change: OrgChange): ChangeResult? {
            model.changeOrg(requireNotNull(model.review(change)) { "$change cannot be made" })
            env.finishAll()
            return env.orgReport?.result
        }

        fun recorded(change: OrgChange): FollowUp {
            val result = change(change)
            assertTrue("$result", result is ChangeResult.Recorded)
            return requireNotNull((result as ChangeResult.Recorded).followUp)
        }
    }

    @Test
    fun aRoleAndATeamChangedOnThePhoneReachTheComputer() {
        val screen = Screen()
        val bob = screen.user(BOB)
        screen.recorded(OrgChange.SetRole(bob, RoleChoice.APPROVER))
        assertTrue(alice.ok("org", "members").lines().any { BOB in it && "approver" in it })

        screen.recorded(OrgChange.CreateTeam("ops"))
        assertTrue(alice.ok("org", "team", "list").contains("ops"))
        alice.ok("store", "grant", "ops", "writer")
        screen.model.refreshOrganization()
        screen.env.finishAll()
        val team = screen.shown.teams.single { it.name == "ops" }.team
        screen.model.openTeam(team)
        screen.recorded(OrgChange.SetTeamMember(team, bob, member = true))
        assertTrue(alice.ok("org", "team", "list").contains(BOB))
        assertEquals(1, screen.model.review(OrgChange.DeleteTeam(team))?.access?.size)
        screen.recorded(OrgChange.DeleteTeam(team))
        assertFalse(alice.ok("org", "team", "list").contains("ops"))
        assertTrue("the team's grant went with it", screen.shown.stores.single().grants.none { it.team })
    }

    @Test
    fun aRemovedMembersPhoneLosesTheStoreAndTheStoreWaitsForNewKeys() {
        val screen = Screen()
        assertEquals("hunter2", bobsPhone.device.reveal(bobsPhone.device.stores().single().id, "mail").takeText().trimEnd())
        val left = screen.recorded(OrgChange.SetRole(screen.user(BOB), RoleChoice.REMOVE))
        assertEquals(listOf("team"), left.newKeys)
        assertFalse(left.returns)
        assertTrue(runCatching { bobsPhone.device.unlock(bobsPhone.identity) }.isFailure || bobsPhone.device.stores().isEmpty())
        assertFalse(alice.ok("org", "members").contains(BOB))
        alice.ok("org", "actions", "--run")
        assertTrue(phone.device.pendingActions().isEmpty())
    }

    @Test
    fun aMemberRemovedWhileTheDialogIsOpenStaysOut() {
        val screen = Screen()
        val change = OrgChange.SetRole(screen.user(BOB), RoleChoice.APPROVER)
        val review = requireNotNull(screen.model.review(change))
        alice.ok("org", "role", BOB, "none")
        screen.model.changeOrg(review)
        screen.env.finishAll()
        assertEquals(ChangeResult.Stale, screen.env.orgReport?.result)
        assertFalse(alice.ok("org", "members").contains(BOB))
    }

    @Test
    fun removingAnAdminWaitsForASecondOneWhenTheOrganizationAsksForTwo() {
        alice.ok("org", "role", BOB, "admin")
        val asked = alice.ok("org", "settings", "--two-admin", "true")
        val settings = requireNotNull(Regex("Proposal (\\S+) waits").find(asked)) { asked }.groupValues[1]
        bobsPhone.device.cosign(settings)
        val screen = Screen()
        assertTrue(screen.shown.settings.twoAdmin)
        val bob = screen.user(BOB)
        assertEquals(CoSigner.ONLY_THE_PERSON, screen.model.review(OrgChange.SetRole(bob, RoleChoice.REMOVE))?.coSigner)
        assertEquals(ChangeResult.Proposed, screen.change(OrgChange.SetRole(bob, RoleChoice.REMOVE)))
        assertEquals(OrgRole.ADMIN, screen.shown.members.single { it.user == bob }.role)
        val proposal = phone.device.proposals().single()
        assertEquals(ROLE_PROPOSAL, proposal.kind)
        assertEquals(phone.device.deviceId(), proposal.author)
    }

    @Test
    fun aRemovedPersonTheDirectoryStillListsIsAnnouncedAsComingBack() {
        val token = requireNotNull(Regex("pasejo-scim-\\S+").find(alice.ok("org", "scim-token", "create"))).value
        val created = postJson("${server.url}/scim/v2/$org/Users", token, JSONObject().put("userName", CAROL))
        assertEquals(created.body, 201, created.status)
        alice.ok("org", "actions", "--run")
        val screen = Screen()
        val left = screen.recorded(OrgChange.SetRole(screen.user(CAROL), RoleChoice.REMOVE))
        assertTrue(left.returns)
        assertFalse(alice.ok("org", "members").contains(CAROL))
        // Running the pending actions is what the report warns about.
        alice.ok("org", "actions", "--run")
        assertTrue(alice.ok("org", "members").contains(CAROL))
    }

    private companion object {
        const val BOB = "bob@example.com"
        const val CAROL = "carol@example.com"
    }
}
