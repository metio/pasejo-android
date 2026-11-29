// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.FileConflict
import wtf.metio.pasejo.core.StoreView

class RecipientsTest {
    private val personal = StoreFile("file-1", "content://personal", "Personal")
    private val phone = "!Pixel=$PHONE_KEY;"
    private val laptop = "!Laptop=age1laptop;"

    /** A model whose one store file holds `text`, open on its recipients screen. */
    private fun recipients(text: String, device: FakeDevice? = null): Pair<MainModel, FakeEnvironment> {
        val env = FakeEnvironment(device, personal)
        val model = MainModel(env)
        env.redraw = model::render
        env.documents[personal.uri] = text
        env.periodOpen = false
        device?.unlocked = false
        model.render()
        env.finishAll()
        model.unlock()
        env.finishAll()
        model.openStore(model.view())
        model.openRecipients()
        return model to env
    }

    private fun MainModel.view(): StoreView = requireNotNull((ui.route as Route.Stores).stores.first { it.file }.view)
    private fun MainModel.route() = ui.route as Route.Recipients
    private fun MainModel.keys() = route().recipients.map { it.publicKey }

    @Test
    fun theListMarksThisPhoneAndOffersNoRemovalForIt() {
        val (model, _) = recipients("$phone$laptop!Fido=age1plugin1xyz;mail=pw")
        val route = model.route()
        assertEquals(
            listOf(
                RecipientRow("Pixel", PHONE_KEY, device = true, supported = true, removable = false),
                RecipientRow("Laptop", "age1laptop", device = false, supported = true, removable = true),
                RecipientRow("Fido", "age1plugin1xyz", device = false, supported = false, removable = true),
            ),
            route.recipients,
        )
        assertEquals("pasejo store add --path Personal --name Personal", route.command)
        assertTrue(model.ui.navigable)
        model.back()
        assertEquals("Personal", (model.ui.route as Route.Entries).store.label)
    }

    @Test
    fun anAddedRecipientIsSavedAtOnce() {
        val (model, env) = recipients(phone)
        val store = model.route().store
        model.addRecipient()
        assertEquals(Route.AddRecipient(store, "", "", null), model.ui.route)
        model.saveRecipient(" Laptop ", " age1laptop\n")
        assertTrue(model.ui.route is Route.Busy)
        env.finishAll()
        assertEquals("$phone$laptop", env.documents[personal.uri])
        assertEquals(listOf("file-1"), env.core.commits)
        assertEquals(listOf(PHONE_KEY, "age1laptop"), model.keys())
        assertNull(model.route().saveProblem)
    }

    @Test
    fun aRefusedKeyKeepsTheFormWithTheTranslatedReason() {
        val (model, env) = recipients(phone)
        model.addRecipient()
        model.saveRecipient("Laptop", "hello")
        env.finishAll()
        val form = model.ui.route as Route.AddRecipient
        assertEquals("Laptop", form.name)
        assertEquals("hello", form.publicKey)
        assertEquals("text ${R.string.refusal_not_a_key} []", form.problem)
        assertEquals(emptyList<Boolean>(), env.core.saves)
        assertEquals(phone, env.documents[personal.uri])
        model.back()
        assertEquals(listOf(PHONE_KEY), model.keys())
    }

    @Test
    fun aRemovedRecipientIsSavedAtOnce() {
        val (model, env) = recipients("$phone$laptop")
        model.removeRecipient(model.route().store, "age1laptop")
        env.finishAll()
        assertEquals(phone, env.documents[personal.uri])
        assertEquals(listOf(PHONE_KEY), model.keys())
    }

    @Test
    fun aRecipientChangeToAChangedDocumentIsMergedAfterAnAuthentication() {
        val (model, env) = recipients(phone)
        env.documents[personal.uri] = "${phone}mail=laptop;"
        model.addRecipient()
        model.saveRecipient("Laptop", "age1laptop")
        env.finishAll()
        assertEquals(listOf(false, true), env.core.saves)
        assertEquals("${phone}${laptop}mail=laptop;", env.documents[personal.uri])
        assertEquals(listOf(PHONE_KEY, "age1laptop"), model.keys())
    }

