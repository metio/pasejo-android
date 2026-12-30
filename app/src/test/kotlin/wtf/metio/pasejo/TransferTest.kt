// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import wtf.metio.pasejo.core.DecryptionIdentity
import wtf.metio.pasejo.core.FileStores
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.PendingMove
import wtf.metio.pasejo.core.SaveOutcome
import wtf.metio.pasejo.core.StoreRef
import wtf.metio.pasejo.core.TransferEntry
import wtf.metio.pasejo.core.TransferEntry.ONE_TIME_PASSWORD
import wtf.metio.pasejo.core.TransferEntry.SECRET
import wtf.metio.pasejo.core.TransferMode
import wtf.metio.pasejo.core.TransferOutcome
import wtf.metio.pasejo.core.TransferRefusal
import wtf.metio.pasejo.core.TransferRequest
import wtf.metio.pasejo.core.generateSecret
import wtf.metio.pasejo.core.softwareXwing

/** Documents as bytes, since a store file is binary; an alias reads and writes the document it names. */
class ByteDocuments : StoreDocuments {
    val bytes = HashMap<String, ByteArray>()

    /** Second URIs of a document, as another provider gives them. */
    val aliases = HashMap<String, String>()

    /** The documents written, in order. */
    val writes = mutableListOf<String>()

    private fun name(uri: String) = aliases[uri] ?: uri
    override fun read(uri: String) = bytes[name(uri)] ?: throw java.io.FileNotFoundException(uri)
    override fun write(uri: String, bytes: ByteArray) {
        this.bytes[name(uri)] = bytes
        writes += uri
    }
    override fun release(uri: String) = Unit
    override fun delete(uri: String) {
        bytes.remove(name(uri))
    }
}

/** The calls [next] answers, recorded in order as `COPY SECRET`, `MOVE SECRET over` and `FINISH SECRET`; [before] runs ahead of each. */
class RecordedTransfers(private val next: EntryTransfers) : EntryTransfers {
    val calls = mutableListOf<String>()
    var before: (String) -> Unit = {}

    private fun called(call: String) {
        calls += call
        before(call)
    }

    override fun transfer(request: TransferRequest): TransferOutcome {
        called("${request.mode} ${request.entry}" + if (request.overwrite) " over" else "")
        return next.transfer(request)
    }
    override fun finishMove(pending: PendingMove): TransferOutcome {
        called("FINISH ${pending.entry}")
        return next.finishMove(pending)
    }
    override fun readers(from: StoreRef, to: StoreRef) = next.readers(from, to)
}

/**
 * Copies and moves between store files through the core built for this
 * computer. The core adds no one-time password itself, so the command line
 * of the same build writes the files that hold them: `mail` has a secret
 * and a time-based password, `counter` a secret and a counting one, `bank`
 * a secret and `code` a one-time password alone.
 */
class TransferTest {
    companion object {
        private lateinit var full: ByteArray
        private val seed = generateSecret()
        private val identity: DecryptionIdentity = DecryptionIdentity.postQuantum(softwareXwing(seed.copyOf()))

        @BeforeClass
        @JvmStatic
        fun write() {
            val binary = File(requireNotNull(System.getProperty("pasejo.cli")) { "pasejo.cli is not set" })
            full = CommandLine(binary, seed = seed.copyOf()).use { computer ->
                computer.storeFile("personal", identity.recipient()) { store ->
                    for (name in listOf("mail", "counter", "bank")) ok("secret", "add", "--store", store, name, input = "pw-$name\n")
                    for (name in listOf("mail", "code")) ok("otp", "add", "--store", store, name, "--secret", "JBSWY3DPEHPK3PXP")
                    ok("otp", "add", "--store", store, "counter", "--secret", "JBSWY3DPEHPK3PXP", "--type", "hotp", "--counter", "5")
                }
            }
        }
    }

    private val identities = Identities(identity)
    private val personal = StoreFile("personal", "content://personal", "Personal")
    private val shared = StoreFile("shared", "content://shared", "Shared")
    private val documents = ByteDocuments()
    private val git = FakeGitStores()
    private val keys = FakeDeployKeys()
    private val both = setOf(SECRET, ONE_TIME_PASSWORD)

    /** An empty store file, encrypted to this phone. */
    private fun empty() = FileStores().create("new", "New", "Pixel", identity)

    /** Personal and Shared, open: the first holds every entry, the second none. */
    private fun opened(): Vault {
        documents.bytes[personal.uri] = full
        documents.bytes[shared.uri] = empty()
        return opened(personal, shared)
    }

