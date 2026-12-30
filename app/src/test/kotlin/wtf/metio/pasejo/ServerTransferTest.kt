// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.io.File
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import wtf.metio.pasejo.core.DecryptionIdentity
import wtf.metio.pasejo.core.FileStores
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.PolicyEntry
import wtf.metio.pasejo.core.PolicyValue
import wtf.metio.pasejo.core.TransferEntry
import wtf.metio.pasejo.core.TransferEntry.ONE_TIME_PASSWORD
import wtf.metio.pasejo.core.TransferEntry.SECRET
import wtf.metio.pasejo.core.TransferMode
import wtf.metio.pasejo.core.WriteRefusal
import wtf.metio.pasejo.core.generateSecret
import wtf.metio.pasejo.core.softwareXwing

/**
 * Copies and moves between a store file and a server's store, against a
 * pasejo server this test starts. Alice's computer founds the organization
 * and its store `team`; her phone holds the store file `Personal` as well,
 * with a secret and a one-time password `mail`.
 */
class ServerTransferTest {
    companion object {
        private lateinit var provider: OidcProvider
        private lateinit var server: LocalServer
        private lateinit var alice: CommandLine
        private lateinit var phone: Phone
        private lateinit var file: ByteArray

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
            alice.ok("secret", "add", "web", input = "web-pw\n")
            alice.ok("otp", "add", "web", "--secret", "JBSWY3DPEHPK3PXP")
            val seed = generateSecret()
            val identity = DecryptionIdentity.postQuantum(softwareXwing(seed.copyOf()))
            file = CommandLine(binary("pasejo.cli"), seed = seed).use { computer ->
                computer.storeFile("personal", identity.recipient()) { store ->
                    ok("secret", "add", "--store", store, "mail", input = "mail-pw\n")
                    ok("otp", "add", "--store", store, "mail", "--secret", "JBSWY3DPEHPK3PXP")
                    ok("secret", "add", "--store", store, "counter", input = "counter-pw\n")
                    ok("otp", "add", "--store", store, "counter", "--secret", "JBSWY3DPEHPK3PXP", "--type", "hotp", "--counter", "5")
                }
            }
            phone = server.enrolled(provider, "alice", org, genesis, identity)
            alice.approve(phone)
            phone.device.unlock(phone.identity)
        }

