// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GeneratorTest {
    private val personal = StoreFile("file-1", "content://personal", "Personal")

    /** A model whose one store file holds `text`, open on the form that changes secret `name`. */
    private fun editing(text: String, name: String): Pair<MainModel, FakeEnvironment> {
        val env = FakeEnvironment(null, personal)
        val model = MainModel(env)
        env.redraw = model::render
        env.documents[personal.uri] = text
        env.periodOpen = false
        model.render()
        model.unlock()
        env.finishAll()
        val view = requireNotNull((model.ui.route as Route.Stores).stores.single().view)
        model.openStore(view)
        model.editSecret(view, name)
        env.finishAll()
        return model to env
    }

    private fun MainModel.form() = ui.route as Route.EditSecret

    @Test
    fun theGeneratorStartsFromTheCoresDefaults() {
        val (model, env) = editing("mail=old", "mail")
        assertEquals(env.passwordDefaults(), model.form().defaults)
        assertNull(model.form().generateProblem)
    }

    @Test
    fun generatingReplacesThePasswordAndKeepsEveryOtherLine() {
        val (model, env) = editing("mail=old\nusername: me\nurl: https://mail.example", "mail")
        val options = env.passwordDefaults().copy(length = 12u, symbols = true)
        model.generatePassword("mail", "typed\nusername: me\nurl: https://mail.example", options)
        assertEquals(listOf(options), env.generated)
        assertEquals("gggggggggggg\nusername: me\nurl: https://mail.example", model.form().value)
        assertEquals("mail", model.form().name)

        model.saveSecret("mail", model.form().value)
        env.finishAll()
        assertEquals("mail=gggggggggggg\nusername: me\nurl: https://mail.example;", env.documents[personal.uri])
    }

    @Test
    fun generatingIntoANewSecretKeepsTheTypedName() {
        val (model, env) = editing("mail=old", "mail")
        model.back()
        model.addSecret()
        model.generatePassword("bank", "", env.passwordDefaults())
        assertEquals("bank", model.form().name)
        assertEquals("g".repeat(25), model.form().value)
    }

    @Test
    fun refusedOptionsKeepTheValueAndShowTheTranslatedReason() {
        val (model, env) = editing("mail=old\nusername: me", "mail")
        val none = env.passwordDefaults().copy(numbers = false, lowercaseLetters = false, uppercaseLetters = false)
        model.generatePassword("mail", "typed\nusername: me", none)
        assertEquals("typed\nusername: me", model.form().value)
        assertEquals(env.text(R.string.password_no_character_kinds), model.form().generateProblem)

        model.generatePassword("mail", "typed\nusername: me", env.passwordDefaults().copy(length = 0u))
        assertEquals(env.text(R.string.password_length_zero), model.form().generateProblem)

        model.generatePassword("mail", "typed\nusername: me", env.passwordDefaults())
        assertNull(model.form().generateProblem)
    }

    @Test
    fun withPasswordReplacesOnlyTheFirstLine() {
        assertEquals("new", withPassword("", "new"))
        assertEquals("new", withPassword("old", "new"))
        assertEquals("new\n", withPassword("old\n", "new"))
        assertEquals("new\nusername: me\n\nnote", withPassword("old\nusername: me\n\nnote", "new"))
    }

    @Test
    fun everyRefusalHasItsOwnText() {
        val texts = wtf.metio.pasejo.core.PasswordRefusal.entries.map(::passwordRefusalText)
        assertEquals(texts.distinct(), texts)
    }
}
