// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutofillStatusTest {
    private val stable = "com.android.chrome"
    private val beta = "com.chrome.beta"

    private fun reading(supported: Boolean = true, active: Boolean = true, another: Boolean = false, vararg chrome: ChromeReading) =
        AutofillReading(supported, active, another, chrome.toList())

    @Test
    fun aPhoneWithoutAutofillServicesIsUnsupportedAndAsksNothing() {
        val status = autofillStatus(reading(supported = false, active = false, chrome = arrayOf(ChromeReading(stable, ChromeMode.GOOGLE))))
        assertEquals(ServiceStatus.Unsupported, status.service)
        assertNull(status.step)
    }

    @Test
    fun withoutPasejoAsTheServiceTheStepIsChoosingIt() {
        val none = autofillStatus(reading(active = false))
        assertEquals(ServiceStatus.Missing(another = false), none.service)
        assertEquals(AutofillStep.ChooseService(another = false), none.step)
        val other = autofillStatus(reading(active = false, another = true))
        assertEquals(AutofillStep.ChooseService(another = true), other.step)
    }

    @Test
    fun theServiceComesBeforeChrome() {
        val status = autofillStatus(reading(active = false, chrome = arrayOf(ChromeReading(stable, ChromeMode.GOOGLE))))
        assertEquals(ChromeStatus.Google(stable), status.chrome)
        assertEquals(AutofillStep.ChooseService(another = false), status.step)
    }

    @Test
    fun withPasejoActiveAChromeFillingFromGoogleIsTheStep() {
        val status = autofillStatus(reading(chrome = arrayOf(ChromeReading(stable, ChromeMode.GOOGLE))))
        assertEquals(AutofillStatus(ServiceStatus.Active, ChromeStatus.Google(stable)), status)
        assertEquals(AutofillStep.ChromeSettings(stable), status.step)
    }

    @Test
    fun aChromeForwardingToTheServiceLeavesNothingToDo() {
        val status = autofillStatus(reading(chrome = arrayOf(ChromeReading(stable, ChromeMode.AUTOFILL_SERVICE))))
        assertEquals(AutofillStatus(ServiceStatus.Active, ChromeStatus.Forwards), status)
        assertNull(status.step)
    }

    @Test
    fun withoutChromeThereIsNothingToDo() {
        val status = autofillStatus(reading())
        assertEquals(AutofillStatus(ServiceStatus.Active, ChromeStatus.Absent), status)
        assertNull(status.step)
    }

    @Test
    fun aSilentChromeGetsGuidanceButNoPrompt() {
        val status = autofillStatus(reading(chrome = arrayOf(ChromeReading(stable, ChromeMode.UNKNOWN))))
        assertEquals(ChromeStatus.Unknown(stable), status.chrome)
        assertNull(status.step)
    }

    @Test
    fun theChannelThatNeedsAChangeIsNamedFirst() {
        val google = autofillStatus(
            reading(chrome = arrayOf(ChromeReading(stable, ChromeMode.AUTOFILL_SERVICE), ChromeReading(beta, ChromeMode.GOOGLE))),
        )
        assertEquals(AutofillStep.ChromeSettings(beta), google.step)
        val unknown = autofillStatus(
            reading(chrome = arrayOf(ChromeReading(stable, ChromeMode.AUTOFILL_SERVICE), ChromeReading(beta, ChromeMode.UNKNOWN))),
        )
        assertEquals(ChromeStatus.Unknown(beta), unknown.chrome)
        val both = autofillStatus(
            reading(chrome = arrayOf(ChromeReading(stable, ChromeMode.UNKNOWN), ChromeReading(beta, ChromeMode.GOOGLE))),
        )
        assertEquals(ChromeStatus.Google(beta), both.chrome)
    }

    @Test
    fun chromesColumnMapsToItsMode() {
        assertEquals(ChromeMode.AUTOFILL_SERVICE, chromeMode(1))
        assertEquals(ChromeMode.GOOGLE, chromeMode(0))
        assertEquals(ChromeMode.UNKNOWN, chromeMode(null))
        assertEquals(ChromeMode.UNKNOWN, chromeMode(2))
    }

    /** A model on the stores screen with one open store file. */
    private fun stores(): Pair<MainModel, FakeEnvironment> {
        val personal = StoreFile("file-1", "content://personal", "Personal")
        val env = FakeEnvironment(null, personal)
        val model = MainModel(env)
        env.redraw = model::render
        env.documents[personal.uri] = "mail=pw"
        env.periodOpen = false
        model.render()
        model.unlock()
        env.finishAll()
        return model to env
    }

    private fun MainModel.step() = (ui.route as Route.Stores).autofill

    @Test
    fun theStoresScreenAsksForTheStepAndReadsAgainOnResume() {
        val (model, env) = stores()
        assertNull(model.step())
        env.autofillReading = reading(active = false, another = true)
        model.resume()
        assertEquals(AutofillStep.ChooseService(another = true), model.step())
        env.autofillReading = reading(chrome = arrayOf(ChromeReading(stable, ChromeMode.GOOGLE)))
        model.resume()
        assertEquals(AutofillStep.ChromeSettings(stable), model.step())
        env.autofillReading = reading(chrome = arrayOf(ChromeReading(stable, ChromeMode.AUTOFILL_SERVICE)))
        model.resume()
        assertNull(model.step())
    }

    @Test
    fun thisPhoneShowsTheWholeStatus() {
        val (model, env) = stores()
        env.autofillReading = reading(supported = false, active = false)
        model.openPhone()
        env.finishAll()
        assertEquals(AutofillStatus(ServiceStatus.Unsupported, ChromeStatus.Absent), (model.ui.route as Route.ThisPhone).autofill)
        env.autofillReading = reading(chrome = arrayOf(ChromeReading(stable, ChromeMode.UNKNOWN)))
        model.resume()
        assertEquals(AutofillStatus(ServiceStatus.Active, ChromeStatus.Unknown(stable)), (model.ui.route as Route.ThisPhone).autofill)
    }
}
