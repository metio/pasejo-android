// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import wtf.metio.pasejo.core.MobileException

/**
 * Approves and refuses devices of one person from their phone, against a
 * pasejo server. Alice's computer founds the organization and approves her
 * phone, which reaches the server through a proxy that can lie about the
 * enrollments; her further devices wait for the phone.
 */
class OwnDeviceApprovalTest {
    private lateinit var provider: OidcProvider
    private lateinit var server: LocalServer
    private lateinit var proxy: TamperingProxy
    private lateinit var alice: CommandLine
    private lateinit var org: String
    private lateinit var genesis: String
    private lateinit var phone: Phone
    private lateinit var env: FakeEnvironment
    private lateinit var model: MainModel

    private fun binary(property: String) = File(requireNotNull(System.getProperty(property)) { "$property is not set" })

    private fun enrolled(subject: String = "alice") = server.enrolled(provider, subject, org, genesis)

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
        // A phone counts as unlocked once it opens a store.
        alice.ok("store", "create-remote", "team", "--default")
        phone = server.enrolled(provider, "alice", org, genesis, address = proxy.url)
        alice.approve(phone)
        phone.device.unlock(phone.identity)
        env = FakeEnvironment(phone.device).also { it.authentication = Result.success { phone.identity } }
        model = MainModel(env)
        env.redraw = model::render
    }

    @After
    fun stop() {
        if (::alice.isInitialized) alice.close()
        if (::proxy.isInitialized) proxy.close()
        if (::server.isInitialized) server.close()
        if (::provider.isInitialized) provider.close()
    }

    /** The pending devices on the stores screen, as on a return to the app. */
    private fun listed(): Set<String> {
        model.resume()
        env.finishAll()
        return stores().pending.map { it.device }.toSet()
    }

    private fun stores() = model.ui.route as Route.Stores

    private fun link(waiting: Phone) = approvalLink(org, waiting.device.deviceId(), waiting.device.fingerprint())

    private fun scan(chosen: Phone, text: String) {
        model.openPending(chosen.device.deviceId())
        model.startScan()
        assertTrue(model.scanned(text))
        env.finishAll()
    }

    private fun active(phone: Phone) = phone.device.enrollment().active

    @Test
    fun thePhoneApprovesAndRefusesItsPersonsDevices() {
        val scanned = enrolled()
        val typed = enrolled()
        val refused = enrolled()
        val bobs = enrolled("bob")
        val own = listOf(scanned, typed, refused)
        assertEquals(own.map { it.device.deviceId() }.toSet(), listed())
        assertEquals(
            own.associate { it.device.deviceId() to approvalCode(it.device.fingerprint()) },
            phone.device.ownPendingDevices().associate { it.device to it.approvalCode },
        )

        scan(scanned, link(scanned))
        assertEquals("text ${R.string.approved_notice} []", stores().approvalNotice)
        assertTrue(active(scanned))
        assertFalse(active(typed))

        model.openPending(typed.device.deviceId())
        model.typeApproval(approvalCode(typed.device.fingerprint()).lowercase())
        model.approveTyped()
        env.finishAll()
        assertTrue(active(typed))

        model.refuse(refused.device.deviceId())
        env.finishAll()
        assertEquals("text ${R.string.refused_notice} []", stores().approvalNotice)
        assertEquals(emptySet<String>(), listed())
        assertThrows(MobileException.NotFound::class.java) { refused.device.enrollment() }
        assertFalse(active(bobs))
    }

    /**
     * The server lists the keys of another device under the chosen one's
     * identifier and still shows the chosen one's fingerprint. What the
     * person scans or types names the keys they have in front of them, so
     * the phone signs nothing.
     */
    @Test
    fun aServerThatSwapsTheKeysGetsNoApproval() {
        val chosen = enrolled()
        val intruder = enrolled()
        val id = chosen.device.deviceId()
        var swapped = 0
        proxy.rewrite = { enrollments ->
            val records = (0 until enrollments.length()).map { enrollments.getJSONObject(it).getJSONObject("device") }.associateBy { it.getString("id") }
            val theirs = records.getValue(intruder.device.deviceId())
            for (key in listOf("kind", "recipient", "signing_key")) records.getValue(id).put(key, theirs.get(key))
            swapped++
        }
        assertTrue(id in listed())
        val mismatch = "text ${R.string.admin_fingerprint_mismatch} []"
        fun problem() = ((model.ui.route as Route.ApproveDevice).step as ApprovalStep.Typing).problem

        scan(chosen, link(chosen))
        assertEquals(mismatch, problem())
        for (proof in listOf(approvalCode(chosen.device.fingerprint()), chosen.device.fingerprint())) {
            model.typeApproval(proof)
            model.approveTyped()
            env.finishAll()
            assertEquals(mismatch, problem())
        }
        assertTrue("$swapped", swapped >= 4)
        // Asked of the server itself: nothing entered the log.
        assertFalse(active(chosen))
        assertFalse(active(intruder))

        proxy.rewrite = {}
        model.typeApproval(approvalCode(chosen.device.fingerprint()))
        model.approveTyped()
        env.finishAll()
        assertTrue(active(chosen))
        assertFalse(active(intruder))
    }
}
