// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.DecryptionIdentity
import wtf.metio.pasejo.core.FileStores
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.generateSecret
import wtf.metio.pasejo.core.softwareAgreement

/** Store files moving from a phone's previous, classic identity to its current one, through the core built for this computer. */
class StoreMoveTest {
    private val current = pqIdentity()
    private val previous = classicIdentity()
    private val personal = StoreFile("personal", "content://personal", "Personal")
    private val shared = StoreFile("shared", "content://shared", "Shared")
    private val documents = Documents()

    /** Documents as bytes, since a store file is binary. */
    private class Documents : StoreDocuments {
        val bytes = HashMap<String, ByteArray>()
        override fun read(uri: String) = bytes[uri] ?: throw java.io.FileNotFoundException(uri)
        override fun write(uri: String, bytes: ByteArray) {
            this.bytes[uri] = bytes
        }
        override fun release(uri: String) = Unit
        override fun delete(uri: String) {
            bytes.remove(uri)
        }
    }

    private fun classicIdentity() = DecryptionIdentity.classic(softwareAgreement(generateSecret()))

    /** Creates `file` encrypted to the previous identity, holding one secret, with `others` as further recipients. */
    private fun created(file: StoreFile, vararg others: Pair<String, String>) {
        val source = FileSource(FileStores(), FakeStoreFileList(), documents)
        source.create(file, "Pixel", previous)
        source.setSecret(file.id, "mail", "hunter2")
        for ((name, key) in others) source.addRecipient(file.id, name, key)
        assertEquals(SaveResult.Saved, source.save(file.id, null))
    }

    /** Opens `files` as an unlock of the app's own screen does, with a core that has nothing open yet. */
    private fun unlocked(vararg files: StoreFile, move: Boolean = true): Vault {
        val vault = Vault({ null }, FileSource(FileStores(), FakeStoreFileList(*files), documents))
        vault.open(Identities(current, previous, move))
        return vault
    }

    private fun opensWith(file: StoreFile, identity: DecryptionIdentity) =
        FileStores().open(file.id, file.label, documents.read(file.uri), identity).secrets

    @Test
    fun anUnlockMovesAStoreFileToTheCurrentRecipient() {
        created(personal)
        val vault = unlocked(personal)
        // The file proves it opens with the current identity only at the next unlock.
        assertEquals(KeyMove(emptyList(), serverWaiting = false, done = false), vault.keyMove)
        assertEquals(KeyMove(emptyList(), serverWaiting = false, done = true), unlocked(personal).keyMove)
        assertEquals(listOf("mail"), opensWith(personal, current))
        assertThrows(MobileException.NotARecipient::class.java) { opensWith(personal, previous) }
        val phone = vault.files.recipients(personal.id).single()
        assertEquals("Pixel", phone.name)
        assertEquals(current.recipient(), phone.publicKey)
        assertEquals(false, vault.files.edited(personal.id))
        assertEquals("hunter2", vault.reveal(personal.id, "mail"))
    }

    @Test
    fun aStoreWithOtherClassicRecipientsStaysAndIsNamedWithThem() {
        created(personal)
        created(shared, "Alice" to classicIdentity().recipient())
        val before = documents.read(shared.uri)
        val vault = unlocked(personal, shared)
        assertEquals(listOf(BlockedStore("Shared", listOf("Alice"))), vault.keyMove?.blocked)
        assertEquals(false, vault.keyMove?.done)
        assertTrue(documents.read(shared.uri).contentEquals(before))
        assertEquals(false, vault.files.edited(shared.id))
        assertEquals(listOf("mail"), opensWith(shared, previous))
        assertEquals(listOf("mail"), opensWith(personal, current))
    }

    @Test
    fun laterUnlocksOpenMovedAndBlockedStoresWithTheirOwnIdentities() {
        created(personal)
        created(shared, "Alice" to classicIdentity().recipient())
        unlocked(personal, shared)
        val autofill = unlocked(personal, shared, move = false)
        assertEquals(setOf("personal", "shared"), autofill.stores().map { it.id }.toSet())
        assertEquals(null, autofill.keyMove)
    }

    @Test
    fun aSaveMergesAMovedStoreWithTheCurrentIdentity() {
        created(personal)
        val vault = unlocked(personal)
        // Another device of the same person writes the moved file meanwhile.
        val other = FileStores()
        other.open(personal.id, personal.label, documents.read(personal.uri), current)
        other.setSecret(personal.id, "bank", "s3cret")
        val written = (other.save(personal.id, documents.read(personal.uri), null) as wtf.metio.pasejo.core.SaveOutcome.Write).bytes
        documents.write(personal.uri, written)
        vault.files.setSecret(personal.id, "mail", "changed")
        assertEquals(SaveResult.Saved, vault.files.save(personal.id, Identities(current, previous)))
        assertEquals(listOf("bank", "mail"), opensWith(personal, current).sorted())
    }

    @Test
    fun aBlockedStoreMergesWithThePreviousIdentity() {
        created(shared, "Alice" to classicIdentity().recipient())
        val vault = unlocked(shared)
        val other = FileStores()
        other.open(shared.id, shared.label, documents.read(shared.uri), previous)
        other.setSecret(shared.id, "bank", "s3cret")
        val written = (other.save(shared.id, documents.read(shared.uri), null) as wtf.metio.pasejo.core.SaveOutcome.Write).bytes
        documents.write(shared.uri, written)
        vault.files.setSecret(shared.id, "mail", "changed")
        assertEquals(SaveResult.Saved, vault.files.save(shared.id, Identities(current, previous)))
        assertEquals(listOf("bank", "mail"), opensWith(shared, previous).sorted())
    }

    @Test
    fun aStoreThatDidNotOpenKeepsTheMoveUndone() {
        created(personal)
        val missing = StoreFile("gone", "content://gone", "Gone")
        val vault = unlocked(personal, missing)
        assertEquals(false, vault.keyMove?.done)
        assertEquals(listOf("mail"), opensWith(personal, current))
    }

    @Test
    fun aStoreCreatedNowIsEncryptedToTheCurrentRecipient() {
        val source = FileSource(FileStores(), FakeStoreFileList(), documents)
        source.create(personal, "Pixel", Identities(current, previous).current)
        assertEquals(current.recipient(), source.recipients(personal.id).single().publicKey)
    }
}