    @Test
    fun conflictsOfARecipientChangeAreShownAndNothingIsWritten() {
        val (model, env) = recipients("$phone$laptop")
        env.documents[personal.uri] = "${phone}!Laptop=age1other;"
        env.core.conflicting += FileConflict("recipient", "age1laptop")
        model.removeRecipient(model.route().store, "age1laptop")
        env.finishAll()
        assertEquals(listOf(FileConflict("recipient", "age1laptop")), (model.ui.route as Route.Conflicts).conflicts)
        assertEquals(emptyList<String>(), env.docs.writes)
        model.back()
        assertEquals(listOf(PHONE_KEY), model.keys())
    }

    @Test
    fun aFailedWriteLeavesTheRecipientsScreenSayingWhy() {
        val (model, env) = recipients(phone)
        env.docs.writeError = SecurityException("revoked")
        model.addRecipient()
        model.saveRecipient("Laptop", "age1laptop")
        env.finishAll()
        assertEquals("text ${R.string.save_failed} [text ${R.string.error_unexpected} []]", model.route().saveProblem)
        assertEquals(phone, env.documents[personal.uri])
        assertTrue(env.core.edited("file-1"))
        env.docs.writeError = null
        model.retrySave(model.route().store)
        env.finishAll()
        assertEquals("$phone$laptop", env.documents[personal.uri])
        assertNull(model.route().saveProblem)
    }

    @Test
    fun aReadOnlyStoreListsItsRecipientsWithoutChanges() {
        val (model, env) = recipients("$phone!Fido=age1plugin1xyz;")
        env.core.unwritable["file-1"] = "age1plugin1xyz"
        model.render()
        val route = model.route()
        assertEquals(Edits.ReadOnly("age1plugin1xyz"), route.edits)
        assertTrue(route.recipients.none { it.removable })
        assertEquals(2, route.recipients.size)
    }

    @Test
    fun theCommandForTheComputerStaysThroughEditsFailuresAndReadOnlyStores() {
        val bank = StoreFile("file-1", "content://personal", "Bank", "bank store.age")
        val env = FakeEnvironment(null, bank)
        val model = MainModel(env)
        env.redraw = model::render
        env.documents[bank.uri] = phone
        env.periodOpen = false
        model.render()
        model.unlock()
        env.finishAll()
        model.openStore(model.view())
        model.openRecipients()
        val command = "pasejo store add --path 'bank store.age' --name Bank"
        assertEquals(command, model.route().command)

        env.docs.writeError = SecurityException("revoked")
        model.addRecipient()
        model.saveRecipient("Laptop", "age1laptop")
        env.finishAll()
        assertEquals(command, model.route().command)

        env.core.unwritable["file-1"] = "age1plugin1xyz"
        model.render()
        assertEquals(Edits.ReadOnly("age1plugin1xyz"), model.route().edits)
        assertEquals(command, model.route().command)

        model.back()
        model.openRecipients()
        assertEquals(command, model.route().command)
    }

    @Test
    fun aServersStoreHasNoRecipientsScreen() {
        val (model, _) = recipients(phone, FakeDevice())
        model.back()
        model.back()
        model.openStore(teamStore)
        model.openRecipients()
        assertEquals(teamStore, (model.ui.route as Route.Entries).store)
        assertFalse(model.ui.route is Route.Recipients)
    }

    @Test
    fun keysAreShortenedToTheirStartAndEnd() {
        assertEquals("age1laptop", shortKey("age1laptop"))
        assertEquals("age1qyqszqgpqy…ab12cd34", shortKey("age1qyqszqgpqyqszqgpqyqszqgpqyqszqgpqyab12cd34"))
    }
}
