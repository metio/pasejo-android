// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThisPhoneTest {
    private val personal = StoreFile("file-1", "content://personal", "Personal")

    /** A model on the stores screen with one open store file. */
    private fun stores(): Pair<MainModel, FakeEnvironment> {
        val env = FakeEnvironment(null, personal)
        val model = MainModel(env)
        env.redraw = model::render
        env.documents[personal.uri] = "mail=pw"
        env.periodOpen = false
        model.render()
        model.unlock()
        env.finishAll()
        assertTrue(model.ui.route is Route.Stores)
        return model to env
    }

    @Test
    fun thisPhoneShowsItsRecipientNameAndCommand() {
        val (model, env) = stores()
        model.openPhone()
        assertTrue(model.ui.route is Route.Busy)
        env.finishAll()
        assertEquals(
            Route.ThisPhone(
                "age1phone",
                "Pixel 9a",
                "pasejo recipient add --public-key age1phone --name 'Pixel 9a'",
                emptyList(),
                AutofillStatus(ServiceStatus.Active, ChromeStatus.Absent),
            ),
            model.ui.route,
        )
        assertTrue(model.ui.navigable)
        model.back()
        assertTrue(model.ui.route is Route.Stores)
    }

    @Test
    fun theRecipientIsReadOnce() {
        val (model, env) = stores()
        model.openPhone()
        env.finishAll()
        model.back()
        model.openPhone()
        assertEquals("age1phone", (model.ui.route as Route.ThisPhone).recipient)
        assertTrue(env.queue.isEmpty())
    }

    @Test
    fun withoutKeysThisPhoneOffersNothingToCopy() {
        val (model, env) = stores()
        env.keyTier = null
        model.openPhone()
        assertEquals(Route.ThisPhone(null, "Pixel 9a", null, emptyList(), AutofillStatus(ServiceStatus.Active, ChromeStatus.Absent)), model.ui.route)
        assertTrue(env.queue.isEmpty())
        assertEquals(0, env.keysEnsured)
    }

    @Test
    fun thisPhoneListsTheRepositoriesWithTheirDeployKeys() {
        val (model, env) = stores()
        val (file, _) = env.repositoryStore("mail=pw")
        model.openPhone()
        env.finishAll()
        val phone = model.ui.route as Route.ThisPhone
        assertEquals(listOf(RepositoryRow(file.id, "Team", KeyFingerprints.short("ssh-ed25519 AAAAdeploy pasejo"))), phone.repositories)
        model.openSync(file.id)
        assertEquals(file.id, (model.ui.route as Route.Sync).store)
        model.back()
        assertTrue("back leads to this phone", model.ui.route is Route.ThisPhone)
    }

    @Test
    fun aLockLeadsToTheLockedScreen() {
        val (model, env) = stores()
        model.openPhone()
        env.finishAll()
        model.lock()
        assertEquals(Route.FilesLocked(Tier.HARDWARE), model.ui.route)
    }

    @Test
    fun replacingTheKeyAsksForARotationAuthenticatesOnceAndReadsTheRecipientAgain() {
        val (model, env) = stores()
        model.openPhone()
        env.finishAll()
        val authentications = env.authentications
        model.rotateKey()
        assertTrue(model.ui.route is Route.Busy)
        env.finishAll()
        assertEquals(1, env.rotationsRequested)
        assertEquals(authentications + 1, env.authentications)
        val phone = model.ui.route as Route.ThisPhone
        assertEquals("age1phone", phone.recipient)
        // The fake app runs no rotation, so there is nothing to report.
        assertEquals(null, phone.rotation)
        assertTrue(env.queue.isEmpty())
    }
}
