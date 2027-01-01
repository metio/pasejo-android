// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.FileConflict
import wtf.metio.pasejo.core.StoreView

class FileEditingTest {
    private val personal = StoreFile("file-1", "content://personal", "Personal")

    /** Every screen state the model drew, in order. */
    private val drawn = mutableListOf<MainUi>()

    /** The states drawn so far that showed `code`. */
    private fun shown(code: String) = drawn.count { it.code == Shown.Value(code) }

    /** A model whose one store file holds `text` and is open. */
    private fun unlocked(text: String, device: FakeDevice? = null): Pair<MainModel, FakeEnvironment> {
        val env = FakeEnvironment(device, personal)
        val model = MainModel(env) { drawn += it }
        env.redraw = model::render
        env.documents[personal.uri] = text
        env.periodOpen = false
        device?.unlocked = false
        model.render()
        env.finishAll()
        model.unlock()
        env.finishAll()
        return model to env
    }

    private fun MainModel.rows() = (ui.route as Route.Stores).stores
    private fun MainModel.fileRow() = rows().first { it.file }
    private fun MainModel.fileView(): StoreView = requireNotNull(fileRow().view)
    private fun MainModel.entry() = ui.route as Route.Entry

    private fun MainModel.openFileEntry(name: String): StoreView {
        val view = fileView()
        openStore(view)
        openEntry(name)
        return view
    }

    private val failedText = "text ${R.string.save_failed} [text ${R.string.error_unexpected} []]"

    @Test
    fun anEditedValueIsWrittenAndCommitted() {
        val (model, env) = unlocked("mail=old")
        val view = model.openFileEntry("mail")
        model.editSecret(view, "mail")
        env.finishAll()
        val form = model.ui.route as Route.EditSecret
        assertEquals("old", form.value)
        assertFalse(form.new)
        model.saveSecret("mail", "new")
        assertTrue(model.ui.route is Route.Busy)
        env.finishAll()
        assertEquals("mail=new;", env.documents[personal.uri])
        assertEquals(listOf("file-1"), env.core.commits)
        assertEquals(listOf(false), env.core.saves)
        assertEquals("mail", model.entry().name)
        assertFalse(env.core.edited("file-1"))
    }

    @Test
    fun aNewSecretIsAddedAndItsEntryOpens() {
        val (model, env) = unlocked("mail=old")
        model.openStore(model.fileView())
        assertEquals(Edits.Allowed, (model.ui.route as Route.Entries).edits)
        model.addSecret()
        assertTrue((model.ui.route as Route.EditSecret).new)
        model.saveSecret(" bank ", "pw\nusername: me")
        env.finishAll()
        assertEquals("mail=old;bank=pw\nusername: me;", env.documents[personal.uri])
        assertEquals("bank", model.entry().name)
        assertEquals(listOf("mail", "bank"), model.entry().store.secrets)
    }

    @Test
    fun aNewSecretNeverReplacesOneOfTheSameName() {
        val (model, env) = unlocked("mail=old")
        model.openStore(model.fileView())
        model.addSecret()
        model.saveSecret("mail", "other")
        val form = model.ui.route as Route.EditSecret
        assertEquals("text ${R.string.edit_name_taken} [mail]", form.saveProblem)
        assertEquals("other", form.value)
        assertEquals(emptyList<Boolean>(), env.core.saves)
        assertEquals("mail=old", env.documents[personal.uri])
    }

    @Test
    fun aRenamedSecretKeepsItsEntryOpenUnderTheNewName() {
        val (model, env) = unlocked("mail=pw;bank=x")
        val view = model.openFileEntry("mail")
        model.renameSecret(view, "mail", "bank")
        assertEquals("text ${R.string.edit_name_taken} [bank]", model.entry().saveProblem)
        assertEquals(emptyList<Boolean>(), env.core.saves)
        model.renameSecret(view, "mail", "email")
        env.finishAll()
        assertEquals("bank=x;email=pw;", env.documents[personal.uri])
        assertEquals("email", model.entry().name)
        assertEquals(null, model.entry().saveProblem)
    }

