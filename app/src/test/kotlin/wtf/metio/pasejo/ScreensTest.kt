// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Test
import wtf.metio.pasejo.core.FileRefusal
import wtf.metio.pasejo.core.FillMatch
import wtf.metio.pasejo.core.StoreView

class ScreensTest {
    private val store = StoreView(
        id = "s",
        label = "Team",
        secrets = listOf("mail/work", "bank", "Mail/home"),
        otp = listOf("bank", "github"),
        writable = true,
    )

    private fun match(username: String, store: String) =
        FillMatch(store = "s", storeLabel = store, name = "n", username = username, url = null, exact = true, confirm = false, score = 1.0)

    @Test
    fun anEntryThatIsBothSecretAndCodeIsListedOnce() =
        assertEquals(listOf("Mail/home", "bank", "github", "mail/work"), entryNames(store, ""))

    @Test
    fun theFilterIgnoresCaseAndSurroundingSpaces() =
        assertEquals(listOf("Mail/home", "mail/work"), entryNames(store, "  MAIL "))

    @Test
    fun aFilterWithoutMatchesListsNothing() = assertEquals(emptyList<String>(), entryNames(store, "nothing"))

    @Test
    fun theApproveCommandQuotesTheFingerprintAndNamesTheOrganization() = assertEquals(
        "pasejo org approve 0f0f --fingerprint '0123abcd 4567ef01' --org a1b2",
        approveCommand("0f0f", "0123abcd 4567ef01", "a1b2"),
    )

    @Test
    fun withoutAnOrganizationTheApproverUsesTheirOnlyOne() =
        assertEquals("pasejo org approve 0f0f --fingerprint '0123abcd'", approveCommand("0f0f", "0123abcd", null))

    @Test
    fun aMatchNamesItsUserAndStore() = assertEquals("alice · Team", matchDetail(match("alice", "Team")))

    @Test
    fun aMatchWithoutUserNamesOnlyItsStore() = assertEquals("Team", matchDetail(match("", "Team")))

    @Test
    fun anOrganizationWithASpaceStaysOneArgument() =
        assertEquals("pasejo org approve 0f0f --fingerprint '0123abcd' --org 'my team'", approveCommand("0f0f", "0123abcd", "my team"))

    @Test
    fun aQuoteInAnArgumentIsEscapedForTheShell() =
        assertEquals("pasejo org approve 'dev'\\''ice' --fingerprint '01'\\''23' --org 'it'\\''s'", approveCommand("dev'ice", "01'23", "it's"))

    @Test
    fun theRecipientCommandQuotesThePhonesName() =
        assertEquals("pasejo recipient add --public-key age1qy --name 'Pixel 9a'", recipientCommand("age1qy", "Pixel 9a"))

    @Test
    fun aQuoteInThePhonesNameIsEscapedForTheShell() =
        assertEquals("pasejo recipient add --public-key age1qy --name 'Sam'\\''s'", recipientCommand("age1qy", "Sam's"))

    @Test
    fun everyRefusalOfAStoreFileHasItsOwnText() =
        assertEquals(FileRefusal.entries.size, FileRefusal.entries.map(::refusalText).distinct().size)
}
