// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.StoreReader
import wtf.metio.pasejo.core.TransferEntry
import wtf.metio.pasejo.core.TransferEntry.ONE_TIME_PASSWORD
import wtf.metio.pasejo.core.TransferEntry.SECRET
import wtf.metio.pasejo.core.TransferMode
import wtf.metio.pasejo.core.TransferReaders
import wtf.metio.pasejo.core.TransferRefusal
import wtf.metio.pasejo.core.WriteRefusal

/**
 * The screen that copies and moves an entry, over the fakes: the server's
 * store Team holds `mail` with both kinds and the secret `bank`; Personal
 * holds `wiki` with both, a counting `safe`, and the secret `note`; Shared
 * is empty.
 */
class TransferModelTest {
    private val personal = "content://personal"
    private val shared = "content://shared"
    private val env = FakeEnvironment(FakeDevice(), StoreFile("personal", personal, "Personal"), StoreFile("shared", shared, "Shared"))
    private val model = MainModel(env)
    private val both = setOf(SECRET, ONE_TIME_PASSWORD)

    init {
        env.redraw = model::render
        env.documents[personal] = "wiki=w;@wiki=seed;safe=s;#safe=4;note=n;"
        env.documents[shared] = "own=o;"
        env.periodOpen = false
        model.unlock()
        env.finishAll()
    }

    private val route get() = model.ui.route
    private val transfer get() = route as Route.Transfer
    private fun view(id: String) = env.vault.stores().first { it.id == id }

    private fun openEntry(store: String, name: String): Route.Entry {
        model.openStore(view(store))
        model.openEntry(name)
        return route as Route.Entry
    }

    /** Opens the transfer of `name` in `store` to `newName` of `target`, checked. */
    private fun checked(store: String, name: String, mode: TransferMode, target: String, newName: String = name): Route.Transfer {
        openEntry(store, name)
        model.openTransfer(mode)
        model.chooseTarget(target, newName)
        model.checkTransfer(newName)
        env.finishAll()
        return transfer
    }

    private fun run(replace: Boolean = false) {
        model.runTransfer(replace)
        env.finishAll()
    }

    private fun text(id: Int, vararg args: Any) = env.text(id, *args)

    @Test
    fun anEntryOffersACopyToAnyStoreAndAMoveOutOfAWritableOne() {
        assertTrue(openEntry("personal", "note").let { it.copyTo && it.moveTo })
        env.core.unwritable["personal"] = "age1plugin"
        assertTrue(openEntry("personal", "note").let { it.copyTo && !it.moveTo })
        env.core.unwritable["shared"] = "age1plugin"
        env.fake.writable = false
        assertFalse(openEntry("personal", "note").let { it.copyTo || it.moveTo })
    }

    @Test
    fun targetsThatCannotTakeTheEntrySayWhy() {
        openEntry("personal", "safe")
        model.openTransfer(TransferMode.MOVE)
        assertEquals(listOf("s1" to TargetRefusal.HOTP_ON_SERVER, "shared" to null), transfer.targets.map { it.store.id to it.refusal })
        assertEquals("the only choice is made", "shared", transfer.chosen)
        model.back()
        model.openTransfer(TransferMode.COPY)
        assertEquals(listOf(null, null), transfer.targets.map { it.refusal })
        assertNull(transfer.chosen)

        env.fake.policy = env.fake.policy.copy(exportAllowed = false)
        openEntry("s1", "bank")
        model.openTransfer(TransferMode.COPY)
        assertEquals(setOf(TargetRefusal.EXPORT_FORBIDDEN), transfer.targets.map { it.refusal }.toSet())
        env.fake.policy = env.fake.policy.copy(exportAllowed = true)
        env.core.setSecret("shared", "x", "y")
        model.render()
        assertEquals(TargetRefusal.UNSAVED, transfer.targets.first { it.store.id == "shared" }.refusal)
    }

    @Test
    fun aCopyLeavesTheEntryOpenWithANoticeTheNextActionClears() {
        val shown = checked("s1", "mail", TransferMode.COPY, "shared", " post ")
        assertEquals(both, shown.kinds)
        assertEquals("post", shown.check?.newName)
        run()
        assertEquals(text(R.string.transfer_copied, "post", "Shared"), (route as Route.Entry).transferred)
        assertEquals("own=o;post=hunter2\nuser: me;@post=mail;", env.documents[shared])
        assertEquals(listOf("mail", "bank"), env.fake.names)
        model.back()
        assertNull((route as Route.Entries).transferred)
    }

