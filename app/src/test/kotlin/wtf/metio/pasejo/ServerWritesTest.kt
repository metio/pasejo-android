// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.io.File
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import wtf.metio.pasejo.core.Device
import wtf.metio.pasejo.core.FillRequest
import wtf.metio.pasejo.core.KeyAgreement
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.StoreView
import wtf.metio.pasejo.core.WriteRefusal
import wtf.metio.pasejo.core.generateSecret
import wtf.metio.pasejo.core.softwareAgreement
import wtf.metio.pasejo.core.softwareSigner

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

        /** A phone's device and the identity that opens its store keys. */
        class Phone(val device: Device, val identity: KeyAgreement)

        private fun binary(property: String) = File(requireNotNull(System.getProperty(property)) { "$property is not set" })

        /** A phone signed in as `subject` and enrolled in `org`, waiting for approval. */
        private fun enrolled(subject: String, org: String, genesis: String): Phone {
            val identity = softwareAgreement(generateSecret())
            val device = Device.create(server.url, "$subject's phone", softwareSigner(generateSecret()), identity.publicKey(), emptyList())
            assertTrue("the server signs in at its identity provider", device.connect(null).signsIn)
            provider.subject = subject
            val redirect = requireNotNull(server.followToCallback(device.startSignIn(MainActivity.REDIRECT)).location)
            device.finishSignIn(redirect)
            device.join(org, genesis)
            return Phone(device, identity)
        }

        private fun approve(phone: Phone) {
            alice.ok("org", "approve", phone.device.deviceId(), "--fingerprint", phone.device.fingerprint())
            alice.ok("org", "actions", "--run")
        }

        @BeforeClass
        @JvmStatic
        fun start() {
            provider = OidcProvider()
            server = LocalServer(binary("pasejo.server"), provider)
            alice = CommandLine(binary("pasejo.cli"), server, provider)
            alice.login("alice")
            val (org, genesis) = alice.createOrg("acme")
            alice.ok("store", "create-remote", "team", "--default")
            alice.ok("secret", "add", "mail", input = "hunter2\nuser: alice\n")
            phone = enrolled("alice", org, genesis)
            approve(phone)
            bobsPhone = enrolled("bob", org, genesis)
            alice.ok("org", "role", "bob@example.com", "member")
            approve(bobsPhone)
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
        val matches = phone.device.query(FillRequest(listOf("bank.example"), null), null).matches
        assertEquals(listOf("bank.example"), matches.map { it.name })
        assertEquals("bank-pw\nusername: alice\nurl: https://bank.example", secretOnTheComputer("bank.example").trimEnd())
    }
}
