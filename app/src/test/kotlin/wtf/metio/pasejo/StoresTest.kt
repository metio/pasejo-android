// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.io.FileNotFoundException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.AppRequest
import wtf.metio.pasejo.core.FileRefusal
import wtf.metio.pasejo.core.FillMatch
import wtf.metio.pasejo.core.FillRequest
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.QueryResult

class StoresTest {
    private val personal = StoreFile("file-1", "content://personal", "Personal")
    private val work = StoreFile("file-2", "content://work", "Work")
    private val docs = FakeDocuments()
    private val documents = docs.texts
    private val core = FakeFileStores()
    private val list = FakeStoreFileList()
    private val files = FileSource(core, list, docs)

    private fun vault(device: FakeDevice? = null) = Vault({ device }, files)

    private fun found(store: String, name: String, score: Double) =
        FillMatch(store = store, storeLabel = store, name = name, username = "", url = null, exact = false, confirm = false, score = score)

    @Test
    fun readsGoToTheSourceThatListsTheStore() {
        list.add(personal)
        documents[personal.uri] = "mail=from-file;@mail=JBSWY3DP"
        val vault = vault(FakeDevice())
        vault.open(Identities(unusedIdentity))
        assertEquals("from-file", vault.reveal("file-1", "mail"))
        assertEquals("hunter2\nuser: me", vault.reveal("s1", "mail"))
        assertEquals("654321", vault.totp("file-1", "mail").code)
        assertEquals(listOf("s1", "file-1"), vault.stores().map { it.id })
    }

    @Test
    fun aStoreNoOpenSourceListsIsNotFound() {
        val vault = vault(FakeDevice().apply { unlocked = false })
        assertThrows(MobileException.NotFound::class.java) { vault.reveal("s1", "mail") }
    }

    @Test
    fun mergedResultsOrderMatchesByScoreAndKeepEveryVerifiedDomain() {
        val request = FillRequest(listOf("bank.example"), null, AppRequest("com.bank", listOf("AB")))
        val merged = mergeResults(
            request,
            listOf(
                QueryResult(listOf(found("s1", "b", 0.5)), emptyList(), request.copy(domains = listOf("bank.example", "bank.com"))),
                QueryResult(listOf(found("file-1", "a", 0.9), found("file-1", "c", 0.5)), emptyList(), request),
            ),
        )
        assertEquals(listOf("a", "b", "c"), merged.matches.map { it.name })
        assertEquals(listOf("bank.example", "bank.com"), merged.request.domains)
        assertEquals(request.app, merged.request.app)
    }

    @Test
    fun lookalikesCountOnlyWhenNoSourceMatched() {
        val request = FillRequest(listOf("bank.example"), "https", null)
        val none = QueryResult(emptyList(), listOf("bank-example.com"), request)
        assertEquals(listOf("bank-example.com", "bnak.example"), mergeResults(request, listOf(none, none.copy(lookalikes = listOf("bnak.example")))).lookalikes)
        val some = QueryResult(listOf(found("s1", "a", 1.0)), emptyList(), request)
        assertEquals(emptyList<String>(), mergeResults(request, listOf(none, some)).lookalikes)
    }

    @Test
    fun aFileThatDoesNotOpenIsNeverListed() {
        documents[personal.uri] = "old"
        core.refused += "old"
        assertThrows(MobileException.NotARecipient::class.java) { files.add(personal, Identities(unusedIdentity)) }
        assertEquals(emptyList<StoreFile>(), list.all())
    }

    @Test
    fun whenNothingOpensTheFirstFailureIsTheUnlocksError() {
        list.add(personal)
        list.add(work)
        assertThrows(FileNotFoundException::class.java) { vault().open(Identities(unusedIdentity)) }
    }

    @Test
    fun aDeviceThatFailsAloneFailsTheUnlock() {
        val device = FakeDevice().apply {
            unlocked = false
            unlockError = MobileException.Network("unreachable")
        }
        assertThrows(MobileException.Network::class.java) { vault(device).open(Identities(unusedIdentity)) }
    }

    @Test
    fun aDeviceThatJoinedNoOrganizationIsNotUnlocked() {
        val device = FakeDevice().apply {
            unlocked = false
            organization = null
            unlockError = IllegalStateException("must not unlock")
        }
        list.add(personal)
        documents[personal.uri] = "mail=pw"
        val vault = vault(device)
        vault.open(Identities(unusedIdentity))
        assertEquals(null, vault.deviceError)
    }

    @Test
    fun lockingClosesTheFilesAndForgetsTheirFailures() {
        list.add(personal)
        list.add(work)
        documents[work.uri] = "vpn=pw"
        val vault = vault()
        vault.open(Identities(unusedIdentity))
        assertEquals(1, files.failed().size)
        vault.lock()
        assertFalse(core.unlocked())
        assertEquals(emptyList<FailedFile>(), files.failed())
        assertEquals(2, list.all().size)
    }

