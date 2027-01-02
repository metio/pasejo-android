// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import wtf.metio.pasejo.core.DeviceApproval
import wtf.metio.pasejo.core.FileConflict
import wtf.metio.pasejo.core.FillMatch
import wtf.metio.pasejo.core.InvitationState
import wtf.metio.pasejo.core.OrgChange
import wtf.metio.pasejo.core.OrgRole
import wtf.metio.pasejo.core.OrgSettings
import wtf.metio.pasejo.core.PasswordOptions
import wtf.metio.pasejo.core.PolicyView
import wtf.metio.pasejo.core.RoleChoice
import wtf.metio.pasejo.core.ScimTokenView
import wtf.metio.pasejo.core.SettingsChange
import wtf.metio.pasejo.core.SettingsNotice
import wtf.metio.pasejo.core.StoreRoleKind
import wtf.metio.pasejo.core.StoreReader
import wtf.metio.pasejo.core.StoreView
import wtf.metio.pasejo.core.TransferEntry
import wtf.metio.pasejo.core.TransferMode
import wtf.metio.pasejo.core.TransferReaders
import wtf.metio.pasejo.core.WebhookView

@RunWith(AndroidJUnit4::class)
class ScreensUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)

    private val store = StoreView(id = "s", label = "Team", secrets = listOf("mail", "bank"), otp = listOf("bank", "github"), writable = true)

    private val defaults = PasswordOptions(
        length = 25u,
        numbers = true,
        lowercaseLetters = true,
        uppercaseLetters = true,
        symbols = false,
        spaces = false,
        excludeSimilarCharacters = true,
        strict = true,
    )

    @Test
    fun continuingNeedsTheServerAndNeverHalfAnOrganization() {
        var entered: SetupValues? = null
        compose.setContent {
            PasejoTheme {
                SetupScreen(SetupField(""), SetupField(""), SetupField(""), SetupField(""), Tier.HARDWARE) { entered = it }
            }
        }
        val proceed = compose.onNodeWithText(text(R.string.action_continue))
        proceed.assertIsNotEnabled()
        compose.onNodeWithTag("setup-server").performTextInput(" https://pasejo.example.com ")
        proceed.assertIsEnabled()
        compose.onNodeWithTag("setup-org").performTextInput("0123")
        proceed.assertIsNotEnabled()
        compose.onNodeWithTag("setup-genesis").performTextInput("abcd")
        proceed.assertIsEnabled().performScrollTo().performClick()
        assertEquals(SetupValues("https://pasejo.example.com", "0123", "abcd", ""), entered)
    }

    @Test
    fun aSetupChosenFromAddStoreOffersTheWayBack() {
        var back = 0
        compose.setContent {
            PasejoTheme {
                SetupScreen(SetupField(""), SetupField(""), SetupField(""), SetupField(""), Tier.HARDWARE, onBack = { back++ }) {}
            }
        }
        compose.onNodeWithContentDescription(text(R.string.action_back)).assertIsDisplayed().performClick()
        assertEquals(1, back)
    }

    @Test
    fun aSetupWithoutAnotherWayOffersNoBackArrow() {
        compose.setContent {
            PasejoTheme {
                SetupScreen(SetupField(""), SetupField(""), SetupField(""), SetupField(""), Tier.HARDWARE) {}
            }
        }
        compose.onNodeWithContentDescription(text(R.string.action_back)).assertDoesNotExist()
    }

    @Test
    fun aShortScreenScrollsTheSetupToItsButton() {
        compose.setContent {
            PasejoTheme {
                Box(Modifier.size(width = 320.dp, height = 360.dp)) {
                    SetupScreen(SetupField(""), SetupField(""), SetupField(""), SetupField(""), Tier.HARDWARE) {}
                }
            }
        }
        // Typing focuses a field below the fold, which the column scrolls into view.
        compose.onNodeWithTag("setup-genesis").performTextInput("abcd")
        // The keyboard's padding applies to the window's bottom, below this short box.
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        compose.onNodeWithText(text(R.string.action_continue)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theWelcomeSheetReachesEveryWayToAddAStore() {
        val chosen = mutableListOf<String>()
        compose.setContent {
            PasejoTheme {
                WelcomeScreen(
                    onConnect = { chosen += "connect" },
                    onOpenFile = { chosen += "open" },
                    onCreateFile = { chosen += "create" },
                    onAddRepository = { chosen += "repository" },
                )
            }
        }
        chooseEachPlace()
        assertEquals(listOf("connect", "repository", "open", "create"), chosen)
    }

    @Test
    fun theStoresSheetReachesEveryWayToAddAStore() {
        val chosen = mutableListOf<String>()
        compose.setContent {
            PasejoTheme {
                StoresScreen(
                    listOf(StoreRow("Personal", null, file = true)), offline = false, autofill = null,
                    unlockChoices = ManagedConfig().unlockChoices(), unlockSeconds = 300,
                    onChooseUnlock = {}, onOpen = {}, onAutofill = {}, onLock = {},
                    canConnect = true,
                    onConnect = { chosen += "connect" },
                    onAddFile = { chosen += "open" },
                    onCreateFile = { chosen += "create" },
                    onAddRepository = { chosen += "repository" },
                )
            }
        }
        chooseEachPlace()
        assertEquals(listOf("connect", "repository", "open", "create"), chosen)
    }

    /** Opens the add-store sheet once per place and picks it; each choice closes the sheet. */
    private fun chooseEachPlace() {
        for (place in listOf("add-store-server", "add-store-repository", "add-store-open-file", "add-store-create-file")) {
            compose.onNode(hasTestTag("add-store") and (hasText(text(R.string.action_add_store)) or hasContentDescription(text(R.string.action_add_store)))).performClick()
            compose.onNode(isHeading() and hasText(text(R.string.add_store_title))).assertIsDisplayed()
            compose.onNodeWithTag(place).performClick()
            compose.onNodeWithText(text(R.string.add_store_title)).assertDoesNotExist()
        }
    }

    @Test
    fun theAddStoreSheetNamesEachPlaceAndItsFileActions() {
        compose.setContent {
            PasejoTheme { AddStoreSheet(canConnect = true, onConnect = {}, onAddRepository = {}, onOpenFile = {}, onCreateFile = {}, onDismiss = {}) }
        }
        compose.onNodeWithTag("add-store-server").assertTextContains(text(R.string.add_store_server))
            .assertTextContains(text(R.string.add_store_server_detail))
        compose.onNodeWithTag("add-store-repository").assertTextContains(text(R.string.add_store_repository))
        compose.onNode(isHeading() and hasText(text(R.string.add_store_file))).assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.action_open_file)).assertTextContains(text(R.string.action_open_existing))
        compose.onNodeWithContentDescription(text(R.string.action_create_file)).assertTextContains(text(R.string.action_new_file))
    }

    @Test
    fun theStoresSheetHidesTheServerWithoutAWayToConnect() {
        compose.setContent {
            PasejoTheme {
                StoresScreen(
                    emptyList(), offline = false, autofill = null,
                    unlockChoices = ManagedConfig().unlockChoices(), unlockSeconds = 300,
                    onChooseUnlock = {}, onOpen = {}, onAutofill = {}, onLock = {},
                    canConnect = false,
                )
            }
        }
        compose.onNode(hasTestTag("add-store") and (hasText(text(R.string.action_add_store)) or hasContentDescription(text(R.string.action_add_store)))).performClick()
        compose.onNodeWithTag("add-store-repository").assertIsDisplayed()
        compose.onNodeWithTag("add-store-server").assertDoesNotExist()
        compose.onNodeWithText(text(R.string.add_store_server)).assertDoesNotExist()
    }

    @Test
    fun addingAFileShowsTheRecipientAndTheCommandToCopy() {
        val copied = mutableListOf<String>()
        var chosen = false
        val command = recipientCommand("age1phone", "Pixel 9a")
        compose.setContent {
            PasejoTheme {
                AddFileScreen("age1phone", command, text(R.string.add_file_not_recipient), onCopy = { copied += it }, onChoose = { chosen = true }, onBack = {})
            }
        }
        compose.onNodeWithTag("recipient").assertTextEquals("age1phone")
        compose.onNodeWithTag("command").assertTextEquals(command)
        compose.onNodeWithText(text(R.string.add_file_not_recipient)).assertIsDisplayed()
        compose.onNodeWithTag("copy-recipient").performClick()
        compose.onNodeWithTag("copy-command").performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.action_choose_file)).performScrollTo().performClick()
        assertEquals(listOf("age1phone", command), copied)
        assertEquals(true, chosen)
    }

    @Test
    fun aStoreFileThatDidNotOpenSaysWhyAndDoesNotOpen() {
        var opened = false
        compose.setContent {
            PasejoTheme {
                StoresScreen(
                    listOf(StoreRow("Personal", null, file = true, problem = "gone")), offline = false, autofill = null,
                    unlockChoices = ManagedConfig().unlockChoices(), unlockSeconds = 300,
                    onChooseUnlock = {}, onOpen = { opened = true }, onAutofill = {}, onLock = {},
                )
            }
        }
        compose.onNodeWithText("gone").assertIsDisplayed()
        compose.onNodeWithText("Personal").performClick()
        assertEquals(false, opened)
    }

    @Test
    fun theAddStoreButtonLeavesTheLastCardReachable() {
        compose.setContent {
            PasejoTheme {
                StoresScreen(
                    List(12) { StoreRow("Store $it", null, file = true) }, offline = false, autofill = AutofillStep.ChooseService(another = false),
                    unlockChoices = ManagedConfig().unlockChoices(), unlockSeconds = 300,
                    onChooseUnlock = {}, onOpen = {}, onAutofill = {}, onLock = {},
                )
            }
        }
        repeat(4) { compose.onNode(hasScrollAction()).performTouchInput { swipeUp() } }
        val autofill = compose.onNodeWithText(text(R.string.action_autofill))
        autofill.assertIsDisplayed()
        val button = compose.onNodeWithTag("add-store").fetchSemanticsNode().boundsInRoot
        assertTrue(autofill.fetchSemanticsNode().boundsInRoot.bottom <= button.top)
    }

    @Test
    fun aFailureOffersRetryAndReset() {
        var reset = false
        compose.setContent { PasejoTheme { FailedScreen("bad genesis", text(R.string.action_retry), onAction = {}) { reset = true } } }
        compose.onNodeWithText(text(R.string.action_retry)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_reset)).performClick()
        assertEquals(true, reset)
    }

    @Test
    fun aManagedFieldIsLockedAndSaysWhy() {
        compose.setContent {
            PasejoTheme {
                SetupScreen(SetupField("https://pasejo.example.com", managed = true), SetupField(""), SetupField(""), SetupField(""), Tier.SEALED) {}
            }
        }
        compose.onNodeWithTag("setup-server").assertIsNotEnabled().assertTextContains("https://pasejo.example.com")
        compose.onNodeWithTag("setup-org").assertIsEnabled()
        compose.onNodeWithText(text(R.string.setup_managed)).assertExists()
        compose.onNodeWithText(text(R.string.tier_sealed)).assertExists()
    }

    @Test
    fun onlyAnActiveDeviceCanUnlockAndOnlyAnUnapprovedOneShowsHowToApprove() {
        var status: LockStatus? by mutableStateOf(null)
        val fingerprint = "0123abcd 4567ef01 89abcdef 01234567 89abcdef"
        val code = approvalCode(fingerprint)
        val command = approveCommand("0f0f", code, "a1b2")
        var checks = 0
        compose.setContent {
            PasejoTheme {
                LockedScreen(
                    fingerprint, command, Tier.SEALED, status, onUnlock = {},
                    code = code, link = approvalLink("a1b2", "0f0f", fingerprint), onCheckAgain = { checks++ }, onReset = {},
                )
            }
        }
        val unlock = compose.onNodeWithText(text(R.string.action_unlock))
        unlock.assertIsNotEnabled()
        compose.onNodeWithText(text(R.string.locked_checking)).assertExists()
        compose.onNodeWithTag("fingerprint").assertDoesNotExist()
        compose.onNodeWithTag("approval-code").assertDoesNotExist()
        compose.onNodeWithText(text(R.string.tier_sealed)).assertExists()
        status = LockStatus(text(R.string.locked_pending, "metio"), canUnlock = false, approval = true)
        compose.onNodeWithText(text(R.string.locked_pending, "metio")).assertExists()
        compose.onNodeWithTag("fingerprint").assertTextEquals(fingerprint)
        compose.onNodeWithTag("approve").assertTextEquals(command)
        compose.onNodeWithTag("approval-code").assertTextEquals(code)
        compose.onNodeWithTag("approval-qr").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("check-again").performScrollTo().performClick()
        assertEquals(1, checks)
        unlock.assertIsNotEnabled()
        status = LockStatus(text(R.string.locked_active, "metio"), canUnlock = true)
        unlock.assertIsEnabled()
        compose.onNodeWithTag("approve").assertDoesNotExist()
    }

    @Test
    fun theUnlockPeriodIsChosenAmongThePolicysChoices() {
        var chosen: Int? = null
        compose.setContent {
            PasejoTheme {
                StoresScreen(
                    listOf(StoreRow(store.label, store, file = false)), offline = false, autofill = null,
                    unlockChoices = ManagedConfig(maxUnlockSeconds = 600).unlockChoices(), unlockSeconds = 300,
                    onChooseUnlock = { chosen = it }, onOpen = {}, onAutofill = {}, onLock = {},
                )
            }
        }
        compose.onNodeWithText(text(R.string.unlock_minutes, 5)).assertIsSelected()
        compose.onNodeWithText(text(R.string.unlock_minutes, 15)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.unlock_minutes, 1)).performClick()
        assertEquals(60, chosen)
    }

    @Test
    fun theFilterNarrowsTheEntries() {
        var opened: String? = null
        compose.setContent { PasejoTheme { EntriesScreen(store, onOpen = { opened = it }, onBack = {}) } }
        compose.onNodeWithText("github").assertExists()
        compose.onNodeWithTag("filter").performTextInput("BA")
        compose.onNodeWithText("github").assertDoesNotExist()
        compose.onNodeWithText("bank").performClick()
        assertEquals("bank", opened)
    }

    @Test
    fun valuesStayHiddenAndCopyingNeedsThePolicy() {
        var value: Shown by mutableStateOf(Shown.Hidden)
        var revealed = 0
        compose.setContent {
            PasejoTheme {
                EntryScreen(
                    name = "bank", secret = true, otp = true, allowCopy = false,
                    value = value, code = Shown.Hidden,
                    onReveal = { revealed++ }, onCopyPassword = {}, onShowCode = {}, onCopyCode = {}, onBack = {},
                )
            }
        }
        compose.onNodeWithTag("value").assertTextEquals(text(R.string.entry_hidden))
        compose.onNodeWithTag("code").assertTextEquals(text(R.string.entry_hidden))
        compose.onNodeWithText(text(R.string.action_copy_password)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.action_copy_code)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.action_reveal)).performClick()
        assertEquals(1, revealed)
        value = Shown.Value("hunter2")
        compose.onNodeWithTag("value").assertTextEquals("hunter2")
    }

    @Test
    fun copyingIsOfferedWhenThePolicyAllowsIt() {
        compose.setContent {
            PasejoTheme {
                EntryScreen(
                    name = "bank", secret = true, otp = true, allowCopy = true,
                    value = Shown.Hidden, code = Shown.Hidden,
                    onReveal = {}, onCopyPassword = {}, onShowCode = {}, onCopyCode = {}, onBack = {},
                )
            }
        }
        compose.onNodeWithText(text(R.string.action_copy_password)).assertExists()
        compose.onNodeWithText(text(R.string.action_copy_code)).assertExists()
    }

    @Test
    fun aCodeCountsDownAndAsksForTheNextOne() {
        var expired = 0
        compose.mainClock.autoAdvance = false
        compose.setContent { PasejoTheme { Text(countdown("123456", 2, generation = 1) { expired++ }, Modifier.testTag("countdown")) } }
        compose.onNodeWithTag("countdown").assertTextEquals(text(R.string.entry_code, "123 456", 2))
        // The first tick follows the first frame, so each step allows that frame.
        compose.mainClock.advanceTimeBy(1_100)
        compose.onNodeWithTag("countdown").assertTextEquals(text(R.string.entry_code, "123 456", 1))
        assertEquals(0, expired)
        compose.mainClock.advanceTimeBy(1_100)
        compose.waitForIdle()
        assertEquals(1, expired)
    }

    @Test
    fun aFormWithoutMatchesWarnsAboutLookalikes() {
        compose.setContent {
            PasejoTheme {
                FillPickerScreen("For examp1e.com", offline = false, matches = emptyList(), lookalikes = listOf("example.com"), onChoose = {}, onCancel = {})
            }
        }
        compose.onNodeWithText(text(R.string.fill_lookalikes, "example.com")).assertExists()
        compose.onNodeWithText(text(R.string.fill_no_matches)).assertExists()
    }

    @Test
    fun choosingAMatchHandsItOn() {
        val match = FillMatch(store = "s", storeLabel = "Team", name = "mail", username = "alice", url = null, exact = true, confirm = false, score = 1.0)
        var chosen: FillMatch? = null
        compose.setContent {
            PasejoTheme {
                FillPickerScreen("For example.com", offline = true, matches = listOf(match), lookalikes = listOf("examp1e.com"), onChoose = { chosen = it }, onCancel = {})
            }
        }
        compose.onNodeWithText(text(R.string.offline_notice)).assertExists()
        compose.onNodeWithText(text(R.string.fill_lookalikes, "examp1e.com")).assertDoesNotExist()
        assertNull(chosen)
        compose.onNodeWithText("alice · Team").performClick()
        assertEquals(match, chosen)
    }

    @Test
    fun withoutWallpaperColoursThePasejoPaletteApplies() {
        var light: Color? = null
        var dark: Color? = null
        compose.setContent {
            PasejoTheme(dark = false, wallpaperColours = false) { light = MaterialTheme.colorScheme.primary }
            PasejoTheme(dark = true, wallpaperColours = false) { dark = MaterialTheme.colorScheme.primary }
        }
        compose.waitForIdle()
        assertEquals(PasejoLight.primary, light)
        assertEquals(PasejoDark.primary, dark)
    }


    @Test
    fun aNewSecretNeedsANameAndHandsOnWhatWasTyped() {
        var saved: Pair<String, String>? = null
        compose.setContent {
            PasejoTheme { EditSecretScreen("", "", new = true, defaults, saveProblem = null, onSave = { name, value -> saved = name to value }, onBack = {}) }
        }
        val save = compose.onNodeWithText(text(R.string.action_save))
        save.assertIsNotEnabled()
        compose.onNodeWithTag("edit-name").performTextInput("bank")
        compose.onNodeWithTag("edit-value").performTextInput("hunter2")
        save.assertIsEnabled().performScrollTo().performClick()
        assertEquals("bank" to "hunter2", saved)
    }

    @Test
    fun anExistingSecretKeepsItsNameAndShowsWhyTheSaveFailed() {
        compose.setContent {
            PasejoTheme { EditSecretScreen("mail", "old", new = false, defaults, saveProblem = "not saved", onSave = { _, _ -> }, onBack = {}) }
        }
        compose.onNodeWithTag("edit-name").assertDoesNotExist()
        compose.onNodeWithText("not saved").assertIsDisplayed()
        compose.onNodeWithTag("edit-value").assertTextContains("old")
    }

    @Test
    fun aTransferShowsItsTargetsAndAsksBeforeItReplaces() {
        fun store(id: String, label: String) = StoreView(id, label, listOf("mail"), emptyList(), writable = true)
        val targets = listOf(TransferTarget(store("s1", "Team"), TargetRefusal.HOTP_ON_SERVER), TransferTarget(store("f2", "Shared"), null))
        val start = Route.Transfer(store("f1", "Personal"), "mail", TransferMode.MOVE, setOf(TransferEntry.SECRET), "mail", targets, chosen = null)
        val found = TransferCheck(
            "f2", "mail", start.kinds, taken = start.kinds, beside = setOf(TransferEntry.ONE_TIME_PASSWORD),
            readers = TransferReaders(listOf(StoreReader("age1bob", "Bob")), differ = true), readersProblem = null,
            hotp = false, file = true, repository = true,
        )
        var shown by mutableStateOf(start)
        val runs = mutableListOf<Boolean>()
        compose.setContent {
            PasejoTheme {
                TransferScreen(
                    shown,
                    onChoose = { id, name -> shown = shown.copy(chosen = id, newName = name) },
                    onCheck = { shown = shown.copy(newName = it, check = found) },
                    onRun = { runs += it },
                    onBack = {},
                )
            }
        }
        compose.onNodeWithText(text(R.string.transfer_hotp_on_server)).assertIsDisplayed()
        compose.onNodeWithTag("transfer-target-s1").assertIsNotEnabled()
        compose.onNodeWithText(text(R.string.action_continue)).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("transfer-target-f2").performScrollTo().performClick()
        compose.onNodeWithTag("transfer-target-f2").assertIsSelected()
        compose.onNodeWithText(text(R.string.action_continue)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.transfer_readers, "Shared", "Bob")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.transfer_beside_otp, "Shared", "mail")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.transfer_move_offline, "Shared", "Personal")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("transfer-run").performScrollTo().performClick()
        assertEquals(emptyList<Boolean>(), runs)
        compose.onNodeWithText(text(R.string.transfer_replace_secret, "Shared")).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_transfer_replace)).performClick()
        compose.waitForIdle()
        assertEquals(listOf(true), runs)
        compose.onNodeWithTag("transfer-name").performScrollTo().performTextInput("2")
        compose.onNodeWithTag("transfer-run").assertDoesNotExist()
    }

    @Test
    fun anEditableEntryOffersEditsAndConfirmsRemoval() {
        var removed = false
        compose.setContent {
            PasejoTheme {
                EntryScreen(
                    "mail", secret = true, otp = false, allowCopy = false, value = Shown.Hidden, code = Shown.Hidden,
                    onReveal = {}, onCopyPassword = {}, onShowCode = {}, onCopyCode = {}, onBack = {},
                    edits = Edits.Allowed, onRemove = { removed = true },
                )
            }
        }
        compose.onNodeWithText(text(R.string.action_edit)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_rename)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_remove)).performClick()
        assertEquals(false, removed)
        compose.onNodeWithText(text(R.string.remove_secret_message)).assertIsDisplayed()
        compose.onAllNodesWithText(text(R.string.action_remove)).onLast().performClick()
        assertEquals(true, removed)
    }

    @Test
    fun aReadOnlyEntryNamesTheRecipientAndOffersNoEdits() {
        compose.setContent {
            PasejoTheme {
                EntryScreen(
                    "bank", secret = true, otp = true, allowCopy = false, value = Shown.Hidden, code = Shown.Hidden,
                    onReveal = {}, onCopyPassword = {}, onShowCode = {}, onCopyCode = {}, onBack = {},
                    edits = Edits.ReadOnly("age1fido2-hmac1xyz"),
                )
            }
        }
        compose.onNodeWithText(text(R.string.store_read_only, "age1fido2-hmac1xyz")).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_edit)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.action_next_code)).assertDoesNotExist()
    }

    @Test
    fun aHotpEntryOffersTheNextCodeInsteadOfTheTimedOne() {
        var next = false
        compose.setContent {
            PasejoTheme {
                EntryScreen(
                    "bank", secret = false, otp = true, allowCopy = true, value = Shown.Hidden, code = Shown.Hidden,
                    onReveal = {}, onCopyPassword = {}, onShowCode = {}, onCopyCode = {}, onBack = {},
                    edits = Edits.Allowed, hotp = true, onNextCode = { next = true },
                )
            }
        }
        compose.onNodeWithText(text(R.string.action_show_code)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.action_next_code)).performClick()
        assertEquals(true, next)
    }

    @Test
    fun conflictsNameEachEntryByKindAndOfferDiscarding() {
        var discarded = false
        compose.setContent {
            PasejoTheme {
                ConflictsScreen(
                    "Personal",
                    listOf(FileConflict("secret", "mail"), FileConflict("otp", "bank"), FileConflict("recipient", "age1laptop")),
                    problem = null,
                    onRetry = {},
                    onDiscard = { discarded = true },
                    onBack = {},
                )
            }
        }
        compose.onNodeWithText(text(R.string.conflict_secret, "mail")).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.conflict_otp, "bank")).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.conflict_recipient, "age1laptop")).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_discard)).performScrollTo().performClick()
        assertEquals(true, discarded)
    }

    @Test
    fun removingAStoreFileOffersForgettingOrDeletingWithASecondConfirmation() {
        val removed = mutableListOf<Boolean>()
        val row = StoreRow("Personal", store.copy(id = "file-1", label = "Personal"), file = true, fileId = "file-1", unsaved = true)
        compose.setContent {
            PasejoTheme {
                StoresScreen(
                    listOf(row), offline = false, autofill = null,
                    unlockChoices = ManagedConfig().unlockChoices(), unlockSeconds = 300,
                    onChooseUnlock = {}, onOpen = {}, onAutofill = {}, onLock = {},
                    onRemove = { _, delete -> removed += delete },
                )
            }
        }
        compose.onNodeWithText(text(R.string.stores_unsaved)).assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.action_retry)).assertIsDisplayed()
        compose.onNodeWithTag("remove-Personal").performClick()
        compose.onNodeWithText(text(R.string.action_remove_from_app)).performClick()
        compose.onNodeWithTag("remove-Personal").performClick()
        compose.onNodeWithText(text(R.string.action_delete_file)).performClick()
        assertEquals(listOf(false), removed)
        compose.onNodeWithText(text(R.string.delete_file_message)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_delete)).performClick()
        assertEquals(listOf(false, true), removed)
    }

    @Test
    fun choosingWhereToCreateAStoreNeedsALabel() {
        var chosen: String? = null
        compose.setContent { PasejoTheme { CreateFileScreen("", problem = "not created", onChoose = { chosen = it }, onBack = {}) } }
        compose.onNodeWithText("not created").assertIsDisplayed()
        val choose = compose.onNodeWithText(text(R.string.action_choose_location))
        choose.assertIsNotEnabled()
        compose.onNodeWithTag("create-label").performTextInput(" Personal ")
        choose.assertIsEnabled().performScrollTo().performClick()
        assertEquals("Personal", chosen)
    }

    private val phone = RecipientRow("Pixel 9a", "age1qyqszqgpqyqszqgpqyqszqgpqyqszqgpqyab12cd34", device = true, supported = true, removable = false)
    private val laptop = RecipientRow("Laptop", "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIL0ptop", device = false, supported = true, removable = true)

    @Test
    fun theRecipientsMarkThisPhoneAndConfirmARemoval() {
        val removed = mutableListOf<String>()
        val copied = mutableListOf<String>()
        compose.setContent {
            PasejoTheme {
                RecipientsScreen(
                    "Personal", listOf(phone, laptop), Edits.Allowed, saveProblem = null, command = storeAddCommand("Personal.age", "Personal"),
                    onCopy = { copied += it }, onAdd = {}, onRemove = { removed += it.name }, onRetry = {}, onBack = {},
                )
            }
        }
        compose.onNodeWithText(text(R.string.recipients_this_phone)).assertIsDisplayed()
        compose.onNodeWithText(shortKey(phone.publicKey)).assertIsDisplayed()
        compose.onNodeWithTag("remove-Pixel 9a").assertDoesNotExist()
        compose.onNodeWithTag("copy-Pixel 9a").performClick()
        assertEquals(listOf(phone.publicKey), copied)
        compose.onNodeWithTag("remove-Laptop").performClick()
        assertEquals(emptyList<String>(), removed)
        compose.onNodeWithText(text(R.string.remove_recipient_message)).assertIsDisplayed()
        compose.onAllNodesWithText(text(R.string.action_remove)).onLast().performClick()
        assertEquals(listOf("Laptop"), removed)
    }

    @Test
    fun aStoreFileShowsTheCommandForTheComputer() {
        val copied = mutableListOf<String>()
        val command = storeAddCommand("Personal.age", "Personal")
        compose.setContent {
            PasejoTheme {
                RecipientsScreen(
                    "Personal", listOf(phone), Edits.Allowed, saveProblem = null, command = command,
                    onCopy = { copied += it }, onAdd = {}, onRemove = {}, onRetry = {}, onBack = {},
                )
            }
        }
        compose.onNodeWithText(text(R.string.recipients_computer)).assertIsDisplayed()
        compose.onNodeWithTag("store-add").assertTextEquals(command)
        compose.onNodeWithTag("copy-store-add").performScrollTo().performClick()
        assertEquals(listOf(command), copied)
    }

    @Test
    fun aReadOnlyStoreListsItsRecipientsWithoutChanges() {
        val fido = RecipientRow("Fido", "age1fido2-hmac1xyz", device = false, supported = false, removable = false)
        compose.setContent {
            PasejoTheme {
                RecipientsScreen(
                    "Personal", listOf(phone, fido), Edits.ReadOnly("age1fido2-hmac1xyz"), saveProblem = null, command = "pasejo store add --path Personal.age --name Personal",
                    onCopy = {}, onAdd = {}, onRemove = {}, onRetry = {}, onBack = {},
                )
            }
        }
        compose.onNodeWithText(text(R.string.store_read_only, "age1fido2-hmac1xyz")).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.recipients_unsupported)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_add_recipient)).assertDoesNotExist()
        compose.onNodeWithTag("remove-Fido").assertDoesNotExist()
        compose.onNodeWithTag("store-add").assertTextEquals("pasejo store add --path Personal.age --name Personal")
    }

    @Test
    fun theGeneratorStartsFromTheDefaultsAndHandsOnTheChosenOptions() {
        var asked: Triple<String, String, PasswordOptions>? = null
        compose.setContent {
            PasejoTheme {
                EditSecretScreen(
                    "mail", "old\nusername: me", new = false, defaults, saveProblem = null, onSave = { _, _ -> }, onBack = {},
                    onGenerate = { name, value, options -> asked = Triple(name, value, options) },
                )
            }
        }
        compose.onNodeWithText(text(R.string.generate_length, 25)).assertIsDisplayed()
        compose.onNodeWithTag("generate-numbers").performScrollTo().assertIsOn()
        compose.onNodeWithTag("generate-lowercase").performScrollTo().assertIsOn()
        compose.onNodeWithTag("generate-uppercase").performScrollTo().assertIsOn()
        compose.onNodeWithTag("generate-exclude-similar").performScrollTo().assertIsOn()
        compose.onNodeWithTag("generate-spaces").performScrollTo().assertIsOff()
        compose.onNodeWithTag("generate-symbols").performScrollTo().assertIsOff().performClick().assertIsOn()
        compose.onNodeWithTag("generate-numbers").performScrollTo().performClick().assertIsOff()
        compose.onNodeWithTag("generate").performScrollTo().performClick()
        assertEquals(Triple("mail", "old\nusername: me", defaults.copy(symbols = true, numbers = false)), asked)
    }

    @Test
    fun aGeneratedPasswordShowsInTheValueAndARefusalSaysWhy() {
        var value by mutableStateOf("old\nusername: me")
        var problem by mutableStateOf<String?>(null)
        compose.setContent {
            PasejoTheme {
                EditSecretScreen(
                    "mail", value, new = false, defaults, saveProblem = null, onSave = { _, _ -> }, onBack = {},
                    generateProblem = problem,
                )
            }
        }
        value = "generated\nusername: me"
        compose.onNodeWithTag("edit-value").assertTextContains("generated", substring = true)
        problem = text(R.string.password_no_character_kinds)
        compose.onNodeWithText(text(R.string.password_no_character_kinds)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun thisPhoneShowsItsRecipientAndTheCommandToCopy() {
        val copied = mutableListOf<String>()
        val command = recipientCommand("age1phone", "Pixel 9a")
        compose.setContent {
            PasejoTheme { ThisPhoneScreen("age1phone", "Pixel 9a", command, onCopy = { copied += it }, onBack = {}) }
        }
        compose.onNodeWithTag("device-name").assertTextEquals("Pixel 9a")
        compose.onNodeWithText(text(R.string.this_phone_key_purpose)).assertIsDisplayed()
        compose.onNodeWithTag("key-fingerprint").assertTextEquals(KeyFingerprints.short("age1phone"))
        compose.onNodeWithTag("command").assertTextEquals(command)
        compose.onNodeWithTag("key-copy").performScrollTo().performClick()
        compose.onNodeWithTag("copy-command").performScrollTo().performClick()
        assertEquals(listOf("age1phone", command), copied)
        compose.onNodeWithText(text(R.string.this_phone_no_keys)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.this_phone_no_repositories)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun thisPhoneNamesAPostQuantumRecipientPostQuantum() {
        compose.setContent {
            PasejoTheme { ThisPhoneScreen("age1pq1phone", "Pixel 9a", null, onCopy = {}, onBack = {}) }
        }
        compose.onNodeWithTag("key-type").assertDoesNotExist()
        compose.onNodeWithTag("key-expand").performScrollTo().performClick()
        compose.onNodeWithTag("key-type").assertTextEquals(text(R.string.key_type_age_post_quantum))
        compose.onNodeWithText(text(R.string.key_type_age)).assertDoesNotExist()
    }

    @Test
    fun thisPhoneNamesAClassicRecipientX25519() {
        compose.setContent {
            PasejoTheme { ThisPhoneScreen("age1phone", "Pixel 9a", null, onCopy = {}, onBack = {}) }
        }
        compose.onNodeWithTag("key-type").assertDoesNotExist()
        compose.onNodeWithTag("key-expand").performScrollTo().performClick()
        compose.onNodeWithTag("key-type").assertTextEquals(text(R.string.key_type_age))
    }

    @Test
    fun theKeyCardReplacesTheKeyOnlyOnceThePersonConfirmed() {
        var rotations = 0
        compose.setContent {
            PasejoTheme {
                ThisPhoneScreen(
                    "age1phone", "Pixel 9a", null, onCopy = {}, onBack = {},
                    onRotate = { rotations++ }, rotation = text(R.string.keys_rotation_waiting, "Team"),
                )
            }
        }
        compose.onNodeWithText(text(R.string.keys_rotation_waiting, "Team")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("key-rotate").performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.key_rotate_title)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_cancel)).performClick()
        compose.onNodeWithText(text(R.string.key_rotate_title)).assertDoesNotExist()
        assertEquals(0, rotations)
        compose.onNodeWithTag("key-rotate").performScrollTo().performClick()
        compose.onNodeWithTag("key-rotate-confirm").performClick()
        compose.onNodeWithText(text(R.string.key_rotate_title)).assertDoesNotExist()
        assertEquals(1, rotations)
    }

    @Test
    fun aKeyCardWithoutRotationOffersNoReplacement() {
        compose.setContent {
            PasejoTheme { ThisPhoneScreen("age1phone", "Pixel 9a", null, onCopy = {}, onBack = {}) }
        }
        compose.onNodeWithTag("key-card").assertIsDisplayed()
        compose.onNodeWithTag("key-rotate").assertDoesNotExist()
    }

    @Test
    fun thisPhoneOpensTheAccountPageAndSaysWhatSignsInThere() {
        var opened = 0
        var page by mutableStateOf<String?>(null)
        var phonePasskey by mutableStateOf(true)
        compose.setContent {
            PasejoTheme {
                ThisPhoneScreen(
                    "age1phone", "Pixel 9a", null, onCopy = {}, onBack = {},
                    accountPage = page, onAccountPage = { opened++ }, phonePasskeySignsIn = phonePasskey,
                )
            }
        }
        compose.onNodeWithTag("account").assertDoesNotExist()
        page = "https://pasejo.example/auth/account"
        compose.onNodeWithText(text(R.string.account_page_explanation, page!!)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.account_page_phone_passkey)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.account_page_other_passkey)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.account_page_removed)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("account-page").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, opened) }
        phonePasskey = false
        compose.onNodeWithText(text(R.string.account_page_other_passkey)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.account_page_phone_passkey)).assertDoesNotExist()
    }

    @Test
    fun aRefusedPasskeySaysWhyBeforeTheBrowserOpens() {
        var continued = 0
        var back = 0
        compose.setContent { PasejoTheme { BrowserSignInScreen("https://pasejo.example", { continued++ }) { back++ } } }
        compose.onNodeWithText(text(R.string.browser_sign_in_refused, "https://pasejo.example")).assertIsDisplayed()
        compose.onNodeWithTag("browser-sign-in").performScrollTo().performClick()
        compose.onNodeWithContentDescription(text(R.string.action_back)).performClick()
        compose.runOnIdle {
            assertEquals(1, continued)
            assertEquals(1, back)
        }
    }

    @Test
    fun thisPhoneWithoutKeysSaysSoAndOffersNothingToCopy() {
        compose.setContent {
            PasejoTheme { ThisPhoneScreen(null, "Pixel 9a", null, onCopy = {}, onBack = {}) }
        }
        compose.onNodeWithText(text(R.string.this_phone_no_keys)).assertIsDisplayed()
        compose.onNodeWithTag("device-name").assertTextEquals("Pixel 9a")
        compose.onNodeWithTag("key-card").assertDoesNotExist()
        compose.onNodeWithTag("copy-command").assertDoesNotExist()
    }

    @Test
    fun thisPhoneListsItsRepositoriesAndOpensTheirSyncSection() {
        var opened: String? = null
        val row = RepositoryRow("git-1", "Team", KeyFingerprints.short("ssh-ed25519 AAAAdeploy"))
        compose.setContent {
            PasejoTheme {
                ThisPhoneScreen("age1phone", "Pixel 9a", null, onCopy = {}, onBack = {}, repositories = listOf(row), onRepository = { opened = it })
            }
        }
        compose.onNodeWithText(row.fingerprint).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("repository-Team").performClick()
        assertEquals("git-1", opened)
    }

    @Test
    fun thePendingDevicesAreApprovedOnTheirOwnScreenAndRefusedAfterAQuestion() {
        val opened = mutableListOf<String>()
        val refused = mutableListOf<String>()
        val rows = listOf(PendingRow("manual", "Laptop", 0, automatic = false), PendingRow("automatic", "Tablet", 0, automatic = true)) +
            List(3) { PendingRow("more-$it", "Phone $it", 0, automatic = false) }
        compose.setContent {
            PasejoTheme {
                StoresScreen(
                    listOf(StoreRow(store.label, store, file = false)), offline = false, autofill = null,
                    unlockChoices = ManagedConfig().unlockChoices(), unlockSeconds = 300,
                    onChooseUnlock = {}, onOpen = {}, onAutofill = {}, onLock = {},
                    pending = rows, onApprovePending = { opened += it }, onRefusePending = { refused += it },
                )
            }
        }
        compose.onNodeWithTag("approve-manual").performScrollTo().performClick()
        assertEquals(listOf("manual"), opened)
        compose.onNodeWithTag("approve-automatic").assertDoesNotExist()
        compose.onNodeWithTag("refuse-automatic").performScrollTo().performClick()
        assertEquals(emptyList<String>(), refused)
        compose.onNodeWithText(text(R.string.refuse_confirm_title, "Tablet")).assertIsDisplayed()
        compose.onAllNodesWithText(text(R.string.action_not_mine)).onLast().performClick()
        assertEquals(listOf("automatic"), refused)
        compose.onNodeWithTag("pending-more-0").assertExists()
        compose.onNodeWithTag("pending-more-1").assertDoesNotExist()
        compose.onNodeWithTag("pending-more").assertTextEquals(text(R.string.pending_more, 2))
    }

    @Test
    fun anApprovalNeedsTextAndAPhoneWithoutACameraOffersNoScan() {
        var route by mutableStateOf(Route.ApproveDevice("d", "Laptop", 0, "", ApprovalStep.Typing(), canScan = false))
        var approved = 0
        compose.setContent {
            PasejoTheme {
                ApproveDeviceScreen(
                    route, onType = { route = route.copy(typed = it) }, onApprove = { approved++ }, onRefuse = {},
                    onScan = if (route.canScan) ({}) else null, onStopScan = {}, onScanned = { true }, onCameraUnavailable = {}, onBack = {},
                )
            }
        }
        compose.onNodeWithTag("approve-typed").assertIsNotEnabled()
        compose.onNodeWithTag("scan").assertDoesNotExist()
        compose.onNodeWithTag("approval-field").performTextInput("6MG1")
        compose.onNodeWithTag("approve-typed").performScrollTo().assertIsEnabled().performClick()
        assertEquals(1, approved)
        route = route.copy(canScan = true, step = ApprovalStep.Typing("no match"))
        compose.onNodeWithTag("scan").assertExists()
        compose.onNodeWithText("no match").assertExists()
        for (step in listOf(ApprovalStep.Confirming, ApprovalStep.Sending)) {
            route = route.copy(step = step)
            for (tag in listOf("approve-typed", "approval-field", "scan", "refuse")) compose.onNodeWithTag(tag).assertIsNotEnabled()
        }
    }

    @Test
    fun theStoresScreenLeadsToThisPhone() {
        var opened = 0
        compose.setContent {
            PasejoTheme {
                StoresScreen(
                    listOf(StoreRow(store.label, store, file = false)), offline = false, autofill = null,
                    unlockChoices = ManagedConfig().unlockChoices(), unlockSeconds = 300,
                    onChooseUnlock = {}, onOpen = {}, onAutofill = {}, onLock = {}, onThisPhone = { opened++ },
                )
            }
        }
        compose.onNodeWithContentDescription(text(R.string.this_phone_title)).performClick()
        assertEquals(1, opened)
    }

    @Test
    fun theStoresScreenAsksForOneAutofillStepAtATime() {
        var step: AutofillStep? by mutableStateOf(AutofillStep.ChooseService(another = true))
        val taken = mutableListOf<AutofillStep>()
        compose.setContent {
            PasejoTheme {
                StoresScreen(
                    listOf(StoreRow(store.label, store, file = false)), offline = false, autofill = step,
                    unlockChoices = ManagedConfig().unlockChoices(), unlockSeconds = 300,
                    onChooseUnlock = {}, onOpen = {}, onAutofill = { taken += it }, onLock = {},
                )
            }
        }
        compose.onNodeWithText(text(R.string.autofill_another)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_autofill)).performScrollTo().performClick()
        step = AutofillStep.ChromeSettings("com.chrome.beta")
        compose.onNodeWithText(text(R.string.import_chrome_settings)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_chrome_settings)).performScrollTo().performClick()
        assertEquals(listOf(AutofillStep.ChooseService(another = true), AutofillStep.ChromeSettings("com.chrome.beta")), taken)
        step = null
        compose.onNodeWithTag("autofill-step").assertDoesNotExist()
    }

    @Test
    fun thisPhoneSaysWhetherPasejoFillsAndWhereToChangeIt() {
        var status by mutableStateOf(AutofillStatus(ServiceStatus.Missing(another = false), ChromeStatus.Google("com.android.chrome")))
        var chosen = 0
        val chrome = mutableListOf<String>()
        compose.setContent {
            PasejoTheme {
                ThisPhoneScreen(
                    "age1phone", "Pixel 9a", null, onCopy = {}, onBack = {},
                    autofill = status, onChooseService = { chosen++ }, onChromeSettings = { chrome += it },
                )
            }
        }
        compose.onNodeWithText(text(R.string.autofill_missing)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("choose-autofill").performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.import_chrome_settings)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("chrome-settings").performScrollTo().performClick()
        assertEquals(1, chosen)
        assertEquals(listOf("com.android.chrome"), chrome)

        status = AutofillStatus(ServiceStatus.Active, ChromeStatus.Forwards)
        compose.onNodeWithText(text(R.string.import_autofill_set)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.chrome_forwards)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("choose-autofill").assertDoesNotExist()
        compose.onNodeWithTag("chrome-settings").assertDoesNotExist()

        status = AutofillStatus(ServiceStatus.Active, ChromeStatus.Unknown("com.chrome.dev"))
        compose.onNodeWithText(text(R.string.chrome_unknown)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("chrome-settings").performScrollTo().performClick()
        assertEquals(listOf("com.android.chrome", "com.chrome.dev"), chrome)

        status = AutofillStatus(ServiceStatus.Unsupported, ChromeStatus.Google("com.android.chrome"))
        compose.onNodeWithText(text(R.string.autofill_unsupported)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("choose-autofill").assertDoesNotExist()
        compose.onNodeWithTag("chrome-settings").assertDoesNotExist()
    }

    @Test
    fun aRecipientNeedsANameAndAKeyAndShowsWhyTheCoreRefusedIt() {
        var saved: Pair<String, String>? = null
        compose.setContent {
            PasejoTheme {
                AddRecipientScreen("", "", problem = "not a public key", onSave = { name, key -> saved = name to key }, onBack = {})
            }
        }
        compose.onNodeWithText("not a public key").assertIsDisplayed()
        compose.onNodeWithText(text(R.string.add_recipient_key_hint)).assertIsDisplayed()
        val save = compose.onNodeWithText(text(R.string.action_save))
        save.assertIsNotEnabled()
        compose.onNodeWithTag("recipient-name").performTextInput("Laptop")
        save.assertIsNotEnabled()
        compose.onNodeWithTag("recipient-key").performTextInput("age1laptop")
        save.assertIsEnabled().performScrollTo().performClick()
        assertEquals("Laptop" to "age1laptop", saved)
    }

    @Test
    fun aStoreFileOffersItsRecipientsAndAServersStoreDoesNot() {
        var opened = 0
        var edits by mutableStateOf<Edits>(Edits.ReadOnly("age1fido2-hmac1xyz"))
        compose.setContent {
            PasejoTheme { EntriesScreen(store, onOpen = {}, onBack = {}, edits = edits, onRecipients = { opened++ }) }
        }
        compose.onNodeWithContentDescription(text(R.string.action_recipients)).performClick()
        assertEquals(1, opened)
        edits = Edits.None
        compose.onNodeWithContentDescription(text(R.string.action_recipients)).assertDoesNotExist()
    }

    @Test
    fun theSaveScreenShowsTheLoginAndSavesIntoTheChosenStore() {
        val work = StoreView(id = "w", label = "Work", secrets = emptyList(), otp = emptyList(), writable = true)
        var chosen by mutableStateOf("s")
        var saved: String? = null
        compose.setContent {
            PasejoTheme {
                SaveScreen(
                    stores = listOf(store, work),
                    store = chosen,
                    name = "bank.example",
                    username = "me",
                    url = "https://bank.example",
                    problem = null,
                    onChoose = { chosen = it },
                    onSave = { saved = it },
                    onCancel = {},
                )
            }
        }
        compose.onNodeWithText(text(R.string.fill_for_site, "https://bank.example")).assertIsDisplayed()
        compose.onNodeWithTag("save-username", useUnmergedTree = true).assertTextEquals("me")
        compose.onNodeWithText("hunter2").assertDoesNotExist()
        compose.onNodeWithText("Team").assertIsSelected()
        compose.onNodeWithText("Work").performClick()
        assertEquals("w", chosen)
        compose.onNodeWithText("Work").assertIsSelected()
        compose.onNodeWithTag("save-name").performTextClearance()
        compose.onNodeWithTag("save-name").performTextInput("my bank")
        compose.onNodeWithText(text(R.string.action_save)).performScrollTo().performClick()
        assertEquals("my bank", saved)
    }

    @Test
    fun theSaveScreenNamesAnAppAndNeedsAName() {
        compose.setContent {
            PasejoTheme {
                SaveScreen(
                    stores = listOf(store),
                    store = "s",
                    name = "",
                    username = "",
                    url = "androidapp://com.example.mail",
                    problem = null,
                    onChoose = {},
                    onSave = {},
                    onCancel = {},
                )
            }
        }
        compose.onNodeWithText(text(R.string.fill_for_app, "com.example.mail")).assertIsDisplayed()
        compose.onNodeWithTag("save-username", useUnmergedTree = true).assertTextEquals(text(R.string.save_no_username))
        compose.onNodeWithText(text(R.string.action_save)).assertIsNotEnabled()
    }

    @Test
    fun aServersStoreTakesEditsWithoutRecipientsOrARetry() {
        compose.setContent {
            PasejoTheme { EntriesScreen(store, onOpen = {}, onBack = {}, edits = Edits.Commits, saveProblem = "refused") }
        }
        compose.onNodeWithContentDescription(text(R.string.action_add_secret)).assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.action_recipients)).assertDoesNotExist()
        compose.onNodeWithText("refused").assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_retry)).assertDoesNotExist()
    }

    @Test
    fun aServersStoreSaysWhyItTakesNoEdits() {
        var edits by mutableStateOf<Edits>(Edits.NoGrant)
        compose.setContent {
            PasejoTheme {
                EntryScreen(
                    "mail", secret = true, otp = false, allowCopy = false, value = Shown.Hidden, code = Shown.Hidden,
                    onReveal = {}, onCopyPassword = {}, onShowCode = {}, onCopyCode = {}, onBack = {},
                    edits = edits,
                )
            }
        }
        compose.onNodeWithText(text(R.string.write_read_only)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_edit)).assertDoesNotExist()
        edits = Edits.Offline
        compose.onNodeWithText(text(R.string.write_offline)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_rename)).assertDoesNotExist()
        edits = Edits.Outdated("2027.1.4")
        compose.onNodeWithText(text(R.string.write_outdated, "2027.1.4")).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_remove)).assertDoesNotExist()
    }

    @Test
    fun renamingALoginWithAOneTimePasswordSaysThatTheCodeStays() {
        var otp by mutableStateOf(true)
        compose.setContent {
            PasejoTheme {
                EntryScreen(
                    "mail", secret = true, otp = otp, allowCopy = false, value = Shown.Hidden, code = Shown.Hidden,
                    onReveal = {}, onCopyPassword = {}, onShowCode = {}, onCopyCode = {}, onBack = {},
                    edits = Edits.Commits,
                )
            }
        }
        compose.onNodeWithText(text(R.string.action_rename)).performScrollTo().performClick()
        compose.onNodeWithTag("rename-otp-stays", useUnmergedTree = true).assertTextEquals(text(R.string.rename_otp_stays, "mail"))
        compose.onNodeWithText(text(android.R.string.cancel)).performClick()
        otp = false
        compose.onNodeWithText(text(R.string.action_rename)).performScrollTo().performClick()
        compose.onNodeWithTag("rename-name").assertIsDisplayed()
        compose.onNodeWithTag("rename-otp-stays", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun theSaveScreenNamesTheCertificatesAnAppIsSignedWith() {
        val certificate = "14:6D:E9:83:C5:73:06:50:D8:EE:B9:95:2F:34:FC:64:16:A0:83:42:E6:1D:BE:A8:8A:04:96:B2:3F:CF:44:E5"
        compose.setContent {
            PasejoTheme {
                SaveScreen(
                    stores = listOf(store),
                    store = "s",
                    name = "com.example.mail",
                    username = "me",
                    url = "androidapp://com.example.mail",
                    problem = null,
                    onChoose = {},
                    onSave = {},
                    onCancel = {},
                    certificates = listOf(certificate),
                )
            }
        }
        compose.onNodeWithText(text(R.string.fill_for_app, "com.example.mail")).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.save_certificate)).assertIsDisplayed()
        compose.onNodeWithTag("save-certificate", useUnmergedTree = true).assertTextEquals(certificate)
    }
    private val organization = Organization(
        name = "Acme",
        members = listOf(
            OrgMember("user-alice", "Alice", "alice@example.com", OrgRole.ADMIN, machine = false, you = true, devices = listOf("Pixel"), teams = listOf("Ops"), spiffeId = null),
            OrgMember("user-bob", "bob@example.com", "bob@example.com", OrgRole.MEMBER, machine = false, you = false, devices = emptyList(), teams = emptyList(), spiffeId = null),
        ),
        devices = listOf(
            OrgDevice("device-1", "Pixel", "Alice", "AAAA BBBB", postQuantum = true, paper = false, thisPhone = true, user = "user-alice"),
            OrgDevice("device-2", "device-2", "bob@example.com", "CCCC DDDD", postQuantum = false, paper = true, thisPhone = false, user = "user-bob"),
        ),
        pending = listOf(OrgPending("device-3", "Laptop", "bob@example.com", "EEEE FFFF", 700, thisPhone = false)),
        trustDomains = emptyList(),
        workloads = emptyList(),
        teams = listOf(OrgTeam("team-ops", "Ops", listOf("Alice"), you = true, memberIds = listOf("user-alice"))),
        stores = listOf(
            OrgStore(
                "s1",
                "Team",
                open = true,
                grants = listOf(
                    OrgGrant("team-ops", "Ops", team = true, role = StoreRoleKind.READER, expires = null, expired = false, you = true),
                    OrgGrant("user-bob", "bob@example.com", team = false, role = StoreRoleKind.WRITER, expires = 500, expired = true, you = false),
                ),
            ),
            OrgStore("s2", "s2", open = false, grants = emptyList()),
        ),
        settings = OrgSettings(DeviceApproval.MANUAL, twoAdmin = false, autoJoin = false, offlineReads = true, pqWrappings = false),
        role = OrgRole.ADMIN,
        recovery = false,
        classicRecovery = false,
        signingAdmins = setOf("user-alice"),
        waitingProposals = 0,
    )

    @Test
    fun onlyAnAdminSeesTheAdministration() {
        val opened = mutableListOf<AdminSection>()
        var shown by mutableStateOf(organization)
        var loading by mutableStateOf(false)
        compose.setContent {
            PasejoTheme {
                OrganizationScreen(shown, loading, problem = null, onRefresh = {}, onSettings = {}, onBack = {}, onAdmin = { opened += it })
            }
        }
        for (tag in listOf("org-admin-invitations", "org-admin-scim", "org-admin-webhook")) compose.onNodeWithTag(tag).performScrollTo().performClick()
        assertEquals(AdminSection.entries.toList(), opened)
        loading = true
        compose.onNodeWithTag("org-admin-scim").assertIsNotEnabled()
        loading = false
        shown = organization.copy(role = OrgRole.MEMBER)
        compose.onNodeWithTag("org-admin-invitations").assertDoesNotExist()
    }

    private fun invitation(id: String, state: InvitationState) = InvitationRow(id, state, "Alice", 1, 2, if (state == InvitationState.USED) "Bob" else null, null)

    @Test
    fun invitationsAreCreatedAndOnlyOpenOnesRevoked() {
        val asked = mutableListOf<AdminAction>()
        var confirmed = 0
        var dismissed = 0
        var route by mutableStateOf(Route.Invitations(listOf(invitation("one", InvitationState.OPEN), invitation("two", InvitationState.USED)), loading = false, lost = LostSecret(SecretKind.INVITATION, "one")))
        compose.setContent { PasejoTheme { InvitationsScreen(route, AdminCalls(onAsk = { asked += it }, onConfirm = { confirmed++ }, onDismissLost = { dismissed++ })) } }
        compose.onNodeWithText(text(R.string.lost_invitation, "one")).assertExists()
        compose.onNodeWithTag("admin-lost-ok").performClick()
        compose.onNodeWithTag("admin-create").performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.invitation_used_by, "Bob")).assertExists()
        compose.onNodeWithTag("invitation-revoke-two").assertDoesNotExist()
        compose.onNodeWithTag("invitation-revoke-one").performScrollTo().performClick()
        assertEquals(listOf(AdminAction.CreateInvitation, AdminAction.RevokeInvitation("one")), asked)
        route = route.copy(confirm = AdminAction.RevokeInvitation("one"))
        compose.onNodeWithText(text(R.string.invitation_revoke_confirm)).assertIsDisplayed()
        compose.onNodeWithTag("confirm-ok").performClick()
        compose.runOnIdle { assertEquals(1 to 1, confirmed to dismissed) }
        route = route.copy(confirm = null, loading = true)
        compose.onNodeWithTag("admin-create").assertIsNotEnabled()
        compose.onNodeWithTag("admin-refresh").assertIsNotEnabled()
    }

    @Test
    fun scimTokensAreListedAndRevoked() {
        val asked = mutableListOf<AdminAction>()
        var route by mutableStateOf(Route.ScimTokens(listOf(ScimTokenView("token-1", 1u)), loading = false))
        compose.setContent { PasejoTheme { ScimTokensScreen(route, AdminCalls(onAsk = { asked += it })) } }
        compose.onNodeWithTag("scim-token-1").assertExists()
        compose.onNodeWithTag("scim-revoke-token-1").performScrollTo().performClick()
        assertEquals(listOf<AdminAction>(AdminAction.RevokeScimToken("token-1")), asked)
        route = route.copy(rows = emptyList())
        compose.onNodeWithText(text(R.string.scim_none)).assertExists()
    }

    @Test
    fun theWebhookFormOffersWhatFits() {
        val asked = mutableListOf<AdminAction>()
        var route by mutableStateOf(Route.Webhook(AdminContent.Webhook(null), loading = false))
        compose.setContent { PasejoTheme { WebhookScreen(route, AdminCalls(onAsk = { asked += it })) } }
        compose.onNodeWithTag("webhook-rotate").assertDoesNotExist()
        compose.onNodeWithTag("webhook-set").assertIsNotEnabled()
        compose.onNodeWithTag("webhook-url").performTextInput("https://example.com/hook")
        compose.onNodeWithTag("webhook-set").performScrollTo().performClick()
        // A refusal leaves what was typed in the form.
        route = route.copy(message = AdminMessage("refused", Tone.ERROR))
        compose.onNodeWithText("refused").assertExists()
        compose.onNodeWithTag("webhook-url").assertTextContains("https://example.com/hook")
        route = Route.Webhook(AdminContent.Webhook(WebhookView("https://example.com/hook", 1u, 1u)), loading = false)
        compose.onNodeWithTag("webhook-set").assertIsNotEnabled()
        compose.onNodeWithTag("webhook-rotate").performScrollTo().performClick()
        compose.onNodeWithTag("webhook-remove").performScrollTo().performClick()
        assertEquals(listOf(AdminAction.SetWebhook("https://example.com/hook"), AdminAction.RotateWebhook, AdminAction.RemoveWebhook), asked)
    }

    @Test
    fun aSecretShownOnceIsCopiedSharedAndKeptOnlyAsAllowed() {
        val calls = mutableListOf<String>()
        var route by mutableStateOf(Route.Revealed(SecretKind.INVITATION, "the-token", "one", 1, "the text", copyAllowed = true))
        compose.setContent {
            PasejoTheme { RevealedScreen(route, onCopy = { calls += "copy" }, onShare = { calls += "share" }, onKept = { calls += "kept" }, onBack = {}) }
        }
        compose.onNodeWithTag("revealed-value").assertTextEquals("the-token")
        for (tag in listOf("revealed-copy", "revealed-share", "revealed-kept")) compose.onNodeWithTag(tag).performScrollTo().performClick()
        assertEquals(listOf("copy", "share", "kept"), calls)
        route = route.copy(kind = SecretKind.SCIM_TOKEN, share = null)
        compose.onNodeWithTag("revealed-share").assertDoesNotExist()
        route = route.copy(copyAllowed = false)
        compose.onNodeWithTag("revealed-copy").assertDoesNotExist()
        compose.onNodeWithTag("revealed-no-copy").assertExists()
    }

    /** How many items the selection menu of the system shows within `millis`. */
    private fun selectionMenu(millis: Long): Int {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val item = By.res("android", "floating_toolbar_menu_item_text")
        device.wait(Until.hasObject(item), millis)
        return device.findObjects(item).size
    }

    @Test
    fun aSecretShownOnceOpensNoSelectionMenu() {
        var selectable by mutableStateOf(false)
        var route by mutableStateOf(Route.Revealed(SecretKind.SCIM_TOKEN, "pasejoscimsecret", "one", null, null, copyAllowed = true))
        compose.setContent {
            PasejoTheme {
                if (selectable) {
                    SelectionContainer { Text("selectable", Modifier.testTag("control")) }
                } else {
                    RevealedScreen(route, onCopy = {}, onShare = {}, onKept = {}, onBack = {})
                }
            }
        }
        for (allowed in listOf(true, false)) {
            route = route.copy(copyAllowed = allowed)
            compose.waitForIdle()
            compose.onNodeWithTag("revealed-value").performTouchInput { longClick() }
            compose.waitForIdle()
            assertEquals("copyAllowed = $allowed", 0, selectionMenu(2_000))
        }
        // Selectable text opens the menu, so its absence above means something. It comes last, since the menu outlives the text.
        selectable = true
        compose.waitForIdle()
        compose.onNodeWithTag("control").performTouchInput { longClick() }
        compose.waitForIdle()
        assertTrue("selectable text opened no menu", selectionMenu(5_000) > 0)
    }

    private val recorded = OrgChangeReport(ChangeReview(OrgChange.CreateTeam("Dev"), team = "Dev"), ChangeResult.Recorded(FollowUp()))

    /** The organization screen of an admin, whose confirmed changes land in `changed`. */
    private fun adminScreen(org: Organization, changed: MutableList<OrgChange>, onTeam: (String) -> Unit = {}) = compose.setContent {
        PasejoTheme {
            OrganizationScreen(
                org, loading = false, problem = null, onRefresh = {}, onSettings = {}, onBack = {}, controls = true,
                onReview = { reviewOf(org, it, 600) }, onChange = { changed += it.change }, onTeam = onTeam,
            )
        }
    }

    @Test
    fun anAdminChangesAMemberAfterReadingWhatItDoes() {
        val changed = mutableListOf<OrgChange>()
        adminScreen(organization, changed)
        compose.onNodeWithTag("org-member-user-bob").performScrollTo().performClick()
        compose.onNodeWithTag("org-role-member").assertDoesNotExist()
        compose.onNodeWithTag("org-role-auditor").performClick()
        compose.onNodeWithText(text(R.string.change_names_gained)).assertExists()
        compose.onNodeWithTag("org-confirm").assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(listOf<OrgChange>(OrgChange.SetRole("user-bob", RoleChoice.AUDITOR)), changed)
        compose.onNodeWithTag("org-review").assertDoesNotExist()
    }

    @Test
    fun anAdminRemovesAnotherMember() {
        val changed = mutableListOf<OrgChange>()
        adminScreen(organization, changed)
        compose.onNodeWithTag("org-member-user-bob").performScrollTo().performClick()
        compose.onNodeWithTag("org-remove").performScrollTo().performClick()
        compose.onNodeWithTag("org-confirm").assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(listOf<OrgChange>(OrgChange.SetRole("user-bob", RoleChoice.REMOVE)), changed)
    }

    @Test
    fun aMemberSeesNoControls() {
        compose.setContent {
            PasejoTheme { OrganizationScreen(organization, loading = false, problem = null, onRefresh = {}, onSettings = {}, onBack = {}) }
        }
        compose.onNodeWithTag("team-new").assertDoesNotExist()
        compose.onNodeWithContentDescription(text(R.string.change_member)).assertDoesNotExist()
        compose.onNodeWithTag("org-member-user-bob").assertHasNoClickAction()
        compose.onNodeWithTag("org-team-team-ops").assertHasNoClickAction()
    }

    @Test
    fun theOwnRowOffersNoRemovalAndNothingWithoutAnotherAdmin() {
        var org by mutableStateOf(organization.copy(signingAdmins = setOf("user-alice", "user-bob")))
        compose.setContent {
            PasejoTheme { OrganizationScreen(org, loading = false, problem = null, onRefresh = {}, onSettings = {}, onBack = {}, controls = true) }
        }
        compose.onNodeWithTag("org-member-user-alice").performScrollTo().performClick()
        compose.onNodeWithTag("org-role-member").assertExists()
        compose.onNodeWithTag("org-remove").assertDoesNotExist()
        org = organization
        compose.waitForIdle()
        compose.onNodeWithTag("org-role-member").assertDoesNotExist()
    }

    @Test
    fun aChangeNobodyCanCoSignCannotBeConfirmed() {
        val changed = mutableListOf<OrgChange>()
        adminScreen(organization.copy(settings = organization.settings.copy(twoAdmin = true)), changed)
        compose.onNodeWithTag("org-member-user-bob").performScrollTo().performClick()
        compose.onNodeWithTag("org-role-admin").performClick()
        compose.onNodeWithText(text(R.string.change_cosign_nobody)).assertExists()
        compose.onNodeWithTag("org-confirm").assertIsNotEnabled()
        assertEquals(emptyList<OrgChange>(), changed)
    }

    @Test
    fun aLongReviewScrollsAndKeepsItsButtons() {
        val stores = (1..60).map { StoreAccess("s$it", "Store $it", StoreRoleKind.READER) }
        val review = ChangeReview(OrgChange.DeleteTeam("team-ops"), team = "Ops", access = stores)
        compose.setContent { PasejoTheme { ReviewDialog(review, organization, onChange = {}, onDismiss = {}) } }
        compose.onNodeWithTag("org-confirm").assertIsDisplayed()
        compose.onNodeWithText(text(R.string.change_delete_directory)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("org-confirm").assertIsDisplayed()
    }

    @Test
    fun aNewTeamNeedsAnAllowedName() {
        val changed = mutableListOf<OrgChange>()
        adminScreen(organization, changed)
        compose.onNodeWithTag("team-new").performScrollTo().performClick()
        compose.onNodeWithTag("team-create").assertIsNotEnabled()
        compose.onNodeWithTag("team-name").performTextInput("ops")
        compose.onNodeWithText(text(R.string.team_name_taken)).assertExists()
        compose.onNodeWithTag("team-create").assertIsNotEnabled()
        compose.onNodeWithTag("team-name").performTextClearance()
        compose.onNodeWithTag("team-name").performTextInput(" Dev ")
        compose.onNodeWithTag("team-create").assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(listOf<OrgChange>(OrgChange.CreateTeam("Dev")), changed)
    }

    @Test
    fun aTeamOpensAndItsMembersAreTakenOutAndAdded() {
        var opened = ""
        val changed = mutableListOf<OrgChange>()
        var team by mutableStateOf(false)
        val route = Route.OrgTeam(
            organization, organization.teams.single(), organization.candidatesFor(organization.teams.single()),
            loading = false, problem = null, controls = true, report = recorded,
        )
        compose.setContent {
            PasejoTheme {
                if (team) {
                    OrgTeamScreen(route, onReview = { reviewOf(organization, it, 600) }, onChange = { changed += it.change }, onRefresh = {}, onDismissReport = {}, onBack = {})
                } else {
                    OrganizationScreen(organization, loading = false, problem = null, onRefresh = {}, onSettings = {}, onBack = {}, controls = true, onTeam = { opened = it })
                }
            }
        }
        compose.onNodeWithTag("org-team-team-ops").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("team-ops", opened)
        team = true
        compose.onNodeWithTag("org-report").assertExists()
        compose.onNodeWithTag("team-take-out-user-alice").performScrollTo().performClick()
        compose.onNodeWithTag("org-confirm").performClick()
        compose.onNodeWithTag("team-add").performScrollTo().performClick()
        compose.onNodeWithTag("team-candidate-user-bob").performClick()
        compose.onNodeWithTag("org-confirm").performClick()
        compose.onNodeWithTag("team-delete").performScrollTo().performClick()
        compose.onNodeWithTag("org-confirm").performClick()
        compose.waitForIdle()
        assertEquals(
            listOf(OrgChange.SetTeamMember("team-ops", "user-alice", false), OrgChange.SetTeamMember("team-ops", "user-bob", true), OrgChange.DeleteTeam("team-ops")),
            changed,
        )
    }

    @Test
    fun theReportStaysUntilItIsPutAwayAndAnOpenOneCannotBe() {
        var report by mutableStateOf<OrgChangeReport?>(recorded)
        var stores by mutableStateOf(false)
        compose.setContent {
            PasejoTheme {
                if (stores) {
                    StoresScreen(
                        emptyList(), offline = false, autofill = null,
                        unlockChoices = ManagedConfig().unlockChoices(), unlockSeconds = 300,
                        onChooseUnlock = {}, onOpen = {}, onAutofill = {}, onLock = {},
                        report = report, onDismissReport = { report = null },
                    )
                } else {
                    OrganizationScreen(organization, loading = false, problem = null, onRefresh = {}, onSettings = {}, onBack = {}, report = report, onDismissReport = { report = null })
                }
            }
        }
        compose.onNodeWithText(text(R.string.change_recorded)).assertExists()
        stores = true
        compose.onNodeWithText(text(R.string.change_recorded)).assertExists()
        compose.onNodeWithTag("org-report-dismiss").performScrollTo().performClick()
        compose.onNodeWithTag("org-report").assertDoesNotExist()
        report = recorded.copy(result = ChangeResult.Unknown)
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.change_unknown)).assertExists()
        compose.onNodeWithTag("org-report-dismiss").assertDoesNotExist()
    }

    @Test
    fun theOrganizationShowsEverySectionAndMarksThisPhoneItsUserAndExpiredGrants() {
        compose.setContent {
            PasejoTheme { OrganizationScreen(organization, loading = false, problem = null, onRefresh = {}, onSettings = {}, onBack = {}) }
        }
        compose.onNodeWithText("Acme").assertIsDisplayed()
        listOf(
            "org-member-user-alice", "org-member-user-bob", "org-device-device-1", "org-device-device-2", "org-pending-device-3",
            "org-team-team-ops", "org-store-s1", "org-store-s2", "org-grant-s1-team-ops", "org-grant-s1-user-bob",
        ).forEach { compose.onNodeWithTag(it).assertExists() }
        // Alice's member row, the Ops team and the Ops grant
        compose.onAllNodesWithTag("org-you", useUnmergedTree = true).assertCountEquals(3)
        compose.onAllNodesWithTag("org-this-phone", useUnmergedTree = true).assertCountEquals(1)
        compose.onNode(hasTestTag("org-this-phone") and hasAnyAncestor(hasTestTag("org-device-device-1")), useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("org-expired", useUnmergedTree = true).assertTextContains(text(R.string.organization_grant_expired, dateTime(500)))
        compose.onNodeWithText(text(R.string.organization_pending_note)).assertExists()
        compose.onNodeWithText(text(R.string.organization_store_unopened), useUnmergedTree = true).assertExists()
        listOf(R.string.organization_trust_domains, R.string.organization_workloads).forEach {
            compose.onNodeWithText(text(it), substring = true).assertDoesNotExist()
        }
        compose.onNodeWithTag("organization-refresh").assertIsEnabled()
    }

    @Test
    fun trustedDomainsAndMachineIdentitiesAreShownInFull() {
        val id = "spiffe://example.org/" + List(40) { "segment$it" }.joinToString("/")
        val digests = listOf("a", "b", "c").map { it.repeat(64) }
        val bob = OrgWorkload(
            "user-bob",
            "bob@example.com",
            machine = true,
            spiffeId = id,
            devices = listOf(
                OrgWorkloadDevice(digests[0], "Runner", ListedDevice.ACTIVE),
                OrgWorkloadDevice(digests[1], "Laptop", ListedDevice.WAITING),
                OrgWorkloadDevice(digests[2], null, ListedDevice.NOT_ACTIVE),
            ),
        )
        val org = organization.copy(
            members = organization.members.map { if (it.user == "user-bob") it.copy(spiffeId = id) else it },
            trustDomains = listOf("example.org"),
            workloads = listOf(bob, OrgWorkload("user-carol", "Carol", machine = false, spiffeId = null, devices = emptyList())),
        )
        compose.setContent {
            PasejoTheme { OrganizationScreen(org, loading = false, problem = null, onRefresh = {}, onSettings = {}, onBack = {}) }
        }
        compose.onNodeWithTag("org-trust-domain-example.org").assertTextContains("example.org")
        compose.onNodeWithTag("org-member-spiffe-user-bob", useUnmergedTree = true).assertTextEquals(text(R.string.organization_spiffe_id, id))
        compose.onNodeWithTag("org-member-spiffe-user-alice", useUnmergedTree = true).assertDoesNotExist()
        val machine = compose.onNodeWithTag("org-workload-user-bob")
        listOf(
            id, "bob@example.com", text(R.string.organization_machine), digests[0], "Runner", digests[1],
            "Laptop · " + text(R.string.organization_listed_waiting), digests[2], text(R.string.organization_listed_inactive),
        ).forEach { machine.assertTextContains(it) }
        compose.onNodeWithTag("org-workload-user-carol")
            .assertTextContains(text(R.string.organization_no_spiffe_id))
            .assertTextContains("Carol")
        compose.onNode(hasText(text(R.string.organization_machine)) and hasAnyAncestor(hasTestTag("org-workload-user-carol")), useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun theOrganizationLeadsToItsSettingsOnceItIsRead() {
        var opened = 0
        var loading by mutableStateOf(true)
        compose.setContent {
            PasejoTheme { OrganizationScreen(organization, loading, problem = null, onRefresh = {}, onSettings = { opened++ }, onBack = {}) }
        }
        compose.onNodeWithTag("organization-settings").assertIsNotEnabled()
        loading = false
        compose.onNodeWithTag("organization-settings").performClick()
        compose.waitUntil(5_000) { opened == 1 }
    }

    private val policy = PolicyView(300u, true, 20u, false, true, false, "any", null, false, listOf("new_key"))

    private fun settingsRoute(org: Organization, waiting: WaitingChanges? = null, outcome: SettingsOutcome? = null) = Route.OrganizationSettings(
        org = org,
        waiting = waiting,
        draft = SettingsDraft(),
        policies = policiesOf(policy, ManagedConfig(offlineReads = false), org.settings.offlineReads),
        loading = false,
        problem = null,
        outcome = outcome,
    )

    @Test
    fun anAdminChangesTheSettingsAndReviewsOnlyAChange() {
        var route by mutableStateOf(settingsRoute(organization))
        var reviews = 0
        compose.setContent {
            PasejoTheme {
                OrganizationSettingsScreen(route, onEdit = { route = route.copy(draft = it) }, onReview = { reviews++ }, onRefresh = {}, onBack = {})
            }
        }
        compose.onNodeWithTag("settings-review").assertIsNotEnabled()
        compose.onNodeWithTag("setting-approval-manual").assertIsSelected()
        compose.onNodeWithTag("setting-offline-reads").assertIsOn()
        compose.onNodeWithTag("setting-auto-join").assertIsOff().performScrollTo().performClick()
        compose.waitUntil(5_000) { route.draft == SettingsDraft(autoJoin = true) }
        compose.onNodeWithTag("setting-auto-join").assertIsOn()
        compose.onNodeWithTag("settings-review").assertIsEnabled().performScrollTo().performClick()
        compose.waitUntil(5_000) { reviews == 1 }
        compose.onNodeWithTag("setting-auto-join").performScrollTo().performClick()
        compose.waitUntil(5_000) { route.draft == SettingsDraft(autoJoin = false) }
        compose.onNodeWithTag("settings-review").assertIsNotEnabled()
        compose.onNodeWithTag("setting-approval-automatic").performScrollTo().performClick()
        compose.waitUntil(5_000) { route.draft.deviceApproval == DeviceApproval.AUTOMATIC }
        compose.onNodeWithTag("setting-approval-automatic").assertIsSelected()
        compose.onNodeWithText(text(R.string.settings_admins_only)).assertDoesNotExist()
    }

    @Test
    fun aMemberReadsTheSettingsWithoutControls() {
        compose.setContent {
            PasejoTheme { OrganizationSettingsScreen(settingsRoute(organization.copy(role = OrgRole.MEMBER)), onEdit = {}, onReview = {}, onRefresh = {}, onBack = {}) }
        }
        compose.onNodeWithText(text(R.string.settings_admins_only)).assertIsDisplayed()
        listOf("device-approval", "two-admin", "auto-join", "offline-reads", "pq-wrappings").forEach { compose.onNodeWithTag("setting-value-$it").assertExists() }
        listOf("settings-review", "setting-approval-manual", "setting-approval-automatic", "setting-two-admin", "setting-auto-join", "setting-offline-reads", "setting-pq-wrappings")
            .forEach { compose.onNodeWithTag(it).assertDoesNotExist() }
    }

    @Test
    fun offlineReadsShowAsTheOrganizationSetsThemAndAsTheyApplyHere() {
        compose.setContent {
            PasejoTheme { OrganizationSettingsScreen(settingsRoute(organization.copy(role = OrgRole.MEMBER)), onEdit = {}, onReview = {}, onRefresh = {}, onBack = {}) }
        }
        compose.onNodeWithTag("setting-value-offline-reads").performScrollTo().assertTextContains(text(R.string.settings_on))
        compose.onNodeWithTag("policy-offline_reads").performScrollTo()
            .assertTextContains(text(R.string.policy_not_allowed))
            .assertTextContains(text(R.string.policy_stricter))
            .assertTextContains(text(R.string.policy_managed, text(R.string.policy_not_allowed)))
        compose.onNodeWithTag("policy-unlock_max_seconds").assertTextContains(text(R.string.policy_at_most, 300))
        compose.onNodeWithText(text(R.string.policy_unsupported, "new_key")).assertExists()
    }

    @Test
    fun theSettingsNameTheWaitingChangeAndTheOutcome() {
        var waiting by mutableStateOf(WaitingChanges(WaitingChange("Alice", 500), total = 1))
        compose.setContent {
            PasejoTheme {
                val route = settingsRoute(organization, waiting, SettingsOutcome("recorded", Tone.INFO))
                OrganizationSettingsScreen(route, onEdit = {}, onReview = {}, onRefresh = {}, onBack = {})
            }
        }
        compose.onNodeWithText("recorded").assertIsDisplayed()
        compose.onNodeWithText(text(R.string.settings_waiting, "Alice", dateTime(500))).assertExists()
        waiting = WaitingChanges(unknown = true)
        compose.onNodeWithText(text(R.string.settings_waiting_unknown)).assertExists()
    }

    @Test
    fun aReviewNamesTheValuesAndTheWarningsAndConfirms() {
        val change = SettingsChange(autoJoin = true, deviceApproval = DeviceApproval.AUTOMATIC)
        var sending by mutableStateOf(false)
        var confirmed = 0
        val review = SettingsReview(
            organization.settings,
            change,
            listOf(SettingsNotice.AutomaticApproval, SettingsNotice.OfflineReads, SettingsNotice.ClassicDevices(2u)),
            WaitingChanges(WaitingChange("Alice", 500), total = 1),
            signingAdmins = 1,
            classicRecovery = false,
        )
        compose.setContent { PasejoTheme { SettingsReviewScreen(review, sending, onConfirm = { confirmed++ }, onBack = {}) } }
        listOf(
            text(R.string.settings_from_to, text(R.string.settings_off), text(R.string.settings_on)),
            text(R.string.settings_from_to, text(R.string.approval_manual), text(R.string.approval_automatic)),
            text(R.string.settings_warn_automatic),
            text(R.string.settings_warn_offline),
            text(R.string.settings_warn_classic, 2),
            text(R.string.settings_one_takes_effect),
            text(R.string.settings_lapses_waiting),
        ).forEach { compose.onNodeWithText(it, useUnmergedTree = true).assertExists() }
        compose.onNodeWithText(text(R.string.settings_needs_second_admin)).assertDoesNotExist()
        compose.onNodeWithTag("settings-confirm").performScrollTo().performClick()
        compose.waitUntil(5_000) { confirmed == 1 }
        sending = true
        compose.onNodeWithTag("settings-confirm").assertIsNotEnabled()
    }

    @Test
    fun postQuantumKeysOnlyCannotBeConfirmedBesideAClassicRecoveryRecipient() {
        val review = SettingsReview(
            organization.settings,
            SettingsChange(pqWrappings = true, twoAdmin = true),
            emptyList(),
            WaitingChanges(),
            signingAdmins = 1,
            classicRecovery = true,
        )
        compose.setContent { PasejoTheme { SettingsReviewScreen(review, sending = false, onConfirm = {}, onBack = {}) } }
        compose.onNodeWithTag("settings-confirm").assertIsNotEnabled()
        listOf(R.string.settings_classic_recovery, R.string.settings_needs_second_admin, R.string.settings_nobody_to_cosign)
            .forEach { compose.onNodeWithText(text(it)).assertExists() }
    }

    @Test
    fun withoutWaitingDevicesTheOrganizationOmitsTheirSection() {
        compose.setContent {
            PasejoTheme { OrganizationScreen(organization.copy(pending = emptyList()), loading = false, problem = null, onRefresh = {}, onSettings = {}, onBack = {}) }
        }
        compose.onNodeWithText(text(R.string.organization_pending_note)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.organization_count, text(R.string.organization_pending), 0)).assertDoesNotExist()
    }

    @Test
    fun theOrganizationLoadsAndShowsAProblemAboveTheOldContent() {
        var org: Organization? by mutableStateOf(null)
        var problem: String? by mutableStateOf(null)
        var loading by mutableStateOf(true)
        var refreshed = 0
        compose.setContent {
            PasejoTheme { OrganizationScreen(org, loading, problem, onRefresh = { refreshed++ }, onSettings = {}, onBack = {}) }
        }
        compose.onNodeWithText(text(R.string.organization_reading)).assertIsDisplayed()
        compose.onNodeWithTag("organization-refresh").assertIsNotEnabled()
        org = organization
        problem = "offline"
        loading = false
        compose.onNodeWithText(text(R.string.organization_reading)).assertDoesNotExist()
        compose.onNodeWithText("offline").assertIsDisplayed()
        compose.onNodeWithTag("org-member-user-alice").assertExists()
        val problemBottom = compose.onNodeWithText("offline").getUnclippedBoundsInRoot().bottom
        val contentTop = compose.onNodeWithTag("org-member-user-alice").getUnclippedBoundsInRoot().top
        assertTrue("the problem ends at $problemBottom, the content starts at $contentTop", problemBottom <= contentTop)
        compose.onNodeWithTag("organization-refresh").assertIsEnabled()
        compose.onNodeWithTag("organization-retry").performClick()
        compose.waitUntil(5_000) { refreshed == 1 }
        loading = true
        compose.onNodeWithTag("org-member-user-alice").assertExists()
        compose.onNodeWithTag("organization-refresh").assertIsNotEnabled().performClick()
        compose.onNodeWithTag("organization-retry").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(1, refreshed) }
    }

    @Test
    fun theStoresScreenOffersTheOrganizationOnlyWithItsCallback() {
        var opened = 0
        var offered by mutableStateOf(false)
        compose.setContent {
            PasejoTheme {
                StoresScreen(
                    emptyList(), offline = false, autofill = null,
                    unlockChoices = ManagedConfig().unlockChoices(), unlockSeconds = 300,
                    onChooseUnlock = {}, onOpen = {}, onAutofill = {}, onLock = {},
                    onOrganization = if (offered) ({ opened++ }) else null,
                )
            }
        }
        compose.onNodeWithTag("organization").assertDoesNotExist()
        offered = true
        compose.onNodeWithTag("organization").performClick()
        compose.waitUntil(5_000) { opened == 1 }
    }
}