    private fun opened(vararg files: StoreFile): Vault {
        val source = FileSource(FileStores(), FakeStoreFileList(*files), documents, git, keys)
        return Vault({ null }, source, transfers = RecordedTransfers(CoreTransfers({ null }, source))).also { it.open(identities) }
    }

    private val Vault.recorded get() = transfers as RecordedTransfers

    /** Another device of the same person changes the file of `store`. */
    private fun elsewhere(store: StoreFile, change: FileStores.(String) -> Unit) {
        val core = FileStores()
        core.open(store.id, store.label, documents.read(store.uri), identity)
        core.change(store.id)
        documents.write(store.uri, (core.save(store.id, documents.read(store.uri), null) as SaveOutcome.Write).bytes)
    }

    /** The kinds `store` holds of `name`, read from its file. */
    private fun written(store: StoreFile, name: String): Set<TransferEntry> =
        FileStores().open(store.id, store.label, documents.read(store.uri), identity).kinds(name)

    private fun Vault.job(name: String, mode: TransferMode, newName: String = name, from: StoreFile = personal, to: StoreFile = shared) =
        TransferJob(from.id, name, to.id, newName, mode, stores().first { it.id == from.id }.kinds(name))

    private fun Vault.check(job: TransferJob) = EntryTransfer(this).check(job) { it.toString() }

    private fun Vault.save(store: StoreFile) = files.save(store.id, null)

    /** Runs `job` as the screen does: checked, written, saved, finished and saved in the source. */
    private fun Vault.run(job: TransferJob): MoveFinish? {
        val steps = EntryTransfer(this)
        val checked = job.copy(newName = check(job).newName)
        val write = steps.intoFile(checked)
        write.failure?.let { throw it }
        assertEquals(SaveResult.Saved, files.save(job.target, null))
        if (job.mode == TransferMode.COPY) return null
        return steps.finish(checked, write.pending).also { if (it is MoveFinish.Removed) assertEquals(SaveResult.Saved, files.save(job.source, null)) }
    }

    private fun Vault.again(job: TransferJob) = EntryTransfer(this).again(job, identities, files.reread(job.target))

    private fun assertMoved(kinds: Set<TransferEntry>, finish: MoveFinish?) {
        finish as MoveFinish.Removed
        assertNull(finish.failure)
        assertEquals(kinds, finish.removed)
    }

    @Test
    fun aCopyTakesEveryKindUnderTheTrimmedNameAndKeepsTheSource() {
        val vault = opened()
        for (name in listOf("mail", "bank", "code")) {
            val job = vault.job(name, TransferMode.COPY, newName = "  my $name ")
            vault.run(job)
            assertEquals(name, job.kinds, written(shared, "my $name"))
            assertEquals(name, job.kinds, written(personal, name))
        }
        assertEquals("pw-mail", vault.reveal(shared.id, "my mail").trimEnd())
        assertEquals(6, vault.totp(shared.id, "my mail").code.length)
        assertFalse(vault.files.edited(shared.id) || vault.files.edited(personal.id))
    }

    @Test
    fun aMoveTakesEveryKindAndRemovesTheSecretLast() {
        val vault = opened()
        for (name in listOf("mail", "bank", "code")) {
            val job = vault.job(name, TransferMode.MOVE, newName = "$name ")
            assertMoved(job.kinds, vault.run(job))
            assertEquals(name, job.kinds, written(shared, name))
            assertEquals(name, emptySet<TransferEntry>(), written(personal, name))
        }
        assertEquals(
            listOf("MOVE SECRET", "MOVE ONE_TIME_PASSWORD", "FINISH ONE_TIME_PASSWORD", "FINISH SECRET"),
            vault.recorded.calls.take(4),
        )
    }

    @Test
    fun aCheckRefusesABlankNameAnEntryThatIsGoneAndUnsavedEdits() {
        val vault = opened()
        val job = vault.job("mail", TransferMode.MOVE)
        val blank = assertThrows(MobileException.Transfer::class.java) { vault.check(job.copy(newName = "  ")) }
        assertEquals(TransferRefusal.NameMissing, blank.refusal)
        assertThrows(MobileException.NotFound::class.java) { vault.check(job.copy(name = "gone")) }
        assertThrows(MobileException.NotFound::class.java) { vault.check(job.copy(kinds = setOf(SECRET))) }
        vault.files.setSecret(shared.id, "x", "y")
        assertEquals(TargetRefusal.UNSAVED, assertThrows(TargetRefusedException::class.java) { vault.check(job) }.refusal)
        assertEquals(SaveResult.Saved, vault.save(shared))
        vault.files.setSecret(personal.id, "x", "y")
        assertThrows(MobileException.File::class.java) { vault.check(job) }
        assertEquals("a copy leaves the source's edits alone", both, vault.check(job.copy(mode = TransferMode.COPY)).kinds)
    }