    @Test
    fun aRemovedSecretLeavesItsEntry() {
        val (model, env) = unlocked("mail=pw;bank=x")
        val view = model.openFileEntry("mail")
        model.removeSecret(view, "mail")
        env.finishAll()
        assertEquals("bank=x;", env.documents[personal.uri])
        assertEquals(listOf("bank"), (model.ui.route as Route.Entries).store.secrets)
    }

    @Test
    fun aChangedDocumentIsMergedAfterAnAuthentication() {
        val (model, env) = unlocked("mail=pw")
        env.documents[personal.uri] = "mail=pw;bank=laptop;"
        model.openStore(model.fileView())
        model.addSecret()
        model.saveSecret("shop", "phone")
        env.finish()
        assertEquals("the document is read before the authentication", 1, env.authentications)
        env.finish()
        assertEquals(2, env.authentications)
        assertEquals(listOf(false), env.core.saves)
        assertTrue(model.ui.route is Route.Busy)
        env.finishAll()
        assertEquals(listOf(false, true), env.core.saves)
        assertEquals("mail=pw;bank=laptop;shop=phone;", env.documents[personal.uri])
        assertEquals("shop", model.entry().name)
    }

    @Test
    fun aRenameMergedWithAnotherDevicesChangeKeepsOnlyTheNewName() {
        val (model, env) = unlocked("mail=pw;")
        env.documents[personal.uri] = "!laptop=age1laptop;mail=pw;bank=laptop;"
        val view = model.openFileEntry("mail")
        model.renameSecret(view, "mail", "email")
        env.finishAll()
        assertEquals("!laptop=age1laptop;bank=laptop;email=pw;", env.documents[personal.uri])
        assertEquals(listOf("bank", "email"), env.core.stores().single().secrets)
        assertEquals("email", model.entry().name)
    }

    @Test
    fun conflictsAreShownAndNothingIsWritten() {
        val (model, env) = unlocked("mail=pw")
        env.documents[personal.uri] = "mail=laptop;"
        env.core.conflicting += FileConflict("secret", "mail")
        val view = model.openFileEntry("mail")
        model.editSecret(view, "mail")
        env.finishAll()
        model.saveSecret("mail", "phone")
        env.finishAll()
        val route = model.ui.route as Route.Conflicts
        assertEquals(listOf(FileConflict("secret", "mail")), route.conflicts)
        assertEquals(emptyList<String>(), env.docs.writes)
        assertTrue(env.core.edited("file-1"))
        model.back()
        assertEquals("phone", (model.ui.route as Route.EditSecret).value)
        model.back()
        assertEquals("mail", model.entry().name)
        model.back()
        model.back()
        assertTrue(model.fileRow().unsaved)
    }

    @Test
    fun discardingReopensTheStoreFromItsDocument() {
        val (model, env) = unlocked("mail=pw")
        env.documents[personal.uri] = "mail=laptop;"
        env.core.conflicting += FileConflict("secret", "mail")
        val view = model.openFileEntry("mail")
        model.removeSecret(view, "mail")
        env.finishAll()
        val before = env.authentications
        model.discardEdits(view)
        env.finishAll()
        assertEquals(before + 1, env.authentications)
        assertFalse(env.core.edited("file-1"))
        assertEquals("laptop", String(env.core.reveal("file-1", "mail")))
        assertEquals("mail", model.entry().name)
    }

    @Test
    fun anUnwritableStoreOffersNoEditsAndNamesTheRecipient() {
        val (model, env) = unlocked("mail=pw;#bank=0")
        env.core.unwritable["file-1"] = "age1fido2-hmac1xyz"
        model.openStore(model.fileView())
        assertEquals(Edits.ReadOnly("age1fido2-hmac1xyz"), (model.ui.route as Route.Entries).edits)
        model.openEntry("bank")
        assertEquals(Edits.ReadOnly("age1fido2-hmac1xyz"), model.entry().edits)
        assertFalse(model.entry().hotp)
    }

