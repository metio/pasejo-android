// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.io.File
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import wtf.metio.pasejo.core.DecryptionIdentity
import wtf.metio.pasejo.core.Device
import wtf.metio.pasejo.core.DeviceApproval

/**
 * Settings changes from the screens' model against a pasejo server this
 * test starts. Alice's computer founds the organization, and her phone is
 * an approved device of hers, so both change its settings as an admin.
 */
class ServerSettingsTest {
    companion object {
        private lateinit var provider: OidcProvider
        private lateinit var server: LocalServer
        private lateinit var alice: CommandLine
        private lateinit var phone: Device
        private lateinit var identity: DecryptionIdentity

        private fun binary(property: String) = File(requireNotNull(System.getProperty(property)) { "$property is not set" })

        @BeforeClass
        @JvmStatic
        fun start() {
            provider = OidcProvider()
            server = LocalServer(binary("pasejo.server"), provider)
            alice = CommandLine(binary("pasejo.cli"), server, provider)
            alice.login("alice")
            val (org, genesis) = alice.createOrg("acme")
            // A device without a store has nothing to unlock.
            alice.ok("store", "create-remote", "team")
            identity = pqIdentity()
            phone = Device.create(server.url, "alice's phone", softwareSigner(), identity, emptyList())
            assertTrue("the server signs in at its identity provider", phone.connect(null).signsIn)
            provider.subject = "alice"
            phone.finishSignIn(requireNotNull(server.followToCallback(phone.startSignIn(MainActivity.REDIRECT)).location))
            phone.join(org, genesis)
            alice.ok("org", "approve", phone.deviceId(), "--fingerprint", phone.fingerprint())
            alice.ok("org", "actions", "--run")
            phone.unlock(identity)
        }

        @AfterClass
        @JvmStatic
        fun stop() {
            if (::alice.isInitialized) alice.close()
            if (::server.isInitialized) server.close()
            if (::provider.isInitialized) provider.close()
        }
    }

    /** The settings screen over the phone's real device, with `draft` chosen and reviewed. */
    private fun reviewed(draft: SettingsDraft): Pair<MainModel, FakeEnvironment> {
        val env = FakeEnvironment(phone)
        env.authentication = Result.success { identity }
        val model = MainModel(env)
        env.redraw = model::render
        model.openOrganization()
        env.finishAll()
        model.openSettings()
        env.finishAll()
        model.editSettings(draft)
        model.reviewSettings()
        env.finishAll()
        assertTrue("${model.ui.route}", model.ui.route is Route.SettingsReview)
        return model to env
    }

    private fun MainModel.settings() = ui.route as Route.OrganizationSettings

    /** The policy the computer reads from the server, which offline reads are part of. */
    private fun offlineReadsOnTheComputer() =
        alice.ok("org", "policy", "show").lines().single { "offline_reads" in it }

    @Test
    fun offlineReadsTurnedOnFromThePhoneReachTheComputer() {
        alice.ok("org", "settings", "--offline-reads", "false")
        assertTrue(offlineReadsOnTheComputer(), "false" in offlineReadsOnTheComputer())
        val (model, env) = reviewed(SettingsDraft(offlineReads = true))
        model.confirmSettings()
        env.finishAll()
        assertEquals(SettingsOutcome(env.text(R.string.settings_recorded), Tone.INFO), model.settings().outcome)
        assertEquals(true, model.settings().org?.settings?.offlineReads)
        assertTrue(offlineReadsOnTheComputer(), "true" in offlineReadsOnTheComputer())
    }

    @Test
    fun aSettingTheComputerChangesMeanwhileSurvives() {
        alice.ok("org", "settings", "--auto-join", "false", "--device-approval", "manual")
        val (model, env) = reviewed(SettingsDraft(autoJoin = true))
        alice.ok("org", "settings", "--device-approval", "automatic")
        model.confirmSettings()
        env.finishAll()
        val settings = requireNotNull(model.settings().org).settings
        assertTrue(settings.autoJoin)
        assertEquals(DeviceApproval.AUTOMATIC, settings.deviceApproval)
    }

    @Test
    fun turningOnTwoAdminsWaitsForASecondOne() {
        val (model, env) = reviewed(SettingsDraft(twoAdmin = true))
        model.confirmSettings()
        env.finishAll()
        val shown = model.settings()
        assertEquals(SettingsOutcome(env.text(R.string.settings_proposed), Tone.WARNING), shown.outcome)
        assertFalse(requireNotNull(shown.org).settings.twoAdmin)
        assertTrue(phone.proposals().any { it.kind == SETTINGS_PROPOSAL && it.author == phone.deviceId() })
        assertEquals(shown.org?.members?.single { it.you }?.name, shown.waiting?.settings?.author)
    }
}