    @Test
    fun aCheckNamesWhatTheTargetHoldsAndWhoReadsIt() {
        val vault = opened()
        vault.files.setSecret(shared.id, "code", "another login")
        vault.files.setSecret(shared.id, "mail", "older")
        vault.files.addRecipient(shared.id, "Alice", pqIdentity().recipient())
        assertEquals(SaveResult.Saved, vault.save(shared))
        val mail = vault.check(vault.job("mail", TransferMode.MOVE))
        assertEquals(setOf(SECRET), mail.taken)
        assertTrue(mail.replaces)
        assertEquals(true, mail.readers?.differ)
        assertEquals(setOf("Pixel", "Alice"), mail.readers?.target?.map { it.name }?.toSet())
        val code = vault.check(vault.job("code", TransferMode.COPY))
        assertEquals(emptySet<TransferEntry>() to setOf(SECRET), code.taken to code.beside)
        assertTrue(vault.check(vault.job("counter", TransferMode.COPY)).hotp)
    }

    @Test
    fun movingAgainWithEqualValuesFinishesWithoutAWriteToTheTarget() {
        val vault = opened()
        for (name in listOf("mail", "counter", "bank", "code")) {
            vault.run(vault.job(name, TransferMode.COPY))
            val job = vault.job(name, TransferMode.MOVE)
            assertTrue(vault.check(job).again)
            documents.writes.clear()
            assertMoved(job.kinds, vault.again(job))
            assertEquals(SaveResult.Saved, vault.save(personal))
            assertEquals(listOf(personal.uri), documents.writes)
            assertEquals(emptySet<TransferEntry>(), written(personal, name))
            assertEquals(job.kinds, written(shared, name))
        }
    }

    @Test
    fun movingAgainKeepsBothSidesWhenTheTargetWasEditedOrItsCounterAdvanced() {
        val vault = opened()
        for (name in listOf("mail", "counter", "bank")) vault.run(vault.job(name, TransferMode.COPY))
        vault.files.setSecret(shared.id, "mail", "newer")
        vault.files.setSecret(shared.id, "bank", "newer")
        vault.files.advanceHotp(shared.id, "counter")
        assertEquals(SaveResult.Saved, vault.save(shared))
        documents.writes.clear()
        for (name in listOf("mail", "counter", "bank")) {
            val job = vault.job(name, TransferMode.MOVE)
            assertEquals(name, MoveFinish.Differs, vault.again(job))
            assertEquals(name, job.kinds, vault.stores().first { it.id == personal.id }.kinds(name))
        }
        assertFalse(vault.files.edited(personal.id))
        assertEquals("newer", vault.reveal(shared.id, "mail"))
        assertEquals(emptyList<String>(), documents.writes)
    }

    @Test
    fun movingAgainSeesWhatAnotherDeviceRemovedOrChangedInTheFile() {
        val vault = opened()
        for (name in listOf("mail", "bank")) vault.run(vault.job(name, TransferMode.COPY))
        elsewhere(shared) { removeSecret(it, "mail") }
        assertEquals(MoveFinish.Differs, vault.again(vault.job("mail", TransferMode.MOVE)))
        elsewhere(shared) { setSecret(it, "bank", "theirs") }
        assertEquals(MoveFinish.Differs, vault.again(vault.job("bank", TransferMode.MOVE)))
        assertFalse(vault.files.edited(personal.id))
        assertEquals(both, written(personal, "mail"))
    }

    @Test
    fun oneDocumentListedTwiceKeepsAnEntryMovedOntoItself() {
        documents.bytes[personal.uri] = full
        documents.aliases["content://other/personal"] = personal.uri
        val alias = StoreFile("alias", "content://other/personal", "Alias")
        val vault = opened(personal, alias)
        val job = vault.job("mail", TransferMode.MOVE, to = alias)
        assertTrue(vault.check(job).again)
        assertEquals(MoveFinish.OneFile, vault.again(job))
        assertEquals(MoveFinish.OneFile, vault.run(job.copy(overwrite = both)))
        assertFalse(vault.files.edited(personal.id))
        assertEquals(both, written(personal, "mail"))
    }