    @Test
    fun anUnwritableStoreRefusesEveryEditPathWithoutAnEdit() {
        val (model, env) = unlocked("mail=pw;#bank=0")
        env.core.unwritable["file-1"] = "age1fido2-hmac1xyz"
        val view = model.openFileEntry("mail")
        model.editSecret(view, "mail")
        env.finishAll()
        assertTrue(model.ui.route is Route.Entry)
        model.renameSecret(view, "mail", "post")
        env.finishAll()
        model.removeSecret(view, "mail")
        env.finishAll()
        model.nextHotp(view, "bank")
        env.finishAll()
        model.back()
        model.addSecret()
        assertTrue(model.ui.route is Route.Entries)
        assertFalse(env.core.edited("file-1"))
        assertEquals("mail=pw;#bank=0", env.documents[personal.uri])
    }

    @Test
    fun anEditTheCoreRefusesAsReadOnlyClosesTheFormAndNamesTheRecipient() {
        val (model, env) = unlocked("mail=pw")
        val view = model.openFileEntry("mail")
        model.editSecret(view, "mail")
        env.finishAll()
        // A sync brought in a recipient this phone cannot encrypt to while the form was open.
        env.core.unwritable["file-1"] = "age1fido2-hmac1xyz"
        model.saveSecret("mail", "new")
        env.finishAll()
        val entry = model.entry()
        assertEquals(Edits.ReadOnly("age1fido2-hmac1xyz"), entry.edits)
        assertEquals(null, entry.saveProblem)
        assertFalse(env.core.edited("file-1"))
        assertEquals("mail=pw", env.documents[personal.uri])
    }

    @Test
    fun aStoreBecomingUnwritableClosesAnOpenForm() {
        val (model, env) = unlocked("mail=pw")
        model.openStore(model.fileView())
        model.addSecret()
        assertTrue(model.ui.route is Route.EditSecret)
        env.core.unwritable["file-1"] = "age1fido2-hmac1xyz"
        model.render()
        assertEquals(Edits.ReadOnly("age1fido2-hmac1xyz"), (model.ui.route as Route.Entries).edits)
    }

    @Test
    fun remoteStoresOfferCommitsWithoutRecipientsOrCounters() {
        val (model, _) = unlocked("mail=pw", FakeDevice())
        model.openStore(teamStore)
        assertEquals(Edits.Commits, (model.ui.route as Route.Entries).edits)
        assertFalse(Edits.Commits.file)
        model.openEntry("mail")
        assertEquals(Edits.Commits, model.entry().edits)
        assertFalse(model.entry().hotp)
    }

    @Test
    fun aFailedWriteKeepsTheEditPendingUntilARetryWritesIt() {
        val (model, env) = unlocked("mail=old")
        env.docs.writeError = SecurityException("revoked")
        val view = model.openFileEntry("mail")
        model.editSecret(view, "mail")
        env.finishAll()
        model.saveSecret("mail", "new")
        env.finishAll()
        val form = model.ui.route as Route.EditSecret
        assertEquals(failedText, form.saveProblem)
        assertEquals("new", form.value)
        assertEquals("mail=old", env.documents[personal.uri])
        model.back()
        model.back()
        model.back()
        assertTrue(model.fileRow().unsaved)
        env.docs.writeError = null
        model.retrySave(model.fileView())
        env.finishAll()
        assertEquals("mail=new;", env.documents[personal.uri])
        assertFalse(model.fileRow().unsaved)
    }

    @Test
    fun aHotpCodeIsShownOnlyOnceItsCounterIsWritten() {
        val (model, env) = unlocked("#bank=0")
        val view = model.openFileEntry("bank")
        assertTrue(model.entry().hotp)
        model.nextHotp(view, "bank")
        assertEquals(Shown.Hidden, model.ui.code)
        env.core.onCommit = { assertEquals(0, shown("code-0")) }
        env.finishAll()
        assertEquals(Shown.Value("code-0"), model.ui.code)
        assertEquals("#bank=1;", env.documents[personal.uri])
        assertEquals(listOf("file-1"), env.core.commits)
    }

    @Test
    fun theCoreSaysWhichOneTimePasswordsCountCodes() {
        val (model, _) = unlocked("@github=bad;#bank=0")
        model.openFileEntry("github")
        assertFalse(model.entry().hotp)
        model.back()
        model.openEntry("bank")
        assertTrue(model.entry().hotp)
    }

