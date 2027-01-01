// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.io.File
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import wtf.metio.pasejo.core.ChangeOutcome
import wtf.metio.pasejo.core.OrgChange

/**
 * Trusted domains and machine records as the organization screen reads
 * them, against a pasejo server this test starts. Alice's computer founds
 * the organization with its store `team`, and her phone is an approved device of hers. Bob is an
 * ordinary member with an approved phone, who reads the store; the log records any plain member
 * as a machine.
 */
class WorkloadsServerTest {
    companion object {
        private lateinit var provider: OidcProvider
        private lateinit var server: LocalServer
        private lateinit var alice: CommandLine
        private lateinit var phone: Phone
        private lateinit var bobsPhone: Phone

        private fun binary(property: String) = File(requireNotNull(System.getProperty(property)) { "$property is not set" })

        @BeforeClass
        @JvmStatic
        fun start() {
            provider = OidcProvider()
            server = LocalServer(binary("pasejo.server"), provider)
            alice = CommandLine(binary("pasejo.cli"), server, provider)
            alice.login("alice")
            val (org, genesis) = alice.createOrg("acme")
            alice.ok("store", "create-remote", "team", "--default")
            phone = server.enrolled(provider, "alice", org, genesis)
            alice.approve(phone)
            bobsPhone = server.enrolled(provider, "bob", org, genesis)
            alice.ok("org", "role", "bob@example.com", "member")
            alice.approve(bobsPhone)
            alice.ok("store", "grant", "bob@example.com", "reader")
            listOf(phone, bobsPhone).forEach { it.device.unlock(it.identity) }
        }

        @AfterClass
        @JvmStatic
        fun stop() {
            if (::alice.isInitialized) alice.close()
            if (::server.isInitialized) server.close()
            if (::provider.isInitialized) provider.close()
        }
    }

    private fun read(phone: Phone) = organizationOf(phone.device.adminView(), emptyMap(), phone.device.deviceId(), System.currentTimeMillis())

    private fun record(change: OrgChange) = assertEquals(ChangeOutcome.Recorded, phone.device.administerOrg(change))

    @Test
    fun aTrustedDomainAndAMachineReachEveryPhoneAndAnUnboundOneKeepsItsRecord() {
        assertTrue(read(phone).trustDomains.isEmpty())
        assertTrue(read(phone).workloads.isEmpty())
        val device = phone.device.adminView().devices.single { it.device == bobsPhone.device.deviceId() }
        val id = "spiffe://example.org/ci/build"

        record(OrgChange.TrustDomain("example.org"))
        record(OrgChange.BindWorkload(device.user, id, add = listOf(device.digest), remove = emptyList()))
        val listed = listOf(OrgWorkloadDevice(device.digest, "bob's phone", ListedDevice.ACTIVE))
        for (reader in listOf(phone, bobsPhone)) {
            val org = read(reader)
            assertEquals(listOf("example.org"), org.trustDomains)
            assertEquals(OrgWorkload(device.user, "Bob", machine = false, spiffeId = id, devices = listed), org.workloads.single())
            assertEquals(id, org.members.single { it.user == device.user }.spiffeId)
        }

        record(OrgChange.UnbindWorkload(device.user))
        for (reader in listOf(phone, bobsPhone)) {
            val unbound = read(reader).workloads.single()
            assertEquals(null, unbound.spiffeId)
            assertEquals(listed, unbound.devices)
            reader.device.lock()
            assertEquals(listOf("team"), reader.device.unlock(reader.identity).map { it.label })
        }
    }
}
