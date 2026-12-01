// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The ways from the main screen into the import and export of Google Password Manager's CSV. */
class MigrationTest {
    private val created = "content://created"

    private fun model(vararg files: StoreFile): Pair<MainModel, FakeEnvironment> {
        val env = FakeEnvironment(null, *files)
        val model = MainModel(env)
        env.redraw = model::render
        files.forEach { env.documents[it.uri] = "mail=pw" }
        env.periodOpen = false
        model.render()
        if (files.isNotEmpty()) {
            model.unlock()
            env.finishAll()
        }
        return model to env
    }

    @Test
    fun movingFromGoogleCreatesAStoreFileThenOpensTheImport() {
        val (model, env) = model()
        assertEquals(Route.Welcome, model.ui.route)
        model.migrate()
        assertEquals(Route.CreateFile("", null), model.ui.route)
        model.chooseLocation("Personal")
        env.finishAll()
        assertEquals(0, env.importsStarted)
        model.documentCreated(created, "Personal.age")
        env.finishAll()
        assertEquals("Personal", (model.ui.route as Route.Entries).store.label)
        assertEquals(1, env.importsStarted)
    }

    @Test
    fun aStoreFileCreatedAfterLeavingTheMoveOpensNoImport() {
        val (model, env) = model()
        model.migrate()
        model.back()
        assertEquals(Route.Welcome, model.ui.route)
        model.newFile()
        model.chooseLocation("Personal")
        env.finishAll()
        model.documentCreated(created, "Personal.age")
        env.finishAll()
        assertTrue(model.ui.route is Route.Entries)
        assertEquals(0, env.importsStarted)
    }

    @Test
    fun aStoreFileThatWasNotCreatedOpensTheImportOnceTheNextOneIs() {
        val (model, env) = model()
        env.docs.writeError = SecurityException("revoked")
        model.migrate()
        model.chooseLocation("Personal")
        env.finishAll()
        model.documentCreated(created, "Personal.age")
        env.finishAll()
        assertTrue(model.ui.route is Route.CreateFile)
        assertEquals(0, env.importsStarted)
        env.docs.writeError = null
        model.chooseLocation("Personal")
        env.finishAll()
        model.documentCreated("content://second", "Personal.age")
        env.finishAll()
        assertEquals(1, env.importsStarted)
    }

    @Test
    fun theStoresMenuOpensTheImportAndTheExportOverTheStores() {
        val (model, env) = model(StoreFile("file-1", "content://personal", "Personal"))
        assertTrue(model.ui.route is Route.Stores)
        model.importCsv()
        model.exportCsv()
        assertEquals(1, env.importsStarted)
        assertEquals(1, env.exportsStarted)
        assertTrue(model.ui.route is Route.Stores)
    }
}
