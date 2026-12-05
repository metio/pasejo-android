// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.service.autofill.SaveInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FormsTest {
    private val username = FieldInfo(hints = listOf("username"))
    private val password = FieldInfo(hints = listOf("password"))

    private fun page(domain: String?, vararg children: Node<String>) =
        Node(webDomain = domain, webScheme = domain?.let { "https" }, children = children.toList())

    private fun page(domain: String, scheme: String?, vararg children: Node<String>) =
        Node(webDomain = domain, webScheme = scheme, children = children.toList())

    @Test
    fun fieldsTakeTheDomainOfThePage() {
        val found = Forms.find(listOf(page("bank.example", Node("u", username), Node("p", password))))
        assertEquals(Found(Targets("u", "p", null), "bank.example", "https"), found)
    }

    @Test
    fun aFrameFromAnotherSiteKeepsItsOwnDomain() {
        val frame = page("ads.example", Node("u", username), Node("p", password))
        val found = Forms.find(listOf(page("bank.example", frame)))
        assertEquals("ads.example", found?.webDomain)
    }

    @Test
    fun fieldsTakeTheSchemeOfThePageThatNamesTheirDomain() {
        for (scheme in listOf("http", "https", null)) {
            val found = Forms.find(listOf(page("bank.example", scheme, Node("u", username), Node("p", password))))
            assertEquals(Found(Targets("u", "p", null), "bank.example", scheme), found)
        }
    }

    @Test
    fun aFrameKeepsItsOwnSchemeAndANodeWithoutDomainInheritsBoth() {
        val inner = Node<String>(webScheme = "https", children = listOf(Node("p", password)))
        val frame = page("bank.example", "http", Node("u", username), inner)
        val found = Forms.find(listOf(page("bank.example", "https", frame)))
        assertEquals(Found(Targets("u", "p", null), "bank.example", "http"), found)
    }

    @Test
    fun aFormSpanningTwoSchemesOfOneSiteIsNotFilled() {
        val frame = page("bank.example", "http", Node("p", password))
        assertNull(Forms.find(listOf(page("bank.example", "https", Node("u", username), frame))))
    }

    @Test
    fun aFormSpanningTwoSitesIsNotFilled() {
        val frame = page("ads.example", Node("p", password))
        assertNull(Forms.find(listOf(page("bank.example", Node("u", username), frame))))
    }

    @Test
    fun anAppFormHasNoDomain() {
        val found = Forms.find(listOf(page(null, Node("u", username), Node("p", password))))
        assertEquals(Found(Targets("u", "p", null), null, null), found)
    }

    @Test
    fun fieldsInLaterWindowsAreFound() {
        val found = Forms.find(listOf(page("bank.example"), page("bank.example", Node("p", password))))
        assertEquals(Targets(null, "p", null), found?.targets)
    }

    @Test
    fun aFormWithOnlyACodeFieldIsFilled() {
        val code = FieldInfo(htmlAutocomplete = "one-time-code")
        val found = Forms.find(listOf(page("bank.example", Node("o", code))))
        assertEquals(Found(Targets(null, null, "o"), "bank.example", "https"), found)
    }

    @Test
    fun aFormWithOnlyACodeFieldOffersNoSave() {
        assertNull(SaveFields.of(Targets(null, null, "o")))
    }

    @Test
    fun aStructureWithoutLoginFieldsGivesNothing() {
        assertNull(Forms.find(listOf(page("bank.example", Node("q", FieldInfo(hint = "search"))))))
    }

    @Test
    fun viewsThatAreNotTextFieldsAreSkipped() {
        val found = Forms.find(listOf(page("bank.example", Node(null, password), Node("u", username))))
        assertEquals(Targets("u", null, null), found?.targets)
    }

    @Test
    fun aLoginTakesTheTextsOfItsFields() {
        val login = Forms.login(listOf(listOf(page("bank.example", Node("u", username, text = "me"), Node("p", password, text = "pw")))))
        assertEquals(Login(Found(Targets("u", "p", null), "bank.example", "https"), "me", "pw"), login)
    }

    @Test
    fun aUsernameTypedOnAnEarlierScreenIsKept() {
        val first = listOf(page("bank.example", Node("u", username, text = "me")))
        val second = listOf(page("bank.example", Node("u", username, text = ""), Node("p", password, text = "pw")))
        val login = Forms.login(listOf(first, second))
        assertEquals("me", login?.username)
        assertEquals("pw", login?.password)
    }

    @Test
    fun theLatestTextOfAFieldWins() {
        val first = listOf(page(null, Node("p", password, text = "old")))
        val second = listOf(page(null, Node("p", password, text = "new")))
        assertEquals("new", Forms.login(listOf(first, second))?.password)
    }

    @Test
    fun aLoginWithoutStructuresGivesNothing() {
        assertNull(Forms.login(emptyList<List<Node<String>>>()))
    }

    @Test
    fun aFormWithAPasswordOffersToSaveItWithTheUsername() {
        val fields = SaveFields.of(Targets("u", "p", "o"))
        assertEquals(SaveFields(SaveInfo.SAVE_DATA_TYPE_PASSWORD or SaveInfo.SAVE_DATA_TYPE_USERNAME, "p", "u"), fields)
    }

    @Test
    fun aPasswordAloneIsOfferedToBeSaved() {
        assertEquals(SaveFields(SaveInfo.SAVE_DATA_TYPE_PASSWORD, "p", null), SaveFields.of(Targets(null, "p", null)))
    }

    @Test
    fun aFormWithoutAPasswordOffersNoSave() {
        assertNull(SaveFields.of(Targets("u", null, "o")))
    }
}
