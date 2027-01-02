// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.io.File
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import wtf.metio.pasejo.core.Device
import wtf.metio.pasejo.core.FillRequest
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.StoreView
import wtf.metio.pasejo.core.WriteRefusal

/**
 * Writes to a server's store from the screens' models, against a pasejo
 * server this test starts with a provider that signs anyone in. Alice's
 * computer founds the organization and its store `team`; her phone is an
 * approved device of hers, and Bob's phone reads the store as a reader.
 */
class ServerWritesTest {
    companion object {
        private lateinit var provider: OidcProvider
        private lateinit var server: LocalServer
        private lateinit var alice: CommandLine
        private lateinit var phone: Phone
        private lateinit var bobsPhone: Phone
        private lateinit var org: String
        private lateinit var genesis: String

        private fun binary(property: String) = File(requireNotNull(System.getProperty(property)) { "$property is not set" })

        @BeforeClass
        @JvmStatic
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
            alice.ok("secret", "add", "mail", input = "hunter2\nuser: alice\n")
            phone = server.enrolled(provider, "alice", org, genesis)
            alice.approve(phone)
            bobsPhone = server.enrolled(provider, "bob", org, genesis)
            alice.ok("org", "role", "bob@example.com", "member")
            alice.approve(bobsPhone)
            alice.ok("store", "grant", "bob@example.com", "reader")
            phone.device.unlock(phone.identity)
            bobsPhone.device.unlock(bobsPhone.identity)
        }

        @AfterClass
        @JvmStatic
        fun stop() {
            if (::alice.isInitialized) alice.close()
            if (::server.isInitialized) server.close()
            if (::provider.isInitialized) provider.close()
        }
    }

    /** The main screen over `phone`'s real device, open. */
    private fun main(phone: Phone): Pair<MainModel, FakeEnvironment> {
        val env = FakeEnvironment(phone.device)
        env.authentication = Result.success { phone.identity }
        val model = MainModel(env)
        env.redraw = model::render
        return model to env
    }

    private fun team(phone: Phone): StoreView = phone.device.stores().single { it.label == "team" }

    private fun secretOnTheComputer(name: String) = alice.ok("secret", "show", name)

    @Test
    fun aWrongFingerprintPinsNothingAndTheRightOneJoinsAfterIt() {
        val device = Device.create(server.url, "carol's phone", softwareSigner(), pqIdentity(), emptyList())
        provider.subject = "carol"
        device.finishSignIn(requireNotNull(server.followToCallback(device.startSignIn(MainActivity.REDIRECT)).location))
        val env = FakeEnvironment(device)
        val model = MainModel(env)
        env.redraw = model::render
        // Another well-formed hash: the first character carries six whole bits.
        val wrong = (if (genesis.first() == 'A') "B" else "A") + genesis.drop(1)
        env.setup = SetupValues(server.url, org, wrong, "")
        model.render()
        env.finishAll()
        assertEquals(Route.Failed(env.text(R.string.invalid_fingerprint_mismatch)), model.ui.route)
        assertNull(device.organization())

        env.setup = SetupValues(server.url, org, genesis, "")
        model.render()
        env.finishAll()
        assertEquals(org, device.organization())
        assertTrue("${model.ui.route}", model.ui.route is Route.Locked)
        assertTrue(device.enrollment().pending)
    }

    @Test
    fun aSecretAddedOnThePhoneReachesTheComputer() {
        val (model, env) = main(phone)
        model.openStore(team(phone))
        model.addSecret()
        model.saveSecret("wiki", "phone-pw\nuser: alice")
        env.finishAll()
        assertEquals("wiki", (model.ui.route as Route.Entry).name)
        assertTrue(secretOnTheComputer("wiki").startsWith("phone-pw\nuser: alice"))
    }

    @Test
    fun aChangeTheComputerMadeIsShownBeforeThePhoneReplacesIt() {
        alice.ok("secret", "add", "--force", "shared", input = "first\n")
        val (model, env) = main(phone)
        // The phone lists the secret once it fetched the store's index again.
        phone.device.reveal(team(phone).id, "mail")
        model.openStore(team(phone))
        model.openEntry("shared")
        model.editSecret(team(phone), "shared")
        env.finishAll()
        assertEquals("first", (model.ui.route as Route.EditSecret).value.trimEnd())
        alice.ok("secret", "add", "--force", "shared", input = "theirs\n")
        model.saveSecret("shared", "mine")
        env.finishAll()
        val form = model.ui.route as Route.EditSecret
        assertEquals("theirs", form.value.trimEnd())
        assertEquals(env.text(R.string.edit_reloaded, "shared"), form.saveProblem)
        assertTrue(secretOnTheComputer("shared").startsWith("theirs"))
        model.saveSecret("shared", "mine")
        env.finishAll()
        assertTrue(model.ui.route is Route.Entry)
        assertTrue(secretOnTheComputer("shared").startsWith("mine"))
    }

    @Test
    fun aRenameAndARemoveReachTheComputer() {
        val (model, env) = main(phone)
        val store = team(phone)
        model.openStore(store)
        model.addSecret()
        model.saveSecret("old-name", "pw")
        env.finishAll()
        model.renameSecret(store, "old-name", "new-name")
        env.finishAll()
        assertTrue(secretOnTheComputer("new-name").startsWith("pw"))
        model.removeSecret(store, "new-name")
        env.finishAll()
        assertFalse(alice.ok("secret", "list").contains("new-name"))
    }

    @Test
    fun aReadersStoreOffersNoEditsAndTheCoreRefusesItsWrites() {
        val (model, env) = main(bobsPhone)
        val store = team(bobsPhone)
        assertFalse(store.writable)
        assertTrue(team(phone).writable)
        model.openStore(store)
        assertEquals(Edits.NoGrant, (model.ui.route as Route.Entries).edits)
        model.openEntry("mail")
        model.editSecret(store, "mail")
        env.finishAll()
        assertEquals(Edits.NoGrant, (model.ui.route as Route.Entry).edits)
        assertTrue(secretOnTheComputer("mail").startsWith("hunter2"))
        try {
            bobsPhone.device.setSecret(store.id, "mail", "bob's")
            error("a reader wrote")
        } catch (error: MobileException.Write) {
            assertEquals(WriteRefusal.ReadOnly, error.refusal)
        }
    }

    @Test
    fun aLoginSavedFromAutofillIsFoundByTheSameRequest() {
        val env = object : FakePlatform(phone.device), SaveEnvironment {
            val done = mutableListOf<String>()
            override fun done(text: String) {
                done += text
            }
            override fun close() = Unit
        }
        env.authentication = Result.success { phone.identity }
        val draft = SaveDraft("bank.example", "alice", "bank-pw", "https://bank.example", emptyList())
        val model = SaveModel(env, draft)
        model.start()
        env.finishAll()
        model.choose(team(phone).id)
        model.save("bank.example")
        env.finishAll()
        assertEquals(1, env.done.size)
        val matches = phone.device.query(FillRequest(listOf("bank.example"), "https", null), null).matches
        assertEquals(listOf("bank.example"), matches.map { it.name })
        assertEquals("bank-pw\nusername: alice\nurl: https://bank.example", secretOnTheComputer("bank.example").trimEnd())
    }
}