    /** A store in a repository at `url`, whose host holds `bytes`. */
    private fun repository(id: String, url: String, host: FakeGitHost): StoreFile {
        git.hosts[url] = host
        host.authorize(keys.create(id))
        return StoreFile(id, "", id, git = GitSettings(url, "main", "team.age", "ssh-ed25519 key", HOST_KEY, 0))
    }

    private fun text(bytes: ByteArray) = String(bytes, Charsets.ISO_8859_1)

    /** The kinds of `name` in the file on `host`. */
    private fun pushed(host: FakeGitHost, name: String) =
        FileStores().open("host", "Host", requireNotNull(host.bytes).toByteArray(Charsets.ISO_8859_1), identity).kinds(name)

    @Test
    fun oneRepositoryListedTwiceIsNoTargetOrKeepsTheEntry() {
        val host = FakeGitHost(text(full))
        val first = repository("first", "git@git.example:me/team.git", host)
        val second = repository("second", "ssh://git@git.example/me/team", host)
        // A name of the same host that only its byte comparison can tell.
        val third = repository("third", "git@alias.example:me/team.git", host)
        val vault = opened(first, second, third)
        val source = vault.stores().first { it.id == "first" }
        assertEquals(listOf("third"), EntryTransfer(vault).targets(source, "mail", TransferMode.MOVE).map { it.store.id })
        val job = vault.job("mail", TransferMode.MOVE, from = first, to = third)
        assertEquals(MoveFinish.OneFile, vault.again(job))
        assertEquals(MoveFinish.OneFile, vault.run(job.copy(overwrite = both)))
        assertFalse(vault.files.edited("first"))
        assertEquals(both, pushed(host, "mail"))
    }

    @Test
    fun aRepositoryWithoutAConnectionLeavesTheSourceUntilTheMoveRunsAgain() {
        val host = FakeGitHost(text(empty()))
        val team = repository("team", "git@git.example:me/team.git", host)
        documents.bytes[personal.uri] = full
        val vault = opened(personal, team)
        val steps = EntryTransfer(vault)
        val job = vault.job("mail", TransferMode.MOVE, to = team)
        assertTrue(vault.check(job).repository)
        host.offline = true
        val write = steps.intoFile(job)
        assertEquals(SaveResult.Pending, vault.files.save(team.id, null))
        assertEquals(MoveFinish.Waiting, steps.finish(job, write.pending))
        assertEquals(both, written(personal, "mail"))
        assertFalse(vault.files.edited(personal.id))
        assertEquals(TargetRefusal.UNSAVED, assertThrows(TargetRefusedException::class.java) { vault.check(job) }.refusal)

        host.offline = false
        assertEquals(SaveResult.Saved, vault.files.sync(team.id, identities))
        assertEquals(both, pushed(host, "mail"))
        assertTrue(vault.check(job).again)
        assertMoved(both, vault.again(job))
        assertEquals(SaveResult.Saved, vault.save(personal))
        assertEquals(emptySet<TransferEntry>(), written(personal, "mail"))
    }

    @Test
    fun aSecondKindThatFailsTakesTheFirstBackOut() {
        val vault = opened()
        val steps = EntryTransfer(vault)
        vault.files.setSecret(shared.id, "mail", "kept")
        assertEquals(SaveResult.Saved, vault.save(shared))
        vault.recorded.before = { if ("ONE_TIME" in it) throw MobileException.NotFound() }
        for (job in listOf(vault.job("mail", TransferMode.MOVE, newName = "new"), vault.job("mail", TransferMode.MOVE).copy(overwrite = setOf(SECRET)))) {
            val write = steps.intoFile(job)
            assertTrue(write.failure is MobileException.NotFound)
            assertEquals(SaveResult.Saved, vault.save(shared))
            assertFalse(vault.files.edited(shared.id))
        }
        assertEquals(listOf("mail"), vault.stores().first { it.id == shared.id }.secrets)
        assertEquals("kept", vault.reveal(shared.id, "mail"))
        assertEquals(emptySet<TransferEntry>(), written(shared, "new"))
        assertEquals(both, written(personal, "mail"))
        assertFalse(vault.files.edited(personal.id))
    }

    @Test
    fun aRefusedFirstKindLeavesTheTargetUntouched() {
        val vault = opened()
        vault.files.setSecret(shared.id, "mail", "kept")
        assertEquals(SaveResult.Saved, vault.save(shared))
        val refused = assertThrows(MobileException.Transfer::class.java) { EntryTransfer(vault).intoFile(vault.job("mail", TransferMode.COPY)) }
        assertEquals(TransferRefusal.TargetTaken, refused.refusal)
        assertFalse(vault.files.edited(shared.id))
    }
}