        @AfterClass
        @JvmStatic
        fun stop() {
            if (::alice.isInitialized) alice.close()
            if (::server.isInitialized) server.close()
            if (::provider.isInitialized) provider.close()
        }
    }

    private val personal = StoreFile("personal", "content://personal", "Personal")
    private val documents = ByteDocuments()
    private val both = setOf(SECRET, ONE_TIME_PASSWORD)
    private lateinit var vault: Vault
    private lateinit var recorded: RecordedTransfers
    private lateinit var steps: EntryTransfer

    @Before
    fun open() {
        documents.bytes[personal.uri] = file
        val source = FileSource(FileStores(), FakeStoreFileList(personal), documents)
        source.open(Identities(phone.identity))
        recorded = RecordedTransfers(CoreTransfers({ phone.device }, source))
        vault = Vault({ phone.device }, source, transfers = recorded)
        steps = EntryTransfer(vault)
    }

    @After
    fun allowExports() = phone.device.setDevicePolicy(emptyList())

    private val team get() = vault.stores().single { it.label == "team" }

    private fun kinds(store: String, name: String) = vault.stores().single { it.id == store }.kinds(name)

    private fun intoTeam(newName: String, mode: TransferMode = TransferMode.MOVE) =
        TransferJob(personal.id, "mail", team.id, newName, mode, both)

    private fun outOfTeam(mode: TransferMode = TransferMode.MOVE) =
        TransferJob(team.id, "web", personal.id, "web", mode, kinds(team.id, "web"))

    private fun check(job: TransferJob) = steps.check(job) { it.toString() }

    @Test
    fun aMoveOfBothKindsCopiesBothBeforeTheSourceGivesUpEither() {
        val job = intoTeam("moved")
        assertEquals(true, check(job).readers?.differ)
        recorded.before = { if (it.startsWith("MOVE")) assertEquals("the target holds both", both, kinds(job.target, "moved")) }
        val write = steps.intoServer(job)
        assertNull(write.failure)
        assertEquals(both to both, write.written to write.removed)
        assertEquals(listOf("COPY SECRET", "COPY ONE_TIME_PASSWORD", "MOVE ONE_TIME_PASSWORD over", "MOVE SECRET over"), recorded.calls)
        assertEquals(emptySet<TransferEntry>(), kinds(personal.id, "mail"))
        assertTrue(alice.ok("secret", "show", "moved").startsWith("mail-pw"))
        assertTrue(alice.ok("otp", "list").lines().contains("moved"))
    }

    @Test
    fun aSecondCopyThatFailsLeavesBothKindsInTheSource() {
        val job = intoTeam("half")
        recorded.before = { if (it == "COPY ONE_TIME_PASSWORD") throw MobileException.Write(WriteRefusal.Busy) }
        val write = steps.intoServer(job)
        assertTrue(write.failure is MobileException.Write)
        assertEquals(setOf(SECRET) to emptySet<TransferEntry>(), write.written to write.removed)
        assertEquals(both, kinds(personal.id, "mail"))
        assertFalse(vault.files.edited(personal.id))
    }

    @Test
    fun aChangeByAnotherDeviceBetweenTheCopyAndTheMoveKeepsTheKindInTheSource() {
        val job = intoTeam("raced")
        recorded.before = { if (it == "MOVE SECRET over") alice.ok("secret", "add", "--force", "raced", input = "theirs\n") }
        val write = steps.intoServer(job)
        assertTrue("${write.failure}", (write.failure as MobileException.Write).refusal is WriteRefusal.ConcurrentChange)
        assertEquals(setOf(ONE_TIME_PASSWORD), write.removed)
        assertEquals(setOf(SECRET), kinds(personal.id, "mail"))
        assertTrue(alice.ok("secret", "show", "raced").startsWith("theirs"))
    }

    @Test
    fun aMoveIntoAStoreFileTakesTheEntryFromTheServerOnceTheFileIsWritten() {
        val job = outOfTeam()
        assertEquals(both, job.kinds)
        val write = steps.intoFile(job)
        assertNull(write.failure)
        assertEquals(both, kinds(job.source, "web"))
        assertEquals(SaveResult.Saved, vault.files.save(personal.id, null))
        assertTrue(alice.ok("secret", "list").contains("web"))
        val finish = steps.finish(job, write.pending) as MoveFinish.Removed
        assertNull(finish.failure)
        assertEquals(both, finish.removed)
        assertFalse(alice.ok("secret", "list").contains("web"))
        assertEquals("web-pw", vault.reveal(personal.id, "web").trimEnd())
        // The other tests find the entry on the server again.
        steps.intoServer(TransferJob(personal.id, "web", job.source, "web", TransferMode.COPY, both))
    }

    @Test
    fun aPolicyWithoutExportsRefusesStoreFilesAsTargetsAndSoDoesTheCore() {
        phone.device.setDevicePolicy(listOf(PolicyEntry("export_allowed", PolicyValue.Flag(false))))
        val job = outOfTeam(TransferMode.COPY)
        assertEquals(TargetRefusal.EXPORT_FORBIDDEN, steps.targets(team, "web", job.mode).single().refusal)
        assertEquals(TargetRefusal.EXPORT_FORBIDDEN, assertThrows(TargetRefusedException::class.java) { check(job) }.refusal)
        val refused = assertThrows(MobileException.Policy::class.java) { steps.intoFile(job) }
        assertEquals(R.string.policy_denied, errorText(refused).first)
        assertFalse(vault.files.edited(personal.id))
        assertNull(steps.targets(vault.stores().single { it.id == personal.id }, "mail", TransferMode.MOVE).single().refusal)
    }

    @Test
    fun aCountingPasswordIsCopiedToTheServerButNotMoved() {
        val source = vault.stores().single { it.id == personal.id }
        assertEquals(TargetRefusal.HOTP_ON_SERVER, steps.targets(source, "counter", TransferMode.MOVE).single().refusal)
        assertNull(steps.targets(source, "counter", TransferMode.COPY).single().refusal)
    }
}
