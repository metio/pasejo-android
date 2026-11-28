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
import wtf.metio.pasejo.core.FillMatch
import wtf.metio.pasejo.core.FillRequest
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.QueryResult

class StoresTest {
    private val personal = StoreFile("file-1", "content://personal", "Personal")
    private val work = StoreFile("file-2", "content://work", "Work")
    private val documents = mutableMapOf<String, String>()
    private val core = FakeFileStores()
    private val list = FakeStoreFileList()
    private val files = FileSource(core, list) { uri -> documents[uri]?.toByteArray() ?: throw FileNotFoundException(uri) }

    private fun vault(device: FakeDevice? = null) = Vault({ device }, files)

    private fun found(store: String, name: String, score: Double) =
        FillMatch(store = store, storeLabel = store, name = name, username = "", url = null, exact = false, confirm = false, score = score)

    @Test
    fun readsGoToTheSourceThatListsTheStore() {
        list.add(personal)
        documents[personal.uri] = "mail=from-file"
        val vault = vault(FakeDevice())
        vault.open(unusedIdentity)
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
        val request = FillRequest(listOf("bank.example"), AppRequest("com.bank", listOf("AB")))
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
        val request = FillRequest(listOf("bank.example"), null)
        val none = QueryResult(emptyList(), listOf("bank-example.com"), request)
        assertEquals(listOf("bank-example.com", "bnak.example"), mergeResults(request, listOf(none, none.copy(lookalikes = listOf("bnak.example")))).lookalikes)
        val some = QueryResult(listOf(found("s1", "a", 1.0)), emptyList(), request)
        assertEquals(emptyList<String>(), mergeResults(request, listOf(none, some)).lookalikes)
    }

    @Test
    fun aFileThatDoesNotOpenIsNeverListed() {
        documents[personal.uri] = "old"
        core.refused += "old"
        assertThrows(MobileException.NotARecipient::class.java) { files.add(personal, unusedIdentity) }
        assertEquals(emptyList<StoreFile>(), list.all())
    }

    @Test
    fun whenNothingOpensTheFirstFailureIsTheUnlocksError() {
        list.add(personal)
        list.add(work)
        assertThrows(FileNotFoundException::class.java) { vault().open(unusedIdentity) }
    }

    @Test
    fun aDeviceThatFailsAloneFailsTheUnlock() {
        val device = FakeDevice().apply {
            unlocked = false
            unlockError = MobileException.Network("unreachable")
        }
        assertThrows(MobileException.Network::class.java) { vault(device).open(unusedIdentity) }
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
        vault.open(unusedIdentity)
        assertEquals(null, vault.deviceError)
    }

    @Test
    fun lockingClosesTheFilesAndForgetsTheirFailures() {
        list.add(personal)
        list.add(work)
        documents[work.uri] = "vpn=pw"
        val vault = vault()
        vault.open(unusedIdentity)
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
        vault.open(unusedIdentity)
        assertTrue(core.unlocked())
        vault.forget()
        assertFalse(core.unlocked())
        assertEquals(emptyList<StoreFile>(), list.all())
    }

    @Test
    fun openFilesAreNotReadAgain() {
        list.add(personal)
        documents[personal.uri] = "mail=pw"
        files.open(unusedIdentity)
        files.open(unusedIdentity)
        assertEquals(1, core.opens)
    }
}
