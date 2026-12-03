// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

/** What a Chrome channel answered when asked whether it hands forms to the phone's autofill service. */
enum class ChromeMode {
    /** Chrome's "Autofill using another service": forms reach the autofill service. */
    AUTOFILL_SERVICE,

    /** Chrome fills from Google Password Manager, its default. */
    GOOGLE,

    /** Chrome gave no answer: a release without the settings provider, or a refused query. */
    UNKNOWN,
}

/** One installed and enabled Chrome channel, by package, and its answer. */
data class ChromeReading(val packageName: String, val mode: ChromeMode)

/**
 * What the phone reports about autofill for this user: whether autofill
 * services are [supported] at all (device policy can forbid them), whether
 * pasejo is the [active] service, whether [another] app is, and what every
 * installed Chrome channel answered, in [CHROME_CHANNELS] order.
 */
data class AutofillReading(
    val supported: Boolean,
    val active: Boolean,
    val another: Boolean,
    val chrome: List<ChromeReading> = emptyList(),
)

/** Whether pasejo fills logins through the system's autofill framework. */
sealed interface ServiceStatus {
    /** Autofill services are off on this phone or for this user, and no settings screen can change it. */
    data object Unsupported : ServiceStatus

    /** pasejo is not the autofill service; [another] app is, or none. */
    data class Missing(val another: Boolean) : ServiceStatus

    data object Active : ServiceStatus
}

/** Whether Chrome hands its forms to the autofill service. */
sealed interface ChromeStatus {
    /** No Chrome channel is installed and enabled. */
    data object Absent : ChromeStatus

    /** Every installed channel forwards forms to the autofill service. */
    data object Forwards : ChromeStatus

    /** The channel [packageName] fills from Google Password Manager. */
    data class Google(val packageName: String) : ChromeStatus

    /** The channel [packageName] does not say, so the person checks it in Chrome's settings. */
    data class Unknown(val packageName: String) : ChromeStatus
}

/** The one step the stores screen asks for. */
sealed interface AutofillStep {
    data class ChooseService(val another: Boolean) : AutofillStep

    /** Choosing "Autofill using another service" in the Chrome channel [packageName]. */
    data class ChromeSettings(val packageName: String) : AutofillStep
}

data class AutofillStatus(val service: ServiceStatus, val chrome: ChromeStatus) {
    /**
     * The service comes first, since Chrome's choice matters only once
     * pasejo is the service; a Chrome that does not answer gets guidance
     * on the phone's own screen instead of a prompt.
     */
    val step: AutofillStep?
        get() = when (service) {
            ServiceStatus.Unsupported -> null
            is ServiceStatus.Missing -> AutofillStep.ChooseService(service.another)
            ServiceStatus.Active -> (chrome as? ChromeStatus.Google)?.let { AutofillStep.ChromeSettings(it.packageName) }
        }
}

/**
 * Judges a [reading]. A channel filling from Google Password Manager
 * outweighs one that gives no answer, which outweighs one that forwards,
 * so the status names the channel that needs a change first.
 */
fun autofillStatus(reading: AutofillReading): AutofillStatus {
    val service = when {
        !reading.supported -> ServiceStatus.Unsupported
        reading.active -> ServiceStatus.Active
        else -> ServiceStatus.Missing(reading.another)
    }
    val chrome = reading.chrome.firstOrNull { it.mode == ChromeMode.GOOGLE }?.let { ChromeStatus.Google(it.packageName) }
        ?: reading.chrome.firstOrNull { it.mode == ChromeMode.UNKNOWN }?.let { ChromeStatus.Unknown(it.packageName) }
        ?: if (reading.chrome.isEmpty()) ChromeStatus.Absent else ChromeStatus.Forwards
    return AutofillStatus(service, chrome)
}

/** Maps the value of Chrome's `autofill_third_party_state` column; `null` when the provider returned no row. */
fun chromeMode(state: Int?): ChromeMode = when (state) {
    1 -> ChromeMode.AUTOFILL_SERVICE
    0 -> ChromeMode.GOOGLE
    else -> ChromeMode.UNKNOWN
}

/** The Chrome channels whose settings are read: stable, beta, dev and canary. Each answers under its own package name. */
val CHROME_CHANNELS = listOf("com.android.chrome", "com.chrome.beta", "com.chrome.dev", "com.chrome.canary")
