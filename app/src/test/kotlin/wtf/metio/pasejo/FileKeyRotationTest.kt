// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import wtf.metio.pasejo.core.DecryptionIdentity
import wtf.metio.pasejo.core.FileStores
import wtf.metio.pasejo.core.SaveOutcome

/** The store-file key rotation over store files the core built for this computer reads and writes. */
class FileKeyRotationTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val device = pqIdentity()
    private val fresh = pqIdentity()
    private val alice = pqIdentity()
    private val personal = StoreFile("personal", "content://personal", "Personal")
    private val shared = StoreFile("shared", "content://shared", "Shared")
    private val documents = Documents()
    private val git = FakeGitStores()
    private val seeds = FakeDeployKeys()
    private val list = FakeStoreFileList()
    private val retired = mutableListOf<Int>()
    private val state by lazy { FileKeyState(temp.root) }

    /** What every write of a document held when it was written, with the rotation as recorded then. */
    private val writes = mutableListOf<Triple<String, ByteArray, Rotation?>>()

    /** Documents as bytes, since a store file is binary. */
    private inner class Documents : StoreDocuments {
        val bytes = HashMap<String, ByteArray>()

        /** What reads return instead of the document, as from a provider that lost a write. */
        val stale = HashMap<String, ByteArray>()

        override fun read(uri: String) = stale[uri] ?: bytes[uri] ?: throw java.io.FileNotFoundException(uri)
        override fun write(uri: String, bytes: ByteArray) {
            this.bytes[uri] = bytes
            writes += Triple(uri, bytes, state.rotation)
        }
        override fun release(uri: String) = Unit
        override fun delete(uri: String) {
            bytes.remove(uri)
        }
    }

    /** A store file encrypted to this phone's device identity as "Pixel", holding one secret, with `others` as further recipients. */
    private fun storeBytes(label: String, vararg others: Pair<String, DecryptionIdentity>): ByteArray {
        val core = FileStores()
        val base = core.create("new", label, "Pixel", device)
        core.setSecret("new", "mail", "hunter2")
        for ((name, other) in others) core.addRecipient("new", name, other.recipient())
        return (core.save("new", base, null) as SaveOutcome.Write).bytes
    }

    private fun document(file: StoreFile, vararg others: Pair<String, DecryptionIdentity>) {
        documents.bytes[file.uri] = storeBytes(file.label, *others)
        list.add(file)
    }

    private fun repository(id: String = "team", label: String = "Team"): Pair<StoreFile, FakeGitHost> {
        val url = "git@example.org:me/$id.git"
        val host = FakeGitHost(String(storeBytes(label), Charsets.ISO_8859_1))
        git.hosts[url] = host
        host.authorize(seeds.create(id))
        val file = StoreFile(id, "", label, "team.age", GitSettings(url, "main", "team.age", "ssh-ed25519 AAAAdeploy pasejo", HOST_KEY, 500L))
        list.add(file)
        return file to host
    }

    private fun started() = state.started(Rotation(RotationPhase.ADDING, 1, fresh.recipient(), 0, device.recipient()))

    /** The identities an unlock of the app's own screen opens, as the keys hold them now. */
    private fun identities(rotating: Boolean = true): Identities = when {
        state.generation == 1 && state.rotation == null -> Identities(device, move = true, files = fresh)
        state.generation == 1 -> Identities(device, move = true, files = fresh, rotating = fresh)
        else -> Identities(device, move = true, rotating = fresh.takeIf { rotating && state.rotation != null })
    }

    private fun vault() = Vault({ null }, FileSource(FileStores(), list, documents, git, seeds), FileKeyRotation(state, { retired += it }))

    /** Opens every store as a new unlock of the app's own screen does, with a core that has nothing open yet. */
    private fun unlock(rotating: Boolean = true): Vault = vault().also { it.open(identities(rotating)) }

    private fun opens(bytes: ByteArray, identity: DecryptionIdentity) = FileKeyRotation.opensWith(bytes, identity)

    private fun hostBytes(host: FakeGitHost) = requireNotNull(host.bytes).toByteArray(Charsets.ISO_8859_1)

    private fun assertRotated(vault: Vault, vararg files: StoreFile) {
        assertEquals(RotationStatus(done = true), vault.keyRotation)
        assertNull(state.rotation)
        assertEquals(1, state.generation)
        assertEquals(listOf(0), retired)
        for (file in files) {
            val recipients = vault.files.recipients(file.id)
            assertEquals(file.label, listOf(fresh.recipient()), recipients.filter { it.name == "Pixel" }.map { it.publicKey })
            assertFalse(file.label, recipients.any { it.publicKey == device.recipient() })
            assertTrue(file.label, recipients.single { it.name == "Pixel" }.device)
            if (file.git == null) {
                assertTrue(file.label, opens(documents.bytes.getValue(file.uri), fresh))
                assertFalse(file.label, opens(documents.bytes.getValue(file.uri), device))
            }
        }
    }

    @Test
    fun anUnlockAddsTheNewKeyProvesItRemovesTheOldOneAndRetiresIt() {
        document(personal)
        document(shared, "Alice" to alice)
        started()
        val vault = unlock()
        assertRotated(vault, personal, shared)
        assertEquals(listOf("Alice", "Pixel"), vault.files.recipients(shared.id).map { it.name }.sorted())
        assertTrue(opens(documents.bytes.getValue(shared.uri), alice))
        assertEquals("hunter2", vault.reveal(personal.id, "mail"))
        // Two saves per file: one adds the new key, one drops the old one.
        assertEquals(4, writes.size)
        // The next unlock opens every file with the store-file key and changes nothing.
        val later = unlock()
        assertTrue(later.files.failed().isEmpty())
        assertNull(later.keyRotation)
        assertEquals(4, writes.size)
    }

    @Test
    fun noFileIsEverWrittenWithoutTheOldKeyBeforeTheNewOneOpenedIt() {
        document(personal)
        document(shared, "Alice" to alice)
        started()
        unlock()
        for ((uri, bytes, rotation) in writes) {
            val store = list.all().single { it.uri == uri }.id
            assertTrue(uri, opens(bytes, device) || store in rotation!!.proven)
        }
    }

    @Test
    fun everyCrashResumesAtTheNextUnlockWithoutRepeatingOrSkippingAStep() {
        // Two files, each written twice: the add, then the removal.
        for (crashAt in 1..4) CrashFixture(temp.newFolder()).run(crashAt)
    }

    /**
     * A phone that crashes right after its `crashAt`-th write landed: what
     * the documents and the rotation state held at that moment is all the
     * next process finds.
     */
    private inner class CrashFixture(private val dir: java.io.File) {
        private val keys = FileKeyState(dir)
        private val bytes = HashMap<String, ByteArray>()
        private var written = 0
        private var crashAt = 0
        private var snapshot: Pair<Map<String, ByteArray>, Map<String, String>>? = null
        private val docs = object : StoreDocuments {
            override fun read(uri: String) = bytes[uri] ?: throw java.io.FileNotFoundException(uri)
            override fun write(uri: String, bytes: ByteArray) {
                this@CrashFixture.bytes[uri] = bytes
                written++
                if (written == crashAt) snapshot = this@CrashFixture.bytes.toMap() to dir.listFiles().orEmpty().associate { it.name to it.readText() }
            }
            override fun release(uri: String) = Unit
            override fun delete(uri: String) = Unit
        }
        private val files = FakeStoreFileList(personal, shared)
        private val retiredHere = mutableListOf<Int>()

        private fun unlock(): RotationStatus? {
            val vault = Vault({ null }, FileSource(FileStores(), files, docs, null, null), FileKeyRotation(keys, { retiredHere += it }))
            vault.open(Identities(device, move = true, files = fresh.takeIf { keys.generation == 1 }, rotating = fresh.takeIf { keys.rotation != null }))
            return vault.keyRotation
        }

        fun run(crash: Int) {
            crashAt = crash
            bytes[personal.uri] = storeBytes(personal.label)
            bytes[shared.uri] = storeBytes(shared.label, "Alice" to alice)
            keys.started(Rotation(RotationPhase.ADDING, 1, fresh.recipient(), 0, device.recipient()))
            unlock()
            val (documents, rotation) = requireNotNull(snapshot) { "no crash at write $crash" }
            bytes.clear()
            bytes.putAll(documents)
            dir.listFiles().orEmpty().forEach { it.delete() }
            for ((name, text) in rotation) java.io.File(dir, name).writeText(text)
            written = 0
            crashAt = 0
            val status = unlock()
            assertEquals("crash at write $crash", RotationStatus(done = true), status)
            assertEquals("crash at write $crash", 4 - crash, written)
            assertEquals("crash at write $crash", setOf(0), retiredHere.toSet())
            assertNull("crash at write $crash", keys.rotation)
            assertEquals("crash at write $crash", 1, keys.generation)
            for (file in listOf(personal, shared)) {
                val core = FileStores()
                core.open(file.id, file.label, bytes.getValue(file.uri), fresh)
                val pixels = core.recipients(file.id).filter { it.name == "Pixel" }
                assertEquals("crash at write $crash, ${file.label}", listOf(fresh.recipient()), pixels.map { it.publicKey })
                assertFalse("crash at write $crash, ${file.label}", opens(bytes.getValue(file.uri), device))
            }
        }
    }

    @Test
    fun aCrashWhileRetiringFinishesWithoutTouchingAFile() {
        document(personal)
        started()
        unlock()
        writes.clear()
        retired.clear()
        // As if the process ended after the new key became the store-file key but before the old one went.
        state.save(Rotation(RotationPhase.RETIRING, 1, fresh.recipient(), 0, device.recipient()))
        val vault = unlock()
        assertEquals(RotationStatus(done = true), vault.keyRotation)
        assertEquals(listOf(0), retired)
        assertNull(state.rotation)
        assertTrue(writes.isEmpty())
    }

    @Test
    fun aCancelledPromptForTheNewKeyLeavesEveryFileAsItWasUntilTheNextUnlock() {
        document(personal)
        started()
        val before = documents.bytes.getValue(personal.uri)
        val vault = unlock(rotating = false)
        assertEquals(RotationStatus(done = false, waiting = listOf("Personal")), vault.keyRotation)
        assertTrue(writes.isEmpty())
        assertTrue(before.contentEquals(documents.bytes.getValue(personal.uri)))
        assertEquals(RotationPhase.ADDING, state.rotation?.phase)
        assertRotated(unlock(), personal)
    }

    @Test
    fun anUnreachableHostKeepsTheRotationWaitingAndTheNextUnlockFinishesIt() {
        val (team, host) = repository()
        started()
        // The unlock fetched the branch; the host is gone by the time the add is pushed.
        git.beforeSave = { host.offline = true }
        val offline = unlock()
        assertEquals(RotationStatus(done = false, waiting = listOf("Team")), offline.keyRotation)
        assertEquals(RotationPhase.ADDING, state.rotation?.phase)
        assertTrue(offline.files.waiting(team.id))
        // Nothing reached the host, which still holds the file for the old key alone.
        assertFalse(opens(hostBytes(host), fresh))
        git.beforeSave = {}
        host.offline = false
        val online = unlock()
        assertRotated(online, team)
        assertTrue(opens(hostBytes(host), fresh))
        assertFalse(opens(hostBytes(host), device))
    }

    @Test
    fun aHostThatCannotBeReachedForTheProofLeavesTheOldKeyInPlace() {
        val (team, host) = repository()
        started()
        // The add reaches the host, which goes away before the proof fetches the branch again.
        git.beforePush = { host.offline = true }
        val vault = unlock()
        assertEquals(RotationStatus(done = false, waiting = listOf("Team")), vault.keyRotation)
        assertEquals(RotationPhase.ADDING, state.rotation?.phase)
        assertEquals(emptySet<String>(), state.rotation?.proven)
        assertTrue(opens(hostBytes(host), device))
        assertTrue(opens(hostBytes(host), fresh))
        git.beforePush = {}
        host.offline = false
        assertRotated(unlock(), team)
    }

    @Test
    fun theProofRefusesAFileTheNewKeyCannotOpen() {
        document(personal)
        started()
        // The provider keeps answering with the file as it was before the add.
        val before = documents.bytes.getValue(personal.uri)
        documents.stale[personal.uri] = before
        val vault = unlock()
        assertEquals(RotationStatus(done = false, waiting = listOf("Personal")), vault.keyRotation)
        assertEquals(emptySet<String>(), state.rotation?.proven)
        assertEquals(RotationPhase.ADDING, state.rotation?.phase)
        // The write that reached the document still lists the old key beside the new one.
        val written = documents.bytes.getValue(personal.uri)
        assertTrue(opens(written, device))
        assertTrue(opens(written, fresh))
        assertTrue(retired.isEmpty())
        documents.stale.clear()
        assertRotated(unlock(), personal)
    }

    @Test
    fun aStoreWithUnwrittenEditsWaitsAndTheOthersGoOn() {
        document(personal)
        document(shared)
        val vault = unlock()
        vault.files.setSecret(shared.id, "bank", "pw")
        started()
        vault.rotate(identities())
        assertEquals(RotationStatus(done = false, waiting = listOf("Shared")), vault.keyRotation)
        assertEquals(RotationPhase.ADDING, state.rotation?.phase)
        assertEquals(setOf(personal.id), state.rotation?.proven)
        assertTrue(vault.files.edited(shared.id))
        assertFalse(vault.files.recipients(shared.id).any { it.publicKey == fresh.recipient() })
        // The old key stays in every file until all of them carry the new one.
        assertTrue(opens(documents.bytes.getValue(personal.uri), device))
        assertEquals(SaveResult.Saved, vault.files.save(shared.id, identities()))
        vault.rotate(identities())
        assertRotated(vault, personal, shared)
    }

    @Test
    fun aStoreThisPhoneCannotWriteWaits() {
        val events = mutableListOf<String>()
        val core = FakeFileStores(events)
        val docs = FakeDocuments(mutableMapOf("content://personal" to "!Pixel=$PHONE_KEY;mail=pw;"))
        val files = FileSource(core, FakeStoreFileList(personal), docs)
        files.open(Identities(device))
        core.unwritable[personal.id] = "age1plugin1unsupported"
        state.started(Rotation(RotationPhase.ADDING, 1, fresh.recipient(), 0, PHONE_KEY))
        val status = FileKeyRotation(state, { retired += it }, opens = { _, _ -> true }).run(Identities(device, rotating = fresh), files)
        assertEquals(RotationStatus(done = false, waiting = listOf("Personal")), status)
        assertEquals("!Pixel=$PHONE_KEY;mail=pw;", docs.texts["content://personal"])
        assertEquals(RotationPhase.ADDING, state.rotation?.phase)
    }

    @Test
    fun aFileThatDidNotOpenKeepsTheOldKeyAlive() {
        document(personal)
        list.add(shared)
        started()
        val vault = unlock()
        assertEquals(RotationStatus(done = false, waiting = listOf("Shared")), vault.keyRotation)
        assertEquals(RotationPhase.ADDING, state.rotation?.phase)
        assertTrue(opens(documents.bytes.getValue(personal.uri), device))
        assertTrue(retired.isEmpty())
    }

    @Test
    fun aStoreAddedDuringTheRemovalGainsTheNewKeyBeforeLosingTheOldOne() {
        document(personal)
        started()
        state.save(state.rotation!!.copy(phase = RotationPhase.REMOVING))
        document(shared)
        val vault = unlock()
        assertRotated(vault, personal, shared)
        for ((uri, bytes, rotation) in writes) {
            val store = list.all().single { it.uri == uri }.id
            assertTrue(uri, opens(bytes, device) || store in rotation!!.proven)
        }
    }

    @Test
    fun theFetchedFilesProveTheNewKeyWithinTheUnlock() {
        document(personal)
        started()
        // An earlier run added the key and the process ended before the proof.
        val core = FileStores()
        core.open(personal.id, personal.label, documents.bytes.getValue(personal.uri), device)
        core.addRecipient(personal.id, "Pixel", fresh.recipient())
        documents.bytes[personal.uri] = (core.save(personal.id, documents.bytes.getValue(personal.uri), null) as SaveOutcome.Write).bytes
        val proofs = mutableListOf<String>()
        val rotation = FileKeyRotation(state, { retired += it }, opens = { bytes, identity ->
            proofs += identity.recipient()
            FileKeyRotation.opensWith(bytes, identity)
        })
        val files = FileSource(FileStores(), list, documents, git, seeds)
        val fetched = files.fetch()
        files.open(identities(), fetched)
        rotation.proveFetched(identities(), fetched)
        assertEquals(setOf(personal.id), state.rotation?.proven)
        assertEquals(listOf(fresh.recipient()), proofs)
        // The run goes on to the removal without proving again.
        assertEquals(RotationStatus(done = true), rotation.run(identities(), files))
        assertEquals(1, proofs.size)
    }

    @Test
    fun newStoreFilesAreEncryptedToTheStoreFileKeyOnceItIsSeparate() {
        document(shared)
        started()
        unlock()
        assertEquals(1, state.generation)
        val vault = unlock()
        vault.files.create(personal, "Pixel", identities().fileIdentity)
        assertTrue(opens(documents.bytes.getValue(personal.uri), fresh))
        assertFalse(opens(documents.bytes.getValue(personal.uri), device))
    }
}