    @Test
    fun aMoveLeavesTheListOfTheSourceWithANotice() {
        checked("personal", "wiki", TransferMode.MOVE, "shared")
        run()
        val list = route as Route.Entries
        assertEquals("personal", list.store.id)
        assertEquals(listOf("safe", "note"), list.store.secrets)
        assertEquals(text(R.string.transfer_moved, "wiki", "Shared"), list.transferred)
        assertEquals("safe=s;note=n;#safe=4;", env.documents[personal])
        assertEquals(listOf("MOVE SECRET", "MOVE ONE_TIME_PASSWORD", "FINISH ONE_TIME_PASSWORD", "FINISH SECRET"), env.transfers.calls)
        model.openEntry("note")
        assertNull((route as Route.Entry).transferred)
    }

    @Test
    fun aMoveIntoTheServersStoreSavesTheSource() {
        checked("personal", "wiki", TransferMode.MOVE, "s1")
        run()
        assertEquals("safe=s;note=n;#safe=4;", env.documents[personal])
        assertEquals(both, view("s1").kinds("wiki"))
        assertTrue(route is Route.Entries)
        assertEquals(emptyList<String>(), env.fake.outsideCalls)
    }

    @Test
    fun theCheckTellsReadersAForeignKindAndACounter() {
        env.transfers.readers = Result.success(TransferReaders(listOf(StoreReader("age1bob", "Bob")), differ = true))
        env.documents[shared] = "own=o;note=other;@note=seed;"
        env.lock()
        model.unlock()
        env.finishAll()
        val note = checked("personal", "note", TransferMode.COPY, "shared").check!!
        assertEquals(setOf(SECRET) to setOf(ONE_TIME_PASSWORD), note.taken to note.beside)
        assertEquals("Bob", note.readers?.target?.single()?.name)
        env.transfers.readers = Result.failure(MobileException.NotFound())
        val safe = checked("personal", "safe", TransferMode.COPY, "s1").check!!
        assertNull(safe.readers)
        assertEquals(env.describe(MobileException.NotFound()), safe.readersProblem)
        assertEquals(true to false, safe.hotp to safe.file)
        run()
        assertEquals("an unknown reader does not stop the copy", both, view("s1").kinds("safe"))
    }

    @Test
    fun aChangedNameOrTargetNeedsANewCheck() {
        checked("personal", "note", TransferMode.COPY, "shared")
        model.chooseTarget("s1", "note")
        assertNull(transfer.check)
        run()
        assertEquals(emptyList<String>(), env.transfers.calls)
    }

    @Test
    fun aTakenNameNeedsTheReplaceAndOverwritesOnlyWhatWasConfirmed() {
        env.core.setSecret("shared", "wiki", "old")
        env.vault.files.save("shared", null)
        checked("personal", "wiki", TransferMode.COPY, "shared")
        run()
        assertTrue("nothing runs without the confirmation", transfer.check!!.replaces)
        assertEquals(emptyList<String>(), env.transfers.calls)
        run(replace = true)
        assertEquals(listOf("COPY SECRET over", "COPY ONE_TIME_PASSWORD"), env.transfers.calls)
        assertEquals("own=o;wiki=w;@wiki=seed;", env.documents[shared])
    }

    @Test
    fun aNameTakenAfterTheCheckLeadsBackToTheQuestion() {
        checked("personal", "note", TransferMode.COPY, "s1")
        env.fake.names += "note"
        run()
        assertNull(transfer.check)
        assertEquals(text(R.string.transfer_target_taken), transfer.problem)
        model.checkTransfer("note")
        env.finishAll()
        assertTrue(transfer.check!!.replaces)
        assertNull(transfer.problem)
    }

    @Test
    fun movingAgainFinishesOrAsksWhenTheValuesDiffer() {
        checked("personal", "wiki", TransferMode.COPY, "shared")
        run()
        assertTrue(checked("personal", "wiki", TransferMode.MOVE, "shared").check!!.again)
        env.core.setSecret("shared", "wiki", "newer")
        env.vault.files.save("shared", null)
        run()
        assertTrue(transfer.check!!.let { it.differs && it.replaces })
        assertTrue("wiki=w" in env.documents.getValue(personal))
        run(replace = true)
        assertFalse("wiki" in env.documents.getValue(personal))
        assertTrue("wiki=w;" in env.documents.getValue(shared))
    }

