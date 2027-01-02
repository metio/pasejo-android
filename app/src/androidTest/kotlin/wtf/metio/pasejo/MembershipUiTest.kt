// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.os.Bundle
import android.os.Parcel
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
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
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import wtf.metio.pasejo.core.Founding
import wtf.metio.pasejo.core.FoundingRequestState

private const val SERVER = "https://pasejo.example"
private val TOKEN = "pasejo-invite-" + "t".repeat(43)

/** The screens that create an organization or join one. */
@RunWith(AndroidJUnit4::class)
class MembershipUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)

    private val chosen = mutableListOf<String>()

    private fun choice(first: Route.Choice): (Route.Choice) -> Unit {
        var route by mutableStateOf(first)
        compose.setContent {
            PasejoTheme {
                ChoiceScreen(
                    route,
                    onFound = { chosen += "found" },
                    onRequest = { chosen += "request" },
                    onJoin = { chosen += "join" },
                    onFinish = { chosen += "finish" },
                    onStartOver = { chosen += "over" },
                    onBack = { chosen += "back" },
                )
            }
        }
        return { route = it }
    }

    private fun tap(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performClick()
    }

    @Test
    fun theChoiceOffersWhatTheServerAllowsAndAlwaysJoining() {
        val show = choice(Route.Choice(SERVER, null, asking = true))
        compose.onNodeWithText(text(R.string.choice_explanation, SERVER)).assertIsDisplayed()
        compose.onNodeWithTag("choice-found").assertDoesNotExist()
        tap("choice-join")
        show(Route.Choice(SERVER, null, asking = false))
        tap("choice-found")
        tap("choice-start-over")
        show(Route.Choice(SERVER, Founding(mayFound = false, request = null, inviteOnly = false, mayRequest = false), asking = false))
        compose.onNodeWithText(text(R.string.founding_forbidden)).assertExists()
        compose.onNodeWithTag("choice-found").assertDoesNotExist()
        show(Route.Choice(SERVER, Founding(mayFound = false, request = FoundingRequestState.DECLINED, inviteOnly = true, mayRequest = true), asking = false, cancellable = true))
        compose.onNodeWithText(text(R.string.founding_request_declined)).assertExists()
        tap("choice-request")
        compose.onNodeWithTag("choice-start-over").assertDoesNotExist()
        compose.onNodeWithContentDescription(text(R.string.action_back)).performClick()
        compose.runOnIdle { assertEquals(listOf("join", "found", "over", "request", "back"), chosen) }
    }

    @Test
    fun aFoundingThatWaitsIsFinishedOrGivenUp() {
        choice(Route.Choice(SERVER, null, asking = false, pendingFounding = "acme", problem = "offline", cancellable = true))
        compose.onNodeWithText(text(R.string.account_founding_waits, "acme", SERVER)).assertIsDisplayed()
        compose.onNodeWithText("offline").assertExists()
        compose.onNodeWithTag("choice-join").assertDoesNotExist()
        compose.onNodeWithTag("choice-found").assertDoesNotExist()
        tap("choice-finish")
        tap("choice-start-over")
        compose.runOnIdle { assertEquals(listOf("finish", "over"), chosen) }
    }

    @Test
    fun theNameOfANewOrganizationIsNeeded() {
        var founded: String? = null
        compose.setContent { PasejoTheme { FoundOrganizationScreen(Route.FoundOrganization("", "refused", serverDecides = true), { founded = it }) {} } }
        compose.onNodeWithText(text(R.string.founding_server_decides)).assertExists()
        compose.onNodeWithText("refused").assertExists()
        compose.onNodeWithTag("sign-up-found").assertIsNotEnabled()
        compose.onNodeWithTag("sign-up-organization").performTextInput(" acme ")
        tap("sign-up-found")
        compose.runOnIdle { assertEquals("acme", founded) }
    }

    /** The join form over a draft the test holds as the model does. */
    private inner class Form(route: Route.JoinOrganization) {
        var route by mutableStateOf(route)
        var pasted = mutableListOf<String>()

        @Composable
        fun Show() = PasejoTheme {
            JoinOrganizationScreen(
                route,
                onEdit = { route = route.copy(draft = it) },
                onPaste = { text ->
                    pasted += text
                    "whole" in text
                },
                onJoin = { chosen += "join" },
                onJoinWithout = { chosen += "without" },
                onStartOver = { chosen += "over" },
                onBack = { chosen += "back" },
            )
        }
    }

    @Test
    fun joiningNeedsTheOrganizationAndItsFingerprint() {
        val form = Form(Route.JoinOrganization(SERVER, JoinDraft()))
        compose.setContent { form.Show() }
        compose.onNodeWithTag("join-send").assertIsNotEnabled()
        compose.onNodeWithTag("join-org").performScrollTo().performTextInput("acme")
        compose.onNodeWithTag("join-send").assertIsNotEnabled()
        compose.onNodeWithTag("join-fingerprint").performScrollTo().performTextInput("hash")
        compose.onNodeWithTag("join-send").assertIsEnabled()
        compose.onNodeWithTag("join-token").performScrollTo().performTextInput("t")
        compose.onNodeWithTag("join-without").assertDoesNotExist()
        tap("join-send")
        compose.runOnIdle {
            assertEquals(JoinDraft("acme", "hash", "t"), form.route.draft)
            assertEquals(listOf("join"), chosen)
        }
    }

    @Test
    fun aTextThatWasReadLeavesTheField() {
        val form = Form(Route.JoinOrganization(SERVER, JoinDraft()))
        compose.setContent { form.Show() }
        compose.onNodeWithTag("join-paste").performTextInput("half")
        compose.onNodeWithTag("join-paste").assertTextContains("half")
        compose.onNodeWithTag("join-paste").performTextInput("whole")
        compose.onNodeWithText("halfwhole").assertDoesNotExist()
        compose.runOnIdle { form.route = form.route.copy(pasteProblem = "two of them") }
        compose.onNodeWithText("two of them").assertExists()
    }

    @Test
    fun aSpentInvitationOffersToGoOnWithoutIt() {
        val form = Form(Route.JoinOrganization(SERVER, JoinDraft("acme", "hash"), problem = "unusable", spent = SpentToken.UNUSABLE, cancellable = false))
        compose.setContent { form.Show() }
        compose.onNodeWithText("unusable").assertExists()
        compose.onNodeWithText(text(R.string.join_spent_unusable)).assertExists()
        compose.onNodeWithTag("join-send").assertIsNotEnabled()
        tap("join-without")
        compose.onNodeWithTag("join-token").performScrollTo().performTextInput("t")
        tap("join-send")
        tap("choice-start-over")
        compose.onNodeWithContentDescription(text(R.string.action_back)).assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf("without", "join", "over"), chosen) }
    }

    @Test
    fun aManagedValueIsLocked() {
        val form = Form(Route.JoinOrganization(SERVER, JoinDraft(org = "company"), orgManaged = true))
        compose.setContent { form.Show() }
        compose.onNodeWithTag("join-org").assertIsNotEnabled().assertTextContains("company")
        compose.onNodeWithTag("join-fingerprint").assertIsEnabled()
    }

    @Test
    fun whatTheFormSavesHoldsNeitherTheTokenNorThePastedText() {
        val registry = SaveableStateRegistry(null) { true }
        val form = Form(Route.JoinOrganization(SERVER, JoinDraft("acme", "hash")))
        compose.setContent { CompositionLocalProvider(LocalSaveableStateRegistry provides registry) { form.Show() } }
        compose.onNodeWithTag("join-paste").performTextInput("secret-text")
        compose.onNodeWithTag("join-token").performScrollTo().performTextInput("secret-token")
        compose.runOnIdle {
            val saved = registry.performSave().toString()
            assertFalse(saved, "secret" in saved)
        }
    }

    @Test
    fun aRestoredFormTakesItsValuesFromTheModelAlone() {
        val restoration = StateRestorationTester(compose)
        val form = Form(Route.JoinOrganization(SERVER, JoinDraft()))
        restoration.setContent { form.Show() }
        compose.onNodeWithTag("join-paste").performTextInput("half")
        compose.onNodeWithTag("join-token").performScrollTo().performTextInput("secret-token")
        // The model of a new process holds no draft.
        compose.runOnIdle { form.route = form.route.copy(draft = JoinDraft()) }
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("secret-token").assertDoesNotExist()
        compose.onNodeWithText("half").assertDoesNotExist()
    }
}

