// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GitScreensUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)

    private val deployKey = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIOMqqnkVzrm0SdG6UOoqKLsabgH5C9okWi0dh2l9GKJl pasejo Pixel 9a / Team"
    private val url = "git@example.org:me/team.git"

    @Test
    fun aKeyCardShowsItsPurposeAndFingerprintAndExpandsToTheFullKey() {
        val copied = mutableListOf<String>()
        compose.setContent {
            PasejoTheme { KeyCard("Lets this phone sync Team", deployKey, KeyFingerprints.short(deployKey), onCopy = { copied += it }) }
        }
        compose.onNodeWithText("Lets this phone sync Team").assertIsDisplayed()
        compose.onNodeWithTag("key-fingerprint").assertTextEquals(KeyFingerprints.short(deployKey))
        compose.onNodeWithTag("key-full").assertDoesNotExist()
        compose.onNodeWithTag("key-expand").performClick()
        compose.onNodeWithTag("key-full").assertTextEquals(deployKey)
        compose.onNodeWithText(text(R.string.key_type_ssh, "ssh-ed25519")).assertIsDisplayed()
        compose.onNodeWithTag("key-expand").performClick()
        compose.onNodeWithTag("key-full").assertDoesNotExist()
        compose.onNodeWithTag("key-share").assertIsDisplayed()
        compose.onNodeWithTag("key-copy").performClick()
        assertEquals(listOf(deployKey), copied)
        compose.onNodeWithTag("key-qr").performClick()
        compose.onNodeWithTag("key-qr-code").assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_close)).performClick()
        compose.onNodeWithTag("key-qr-code").assertDoesNotExist()
    }

    @Test
    fun theFormNeedsEveryFieldAndShowsAProblemNextToTheAddress() {
        var submitted: List<String>? = null
        compose.setContent {
            PasejoTheme {
                AddRepositoryScreen(
                    Route.AddRepository(RepositoryStep.FORM, "", "", "main", "", problem = RepositoryProblem(Concern.URL, "not an address")),
                    onSubmit = { label, url, branch, path -> submitted = listOf(label, url, branch, path) },
                    onEdit = {}, onConnect = {}, onConfirm = {}, onReject = {}, onCancel = {}, onCopy = {}, onBack = {},
                )
            }
        }
        compose.onNodeWithText("not an address").assertIsDisplayed()
        val submit = compose.onNodeWithTag("repository-submit")
        submit.assertIsNotEnabled()
        compose.onNodeWithTag("repository-label").performTextInput("Team")
        compose.onNodeWithTag("repository-url").performTextInput(url)
        compose.onNodeWithTag("repository-path").performTextInput("team.age")
        submit.assertIsEnabled().performScrollTo().performClick()
        assertEquals(listOf("Team", url, "main", "team.age"), submitted)
        compose.onNodeWithTag("repository-cancel").assertDoesNotExist()
    }

    @Test
    fun theDeployKeyStepShowsTheKeyAndWhereTheStoreLives() {
        var connected = false
        var cancelled = false
        compose.setContent {
            PasejoTheme {
                AddRepositoryScreen(
                    Route.AddRepository(
                        RepositoryStep.DEPLOY_KEY, "Team", url, "main", "team.age", deployKey, KeyFingerprints.short(deployKey),
                        problem = RepositoryProblem(Concern.DEPLOY_KEY, "refused"),
                    ),
                    onSubmit = { _, _, _, _ -> }, onEdit = {}, onConnect = { connected = true }, onConfirm = {}, onReject = {},
                    onCancel = { cancelled = true }, onCopy = {}, onBack = {},
                )
            }
        }
        compose.onNodeWithText(text(R.string.repository_add_deploy_key)).assertIsDisplayed()
        compose.onNodeWithTag("key-fingerprint").assertTextEquals(KeyFingerprints.short(deployKey))
        compose.onNodeWithText("refused").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("summary-url").performScrollTo().assertTextEquals(url)
        compose.onNodeWithTag("repository-connect").performScrollTo().performClick()
        assertTrue(connected)
        compose.onNodeWithTag("repository-cancel").performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.repository_start_over_message)).assertIsDisplayed()
        compose.onNode(hasText(text(R.string.action_start_over)) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        assertEquals(false, cancelled)
    }

    @Test
    fun theHostKeyStepAsksToCompareTheFingerprint() {
        val answers = mutableListOf<String>()
        compose.setContent {
            PasejoTheme {
                AddRepositoryScreen(
                    Route.AddRepository(
                        RepositoryStep.HOST_KEY, "Team", url, "main", "team.age", deployKey, KeyFingerprints.short(deployKey),
                        hostFingerprint = "SHA256:+DiY3wvvV6TuJJhbpZisF/zLDA0zPMSvHdkr4UvCOqU",
                    ),
                    onSubmit = { _, _, _, _ -> }, onEdit = {}, onConnect = {}, onConfirm = { answers += "match" },
                    onReject = { answers += "differ" }, onCancel = {}, onCopy = {}, onBack = {},
                )
            }
        }
        compose.onNodeWithText(text(R.string.repository_compare_host_key)).assertIsDisplayed()
        compose.onNodeWithText("example.org").assertIsDisplayed()
        compose.onNodeWithTag("host-fingerprint").assertTextEquals("SHA256:+DiY3wvvV6TuJJhbpZisF/zLDA0zPMSvHdkr4UvCOqU")
        compose.onNodeWithTag("host-key-differ").performScrollTo().performClick()
        compose.onNodeWithTag("host-key-match").performScrollTo().performClick()
        assertEquals(listOf("differ", "match"), answers)
    }

    private fun sync(presented: String? = null, waiting: Boolean = false) = SyncInfo(
        url = url,
        branch = "main",
        path = "team.age",
        lastSync = null,
        waiting = waiting,
        publicKey = deployKey,
        keyFingerprint = KeyFingerprints.short(deployKey),
        hostFingerprint = "SHA256:pinned",
        hostKeyConfirmed = 0L,
        presentedFingerprint = presented,
        presentedKey = presented?.let { "ssh-ed25519 AAAApresented" },
    )

    @Test
    fun theSyncSectionShowsWhereAndWhenTheStoreSyncs() {
        var synced = 0
        compose.setContent {
            PasejoTheme { SyncScreen(Route.Sync("git-1", "Team", sync(waiting = true), open = true), onSyncNow = { synced++ }, onTrust = {}, onCopy = {}, onBack = {}) }
        }
        compose.onNodeWithTag("summary-url").assertTextEquals(url)
        compose.onNodeWithTag("summary-branch").assertTextEquals("main")
        compose.onNodeWithTag("summary-path").assertTextEquals("team.age")
        compose.onNodeWithTag("sync-last").assertTextEquals(text(R.string.sync_never))
        compose.onNodeWithTag("sync-waiting").assertIsDisplayed()
        compose.onNodeWithTag("sync-now").performScrollTo().performClick()
        assertEquals(1, synced)
        compose.onNodeWithTag("key-card").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("pinned-fingerprint").performScrollTo().assertTextEquals("SHA256:pinned")
        compose.onNodeWithTag("trust-host-key").assertDoesNotExist()
    }

    @Test
    fun aChangedHostKeyStopsTheSyncAndAsksBeforeTrustingTheNewKey() {
        val trusted = mutableListOf<String>()
        compose.setContent {
            PasejoTheme {
                SyncScreen(Route.Sync("git-1", "Team", sync(presented = "SHA256:other"), open = true), onSyncNow = {}, onTrust = { trusted += it }, onCopy = {}, onBack = {})
            }
        }
        compose.onNodeWithText(text(R.string.sync_host_key_changed)).assertIsDisplayed()
        compose.onNodeWithTag("presented-fingerprint").assertTextEquals("SHA256:other")
        compose.onNodeWithTag("sync-now").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("trust-host-key").performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.trust_host_key_message, "SHA256:other")).assertIsDisplayed()
        assertEquals("nothing is trusted before the dialog's confirmation", emptyList<String>(), trusted)
    }
}