    @Test
    fun aHotpCodeWaitsForTheMergeOfAChangedDocument() {
        val (model, env) = unlocked("#bank=0")
        env.documents[personal.uri] = "mail=laptop;#bank=0;"
        val view = model.openFileEntry("bank")
        model.nextHotp(view, "bank")
        env.finish()
        assertEquals(0, shown("code-0"))
        env.finishAll()
        assertEquals(Shown.Value("code-0"), model.ui.code)
        assertEquals("mail=laptop;#bank=1;", env.documents[personal.uri])
    }

    @Test
    fun aHotpCodeWhoseWriteFailedIsNeverShown() {
        val (model, env) = unlocked("#bank=0")
        env.docs.writeError = java.io.FileNotFoundException("gone")
        val view = model.openFileEntry("bank")
        model.nextHotp(view, "bank")
        env.finishAll()
        assertEquals(failedText, model.entry().saveProblem)
        env.docs.writeError = null
        model.retrySave(view)
        env.finishAll()
        assertEquals(0, shown("code-0"))
        assertEquals("#bank=1;", env.documents[personal.uri])
    }

    @Test
    fun lockingDiscardsUnsavedEdits() {
        val (model, env) = unlocked("mail=old")
        env.docs.writeError = SecurityException("revoked")
        val view = model.openFileEntry("mail")
        model.removeSecret(view, "mail")
        env.finishAll()
        model.lock()
        assertEquals(Route.FilesLocked(Tier.HARDWARE), model.ui.route)
        model.unlock()
        env.finishAll()
        assertEquals("old", String(env.core.reveal("file-1", "mail")))
        assertFalse(env.core.edited("file-1"))
        val route = model.ui.route as Route.Entries
        assertEquals(listOf("mail"), route.store.secrets)
        assertEquals(null, route.saveProblem)
    }

    @Test
    fun removingAFileKeepsTheDocumentAndReleasesItsAccess() {
        val (model, env) = unlocked("mail=pw")
        model.removeFile(model.fileRow())
        env.finishAll()
        assertEquals(emptyList<StoreFile>(), env.fileList.files)
        assertEquals(listOf(personal.uri), env.docs.released)
        assertEquals("mail=pw", env.documents[personal.uri])
        assertFalse(env.core.unlocked())
        assertEquals(Route.Welcome, model.ui.route)
    }

    @Test
    fun deletingAFileDeletesTheDocumentToo() {
        val (model, env) = unlocked("mail=pw", FakeDevice())
        model.removeFile(model.fileRow(), delete = true)
        env.finishAll()
        assertEquals(emptyList<StoreFile>(), env.fileList.files)
        assertEquals(listOf(personal.uri), env.docs.deleted)
        assertEquals(null, env.documents[personal.uri])
        assertEquals(listOf("Team"), model.rows().map { it.label })
    }

    @Test
    fun aDeleteTheProviderRefusesKeepsTheStoreListed() {
        val (model, env) = unlocked("mail=pw")
        env.docs.deleteRefused = true
        model.removeFile(model.fileRow(), delete = true)
        env.finishAll()
        val route = model.ui.route as Route.Stores
        assertEquals("text ${R.string.error_delete_refused} []", route.problem)
        assertEquals(listOf("Personal"), route.stores.map { it.label })
        assertEquals(listOf(personal), env.fileList.files)
        assertEquals(emptyList<String>(), env.docs.released)
        assertEquals("pw", String(env.core.reveal("file-1", "mail")))
    }

    @Test
    fun conflictTextsFollowTheKind() {
        assertEquals(R.string.conflict_secret, conflictText("secret"))
        assertEquals(R.string.conflict_otp, conflictText("otp"))
        assertEquals(R.string.conflict_recipient, conflictText("recipient"))
    }

    @Test
    fun aDocumentThatChangedIsReadBeforeTheAuthenticationForItsMerge() {
        val (model, env) = unlocked("mail=old")
        val view = model.openFileEntry("mail")
        // Another device saved the document meanwhile, so this save needs the key to merge.
        env.documents[personal.uri] = "mail=old;bank=theirs"
        // From the authentication on, the provider no longer answers in time (a cloud
        // document provider downloading the file while the hardware key's 15 s window runs).
        env.authentication = Result.success {
            env.documents.remove(personal.uri)
            unusedIdentity
        }
        model.editSecret(view, "mail")
        env.finishAll()
        model.saveSecret("mail", "new")
        env.finishAll()
        val route = model.ui.route
        assertTrue("the merge saved without reading the document inside the window, got $route", route is Route.Entry && route.saveProblem == null)
        assertEquals("mail=new;bank=theirs;", env.documents[personal.uri])
    }