/** The draft of the join form in the app: a new activity finds it, and neither its saved state nor a file of the app holds its token. */
@RunWith(AndroidJUnit4::class)
class JoinDraftTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private fun bytes(state: Bundle): ByteArray = Parcel.obtain().run {
        try {
            writeBundle(state)
            marshall()
        } finally {
            recycle()
        }
    }

    /** Whether `text` stands in these bytes as UTF-8 or as a parcel writes it, in UTF-16. */
    private fun ByteArray.holds(text: String): Boolean {
        val content = String(this, Charsets.ISO_8859_1)
        return listOf(Charsets.UTF_8, Charsets.UTF_16LE).any { String(text.toByteArray(it), Charsets.ISO_8859_1) in content }
    }

    @Test
    fun aRotationKeepsTheTokenInMemoryAlone() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as PasejoApp
        assertNull("the phone has a server device", app.device)
        val step = MembershipStep.Joining(JoinDraft("acme", "hash", TOKEN))
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                instrumentation.runOnMainSync { app.membership = step }
                var saved = Bundle()
                scenario.onActivity { activity -> saved = Bundle().also { instrumentation.callActivityOnSaveInstanceState(activity, it) } }
                scenario.recreate()
                assertEquals(step, app.membership)
                assertFalse("the saved state holds the token", bytes(saved).holds(TOKEN))
                val files = File(app.applicationInfo.dataDir).walk().filter { it.isFile && it.canRead() && "code_cache" !in it.path }.toList()
                assertTrue(files.isNotEmpty())
                for (file in files) assertFalse(file.path, file.readBytes().holds(TOKEN))
            }
            instrumentation.runOnMainSync { app.forgetServer() }
            assertEquals(MembershipStep.Closed, app.membership)
        } finally {
            instrumentation.runOnMainSync { app.membership = MembershipStep.Closed }
        }
    }

    @Test
    fun aForgottenServerTakesTheOrganizationOfTheSetUp() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PasejoApp
        assertNull("the phone has a server device", app.device)
        val preferences = app.getSharedPreferences("setup", android.content.Context.MODE_PRIVATE)
        val before = preferences.all
        try {
            preferences.edit().putString("server", SERVER).putString("org", "acme").putString("genesis", "hash").putString("checkpoint", "key").commit()
            InstrumentationRegistry.getInstrumentation().runOnMainSync { app.forgetServer() }
            assertEquals(mapOf("server" to SERVER, "checkpoint" to "key"), preferences.all.toMap())
        } finally {
            preferences.edit().clear().apply { before.forEach { (key, value) -> putString(key, value as String) } }.commit()
        }
    }
}