    @Test
    fun aSaveOfTheTargetThatFailsShowsTheTargetAndThatTheSourceKeepsTheEntry() {
        checked("personal", "note", TransferMode.MOVE, "shared")
        env.docs.writeError = java.io.IOException("full")
        run()
        val list = route as Route.Entries
        assertEquals("shared", list.store.id)
        assertTrue(list.saveProblem!!.endsWith(text(R.string.transfer_source_keeps, "Personal", "note")))
        env.docs.writeError = null
        model.retrySave(list.store)
        env.finishAll()
        assertTrue("note=n;" in env.documents.getValue(shared))
        assertTrue("note=n;" in env.documents.getValue(personal))
    }

    @Test
    fun aSecondKindThatFailsSaysThatNothingWasTransferred() {
        checked("personal", "wiki", TransferMode.MOVE, "shared")
        env.transfers.errors += listOf(null, MobileException.NotFound())
        run()
        assertTrue(transfer.problem!!.startsWith(text(R.string.transfer_nothing)))
        assertNull(transfer.check)
        assertEquals("own=o;", env.documents[shared])
        assertFalse(env.core.edited("shared"))
    }

    @Test
    fun aServerThatRefusesTheSecondKindSaysWhatIsWhere() {
        checked("personal", "wiki", TransferMode.MOVE, "s1")
        env.transfers.errors += listOf(null, MobileException.Write(WriteRefusal.Busy))
        run()
        assertEquals(text(R.string.transfer_secret_only, "Personal"), transfer.problem)
        assertTrue("wiki=w;" in env.documents.getValue(personal))
        model.back()
        assertTrue(route is Route.Entry)
    }

    @Test
    fun aMoveThatStopsBetweenTheRemovalsSaysWhatIsLeftAndMovesOnAgain() {
        checked("personal", "wiki", TransferMode.MOVE, "shared")
        env.transfers.errors += listOf(null, null, null, MobileException.Transfer(TransferRefusal.SourceKept("busy")))
        run()
        assertEquals(text(R.string.transfer_secret_left, "Shared", "Personal"), (route as Route.Entry).transferred)
        assertEquals(setOf<TransferEntry>(SECRET), view("personal").kinds("wiki"))
        checked("personal", "wiki", TransferMode.MOVE, "shared")
        run()
        assertFalse("wiki" in env.documents.getValue(personal))
    }

    @Test
    fun aRepositoryWithoutAConnectionKeepsTheSource() {
        val (file, host) = env.repositoryStore("own=o;")
        env.lock()
        model.unlock()
        env.finishAll()
        assertTrue(checked("personal", "note", TransferMode.MOVE, file.id).check!!.repository)
        host.offline = true
        run()
        assertEquals(text(R.string.transfer_waiting, "note", file.label, "Personal"), (route as Route.Entry).transferred)
        assertTrue("note=n;" in env.documents.getValue(personal))
    }

    @Test
    fun aLockDropsTheTransferAndTheNotice() {
        checked("personal", "note", TransferMode.COPY, "shared")
        model.lock()
        assertTrue(route is Route.Locked)
        // The locked screen asks the server for the approval first.
        env.finishAll()
        model.unlock()
        env.finishAll()
        assertNull((route as Route.Entry).transferred)
    }

    @Test
    fun aLockWhileTheTransferRunsLeavesTheSourceComplete() {
        checked("personal", "wiki", TransferMode.MOVE, "shared")
        model.runTransfer(false)
        env.finish()
        env.lock()
        env.finishAll()
        assertTrue("wiki=w;" in env.documents.getValue(personal))
        assertTrue("@wiki=seed;" in env.documents.getValue(personal))
        assertTrue(route is Route.Locked)
    }

    @Test
    fun aTransferClosesWhenItsSourceOrItsLastTargetTakesNoWrites() {
        openEntry("s1", "bank")
        model.openTransfer(TransferMode.MOVE)
        env.fake.writable = false
        model.render()
        assertTrue(route is Route.Entry)
        openEntry("personal", "note")
        model.openTransfer(TransferMode.COPY)
        assertEquals(listOf("shared"), transfer.targets.map { it.store.id })
        env.core.unwritable["shared"] = "age1plugin"
        model.render()
        assertTrue(route is Route.Entry)
    }
}