    @Test
    fun aDocumentThatChangesDuringTheAuthenticationIsNotWrittenOver() {
        val (model, env) = unlocked("mail=old")
        val view = model.openFileEntry("mail")
        env.documents[personal.uri] = "mail=old;bank=theirs"
        env.authentication = Result.success {
            env.documents[personal.uri] = "mail=old;bank=theirs;work=later"
            unusedIdentity
        }
        model.editSecret(view, "mail")
        env.finishAll()
        model.saveSecret("mail", "new")
        env.finishAll()
        assertEquals("text ${R.string.sync_moved_on} []", (model.ui.route as Route.EditSecret).saveProblem)
        assertEquals("mail=old;bank=theirs;work=later", env.documents[personal.uri])
    }

    @Test
    fun editingIsRefusedWhileTheManagedConfigurationForbidsCopying() {
        val (model, env) = unlocked("mail=hunter2")
        env.managed = ManagedConfig(allowCopy = false)
        val view = model.openFileEntry("mail")
        assertFalse(model.entry().allowCopy)
        model.editSecret(view, "mail")
        env.finishAll()
        assertTrue("the secret stays out of the copyable edit field: ${model.ui.route}", model.ui.route is Route.Entry)
        assertEquals(Shown.Message("text ${R.string.edit_copy_forbidden} []"), model.ui.value)
    }

    @Test
    fun aPolicyForbiddingCopyWhileTheEditFormLoadsKeepsTheSecretOutOfIt() {
        val (model, env) = unlocked("mail=hunter2")
        val view = model.openFileEntry("mail")
        model.editSecret(view, "mail")
        env.managed = ManagedConfig(allowCopy = false)
        env.finishAll()
        assertTrue("the value reached the copyable edit field after copying was forbidden: ${model.ui.route}", model.ui.route is Route.Entry)
        assertEquals(Shown.Message("text ${R.string.edit_copy_forbidden} []"), model.ui.value)
    }

    @Test
    fun aPolicyForbiddingCopyClosesAnOpenEditForm() {
        val (model, env) = unlocked("mail=hunter2")
        val view = model.openFileEntry("mail")
        model.editSecret(view, "mail")
        env.finishAll()
        assertEquals("hunter2", (model.ui.route as Route.EditSecret).value)
        env.managed = ManagedConfig(allowCopy = false)
        // A new policy redraws the open screen.
        model.render()
        assertTrue("the secret stays in the copyable edit field after copying was forbidden: ${model.ui.route}", model.ui.route is Route.Entry)
        assertEquals(Shown.Message("text ${R.string.edit_copy_forbidden} []"), model.ui.value)
    }

    @Test
    fun aPolicyForbiddingCopyKeepsANewSecretsFormButLocksItsValue() {
        val (model, env) = unlocked("mail=hunter2")
        model.openStore(model.fileView())
        model.addSecret()
        assertTrue((model.ui.route as Route.EditSecret).allowCopy)
        env.managed = ManagedConfig(allowCopy = false)
        model.render()
        val route = model.ui.route
        assertTrue("a new secret holds only what was typed: $route", route is Route.EditSecret)
        assertFalse("a generated password could be copied out of the form: $route", (route as Route.EditSecret).allowCopy)
    }

    @Test
    fun theOrganizationsClipboardPolicyLeavesStoreFilesAlone() {
        val (model, env) = unlocked("mail=hunter2")
        env.policy = FakeDevice().policy.copy(clipboardAllowed = false, clipboardClearSeconds = 10u)
        val view = model.openFileEntry("mail")
        assertTrue(model.entry().allowCopy)
        model.copyPassword(view, "mail")
        env.finishAll()
        assertEquals(listOf("hunter2"), env.copied)
        assertEquals(listOf(ManagedConfig.DEFAULT_CLIPBOARD_SECONDS), env.clearSeconds)
    }
}
