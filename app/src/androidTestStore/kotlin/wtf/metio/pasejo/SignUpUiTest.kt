// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import wtf.metio.pasejo.core.Founding
import wtf.metio.pasejo.core.FoundingRequestState
import wtf.metio.pasejo.hosted.ExplainScreen
import wtf.metio.pasejo.hosted.FoundScreen
import wtf.metio.pasejo.hosted.FoundingWaitsScreen
import wtf.metio.pasejo.hosted.RecoveryCodesScreen
import wtf.metio.pasejo.hosted.RequestScreen
import wtf.metio.pasejo.hosted.SignUpActivity
import wtf.metio.pasejo.hosted.SignUpUi

/** The sign-up's screens, and the main screen's way into it, which finds the sign-up by its class name. */
@RunWith(AndroidJUnit4::class)
class SignUpUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)

    @Test
    fun theSignUpResolvesByItsClassNameAndAMissingActivityDoesNot() {
        val signUp = context.packageManager.resolveActivity(Intent().setClassName(context, "wtf.metio.pasejo.hosted.SignUpActivity"), 0)
        assertEquals(SignUpActivity::class.java.name, signUp?.activityInfo?.name)
        assertNull(context.packageManager.resolveActivity(Intent().setClassName(context, "wtf.metio.pasejo.hosted.Missing"), 0))
    }

    @Test
    fun theAccountNeedsANameAndHandsOverTheTrimmedValues() {
        var chosen: Pair<String, String>? = null
        compose.setContent {
            PasejoTheme { ExplainScreen(SignUpUi.Explain(SignUpActivity.HOSTED_SERVER, "", null), { server, name -> chosen = server to name }) {} }
        }
        compose.onNodeWithTag("sign-up-server").assertTextContains(SignUpActivity.HOSTED_SERVER)
        val create = compose.onNodeWithTag("sign-up-create")
        create.performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("sign-up-name").performTextInput(" Alice ")
        create.performScrollTo().assertIsEnabled().performClick()
        assertEquals(SignUpActivity.HOSTED_SERVER to "Alice", chosen)
    }

    @Test
    fun aPhoneWithAServerCannotSignUp() {
        compose.setContent {
            PasejoTheme { ExplainScreen(SignUpUi.Explain("https://app.pasejo.org", "", text(R.string.sign_up_blocked), blocked = true), { _, _ -> }) {} }
        }
        compose.onNodeWithText(text(R.string.sign_up_blocked)).assertIsDisplayed()
        compose.onNodeWithTag("sign-up-name").assertIsNotEnabled()
        compose.onNodeWithTag("sign-up-create").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun theRecoveryCodesLeaveOnlyOnceKept() {
        var kept = 0
        val codes = (1..10).map { "code-$it" }
        compose.setContent { PasejoTheme { RecoveryCodesScreen(SignUpUi.RecoveryCodes(codes, lost = false), {}, {}, true) { kept++ } } }
        compose.onNodeWithText("code-10").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.action_back)).assertDoesNotExist()
        compose.onNodeWithTag("account-page").assertDoesNotExist()
        compose.onNodeWithTag("sign-up-codes-kept").performScrollTo().performClick()
        assertEquals(1, kept)
    }

    @Test
    fun lostRecoveryCodesSaySoAndLeadToTheAccountPage() {
        var opened = 0
        val ui = SignUpUi.RecoveryCodes(emptyList(), lost = true, problem = "no browser")
        compose.setContent { PasejoTheme { RecoveryCodesScreen(ui, {}, { opened++ }, phonePasskeySignsIn = true) {} } }
        compose.onNodeWithText(text(R.string.sign_up_codes_lost)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.account_page_phone_passkey)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("no browser").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("sign-up-codes").assertDoesNotExist()
        compose.onNodeWithTag("account-page").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test
    fun lostRecoveryCodesNameTheDevicesThatReplaceThemWhereNoBrowserUsesThePasskey() {
        var kept = 0
        val ui = SignUpUi.RecoveryCodes(emptyList(), lost = true)
        compose.setContent { PasejoTheme { RecoveryCodesScreen(ui, {}, {}, phonePasskeySignsIn = false) { kept++ } } }
        compose.onNodeWithText(text(R.string.sign_up_codes_lost_elsewhere)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.sign_up_codes_lost)).assertDoesNotExist()
        compose.onNodeWithTag("account-page").assertDoesNotExist()
        compose.onNodeWithTag("sign-up-codes-kept").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, kept) }
    }

    @Test
    fun aRefusedFoundingNamesTheSubscriptionAndOffersLater() {
        var founded: String? = null
        var later = 0
        compose.setContent {
            PasejoTheme { FoundScreen(SignUpUi.Found("", "refused"), { founded = it }, {}) { later++ } }
        }
        compose.onNodeWithText(text(R.string.sign_up_found_subscription)).assertIsDisplayed()
        compose.onNodeWithTag("sign-up-organization").performTextInput("acme")
        compose.onNodeWithTag("sign-up-found").performScrollTo().performClick()
        compose.onNodeWithTag("sign-up-later").performScrollTo().performClick()
        assertEquals("acme", founded)
        assertEquals(1, later)
    }

    @Test
    fun anAccountWaitingForItsSignUpContinuesOrStartsOver() {
        var continued = 0
        var startedOver = 0
        compose.setContent {
            PasejoTheme { AccountScreen(Route.Account("https://app.pasejo.org", pending = true), { continued++ }, {}) { startedOver++ } }
        }
        compose.onNodeWithText(text(R.string.account_pending, "https://app.pasejo.org")).assertIsDisplayed()
        compose.onNodeWithTag("account-request").assertDoesNotExist()
        compose.onNodeWithTag("account-continue").performClick()
        compose.onNodeWithTag("account-start-over").performClick()
        assertEquals(1, continued)
        assertEquals(1, startedOver)
    }

    @Test
    fun aFoundingThatWaitsNamesTheOrganizationAndFinishesOrWaitsOn() {
        var finished = 0
        var later = 0
        compose.setContent { PasejoTheme { FoundingWaitsScreen(SignUpUi.FoundingWaits("acme", "offline"), { finished++ }) { later++ } } }
        compose.onNodeWithText(text(R.string.sign_up_founding_waits, "acme")).assertIsDisplayed()
        compose.onNodeWithText("offline").assertIsDisplayed()
        compose.onNodeWithTag("sign-up-organization").assertDoesNotExist()
        compose.onNodeWithTag("sign-up-finish-founding").performScrollTo().performClick()
        compose.onNodeWithTag("sign-up-later").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1 to 1, finished to later) }
    }

    @Test
    fun anAccountWhoseFoundingWaitsNamesTheOrganization() {
        var continued = 0
        var startedOver = 0
        val route = Route.Account("https://app.pasejo.org", pending = false, founding = "acme")
        compose.setContent { PasejoTheme { AccountScreen(route, { continued++ }, {}) { startedOver++ } } }
        compose.onNodeWithText(text(R.string.account_founding_waits, "acme", "https://app.pasejo.org")).assertIsDisplayed()
        compose.onNodeWithTag("account-continue").performScrollTo().performClick()
        compose.onNodeWithTag("account-start-over").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1 to 1, continued to startedOver) }
    }

    @Test
    fun anAccountTheServerInvitesOffersARequestOrShowsTheWaitingOne() {
        var requested = 0
        var route by mutableStateOf(
            Route.Account("https://app.pasejo.org", pending = false, request = FoundingRequestState.DECLINED, mayRequest = true),
        )
        compose.setContent { PasejoTheme { AccountScreen(route, {}, { requested++ }) {} } }
        compose.onNodeWithText(text(R.string.founding_request_declined)).assertIsDisplayed()
        compose.onNodeWithTag("account-request").performScrollTo().performClick()
        assertEquals(1, requested)
        route = route.copy(request = FoundingRequestState.PENDING, mayRequest = false)
        compose.onNodeWithText(text(R.string.founding_request_pending)).assertIsDisplayed()
        compose.onNodeWithTag("account-request").assertDoesNotExist()
    }

    @Test
    fun anInvitationServerReplacesTheFormWithTheRequest() {
        var requested = 0
        val founding = Founding(mayFound = false, request = FoundingRequestState.NONE, inviteOnly = true, mayRequest = true)
        compose.setContent { PasejoTheme { FoundScreen(SignUpUi.Found("", null, founding), {}, { requested++ }) {} } }
        compose.onNodeWithText(text(R.string.founding_request_intro)).assertIsDisplayed()
        compose.onNodeWithTag("sign-up-organization").assertDoesNotExist()
        compose.onNodeWithTag("sign-up-request").performScrollTo().performClick()
        assertEquals(1, requested)
    }

    @Test
    fun aServerThatLetsNoAccountFoundSaysSoInPlaceOfTheForm() {
        val founding = Founding(mayFound = false, request = null, inviteOnly = false, mayRequest = false)
        compose.setContent { PasejoTheme { FoundScreen(SignUpUi.Found("", null, founding), {}, {}) {} } }
        compose.onNodeWithText(text(R.string.founding_forbidden)).assertIsDisplayed()
        compose.onNodeWithTag("sign-up-organization").assertDoesNotExist()
        compose.onNodeWithTag("sign-up-request").assertDoesNotExist()
    }

    @Test
    fun theRequestSendsItsNoteOrGoesBack() {
        var sent: String? = null
        var cancelled = 0
        compose.setContent { PasejoTheme { RequestScreen(SignUpUi.Request("", 280, "too long"), { sent = it }) { cancelled++ } } }
        compose.onNodeWithText("too long").assertIsDisplayed()
        compose.onNodeWithTag("sign-up-request-note").performTextInput("a team of five")
        compose.onNodeWithText("14 / 280").assertIsDisplayed()
        compose.onNodeWithTag("sign-up-request-send").performScrollTo().performClick()
        compose.onNodeWithTag("sign-up-request-cancel").performScrollTo().performClick()
        assertEquals("a team of five", sent)
        assertEquals(1, cancelled)
    }
}

/** The welcome screen of this build offers the sign-up, which opens on the hosted service without contacting it. */
@RunWith(AndroidJUnit4::class)
class SignUpEntryTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @Test
    fun theWelcomeOpensTheSignUpOnTheHostedService() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = context.applicationContext as PasejoApp
        org.junit.Assume.assumeTrue("a fresh installation", app.device == null && app.vault.files.listed().isEmpty())
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.onNodeWithTag("sign-up").performScrollTo().performClick()
            compose.waitUntil(5_000) {
                runCatching { compose.onNodeWithTag("sign-up-server").assertIsDisplayed() }.isSuccess
            }
            compose.onNodeWithTag("sign-up-server").assertTextContains(SignUpActivity.HOSTED_SERVER)
            assertNull("opening the sign-up creates no device", app.device)
            compose.onNodeWithContentDescription(context.getString(R.string.action_back)).performClick()
            compose.waitUntil(5_000) {
                runCatching { compose.onNodeWithTag("sign-up").assertExists() }.isSuccess
            }
        }
    }
}