    @Test
    fun forgettingClosesTheFilesAndClearsTheList() {
        list.add(personal)
        documents[personal.uri] = "mail=pw"
        val vault = vault()
        vault.open(Identities(unusedIdentity))
        assertTrue(core.unlocked())
        vault.forget()
        assertFalse(core.unlocked())
        assertEquals(emptyList<StoreFile>(), list.all())
    }

    @Test
    fun openFilesAreNotReadAgain() {
        list.add(personal)
        documents[personal.uri] = "mail=pw"
        files.open(Identities(unusedIdentity))
        files.open(Identities(unusedIdentity))
        assertEquals(1, core.opens)
    }

    @Test
    fun onlyStoreFilesHaveAnEditor() {
        list.add(personal)
        documents[personal.uri] = "mail=pw"
        val vault = vault(FakeDevice())
        vault.open(Identities(unusedIdentity))
        assertEquals(files, vault.editor("file-1"))
        assertEquals(null, vault.editor("s1"))
        assertEquals(null, vault.editor("unknown"))
    }

    @Test
    fun aSaveOfAnUnchangedStoreWritesNothing() {
        list.add(personal)
        documents[personal.uri] = "mail=pw"
        files.open(Identities(unusedIdentity))
        assertEquals(SaveResult.Saved, files.save("file-1", null))
        assertEquals(emptyList<String>(), docs.writes)
    }

    @Test
    fun aDocumentChangedDuringASaveWithoutTheKeyIsNotWrittenOver() {
        list.add(personal)
        documents[personal.uri] = "mail=pw"
        files.open(Identities(unusedIdentity))
        core.setSecret("file-1", "bank", "1234")
        docs.afterRead = { documents[personal.uri] = "mail=pw\nshop=other device" }
        assertEquals(SaveResult.NeedsIdentity, files.save("file-1", null))
        assertEquals(emptyList<String>(), docs.writes)
        assertEquals("mail=pw\nshop=other device", documents[personal.uri])
    }

    @Test
    fun aDocumentTheCoreNoLongerTrustsIsNotWrittenOverAndKeepsTheEdit() {
        list.add(personal)
        documents[personal.uri] = "mail=pw"
        files.open(Identities(unusedIdentity))
        core.setSecret("file-1", "bank", "1234")
        documents[personal.uri] = "mail=forged"
        core.storeChange = storeChange
        val refused = assertThrows(MobileException.File::class.java) { files.save("file-1", Identities(unusedIdentity)) }
        assertEquals(FileRefusal.STORE_CHANGED, refused.refusal)
        assertEquals(emptyList<String>(), docs.writes)
        assertEquals("mail=forged", documents[personal.uri])
        assertTrue(files.edited("file-1"))
    }

    @Test
    fun aRefusedDeleteLeavesTheStoreOpenAndListed() {
        list.add(personal)
        documents[personal.uri] = "mail=pw"
        files.open(Identities(unusedIdentity))
        docs.deleteRefused = true
        assertThrows(DocumentNotDeletedException::class.java) { files.remove("file-1", delete = true) }
        assertEquals(listOf(personal), list.all())
        assertEquals(listOf("file-1"), files.stores().map { it.id })
        assertEquals(emptyList<String>(), docs.released)
    }

    @Test
    fun removingAFailedFileForgetsItsFailure() {
        list.add(personal)
        files.open(Identities(unusedIdentity))
        assertEquals(1, files.failed().size)
        files.remove("file-1")
        assertEquals(emptyList<FailedFile>(), files.failed())
        assertEquals(emptyList<StoreFile>(), list.all())
        assertEquals(listOf(personal.uri), docs.released)
    }

    @Test
    fun anUnlockWithNothingToOpenFails() {
        assertThrows(NothingOpenedException::class.java) { vault().open(Identities(unusedIdentity)) }
        assertThrows(NothingOpenedException::class.java) { vault(FakeDevice().apply { organization = null; unlocked = false }).open(Identities(unusedIdentity)) }
        assertThrows(MobileException.NotSignedIn::class.java) { vault(FakeDevice().apply { signedIn = false; unlocked = false }).open(Identities(unusedIdentity)) }
    }

    @Test
    fun removingOneOfTwoEntriesOfADocumentKeepsTheOthersAccess() {
        list.add(personal)
        list.add(personal.copy(id = "file-2"))
        documents[personal.uri] = "bank=s3cret"
        files.remove("file-1")
        assertEquals(listOf("file-2"), files.listed().map { it.id })
        assertEquals("the access the other entry reads with stays", emptyList<String>(), docs.released)
        files.remove("file-2")
        assertEquals(listOf(personal.uri), docs.released)
    }
}
