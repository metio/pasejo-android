// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.git.GitException

/**
 * The text saying what went wrong, as a string resource and its
 * arguments. An exception's own text is English, may name file paths, and
 * means nothing to the person, so an error without a text of its own gets
 * [R.string.error_unexpected] and its text stays out of the result.
 */
fun errorText(error: Throwable): Pair<Int, List<Any>> = when (error) {
    is MobileException.Network -> R.string.error_network to listOf(error.reason)
    is MobileException.Refused -> R.string.error_refused to listOf(error.reason)
    is MobileException.Verification -> R.string.error_verification to listOf(error.reason)
    is MobileException.NotSignedIn -> R.string.error_not_signed_in to emptyList()
    is MobileException.Locked -> R.string.error_locked to emptyList()
    is NotFetchedException -> R.string.error_not_fetched to emptyList()
    is NothingOpenedException -> R.string.error_nothing_opened to emptyList()
    is MobileException.NotFound -> R.string.error_not_found to emptyList()
    is MobileException.NotARecipient -> R.string.error_not_a_recipient to emptyList()
    is MobileException.Key -> R.string.error_key to listOf(error.reason)
    is MobileException.File -> refusalText(error.refusal) to emptyList()
    is MobileException.Password -> passwordRefusalText(error.refusal) to emptyList()
    is MobileException.Invalid -> invalidText(error.reason) to emptyList()
    is InsecureKeyStoreException -> R.string.error_insecure_key_store to emptyList()
    is NoScreenLockException -> R.string.error_no_screen_lock to emptyList()
    is DocumentNotDeletedException -> R.string.error_delete_refused to emptyList()
    is DeployKeyMissingException -> R.string.error_deploy_key_missing to emptyList()
    is GitException -> gitErrorText(error)
    is android.content.ActivityNotFoundException -> R.string.error_no_browser to emptyList()
    else -> R.string.error_unexpected to emptyList()
}

/**
 * The text of a reason the core gave in [MobileException.Invalid]. The
 * core words its reasons for developers, in English, so each reason a
 * person can cause is matched exactly and every other one is unexpected.
 */
fun invalidText(reason: String): Int = InvalidReasons.TEXTS[reason] ?: R.string.error_unexpected

/** The reasons of [MobileException.Invalid] the core and its server client give, as they spell them. */
object InvalidReasons {
    const val NOT_A_URL = "not a URL"
    const val SERVER_NOT_HTTPS = "the server URL must use https"
    const val SERVER_WITH_PATH = "the server URL must not carry a path"
    const val NOT_AN_IDENTIFIER = "not an identifier"
    const val NOT_A_FINGERPRINT = "not an organization fingerprint"
    const val OTHER_ORGANIZATION = "this device belongs to another organization"
    const val NOT_JOINED = "the device has not joined an organization"
    const val NOT_APPROVED = "the organization has not approved this device"
    const val NO_SIGN_IN = "no sign-in is in progress"
    const val MALFORMED_STATE = "malformed device state"
    const val UNSUPPORTED_STATE = "unsupported device state"
    const val ONLY_TOTP = "only TOTP codes can be shown on this device"
    const val UNKNOWN_ALGORITHM = "unknown one-time password algorithm"
    const val INVALID_OTP = "invalid one-time password"
    const val STORE_WITHOUT_KEYS = "the store has no keys yet"
    const val NO_WRAPPING = "this device holds no wrapping of the store's keys"

    val TEXTS = mapOf(
        NOT_A_URL to R.string.invalid_server_url,
        SERVER_NOT_HTTPS to R.string.invalid_server_https,
        SERVER_WITH_PATH to R.string.invalid_server_path,
        NOT_AN_IDENTIFIER to R.string.invalid_organization,
        NOT_A_FINGERPRINT to R.string.invalid_genesis,
        OTHER_ORGANIZATION to R.string.invalid_other_organization,
        NOT_JOINED to R.string.invalid_not_joined,
        NOT_APPROVED to R.string.invalid_not_approved,
        NO_SIGN_IN to R.string.invalid_no_sign_in,
        MALFORMED_STATE to R.string.invalid_device_state,
        UNSUPPORTED_STATE to R.string.invalid_device_state,
        ONLY_TOTP to R.string.invalid_only_totp,
        UNKNOWN_ALGORITHM to R.string.refusal_one_time_password_invalid,
        INVALID_OTP to R.string.refusal_one_time_password_invalid,
        STORE_WITHOUT_KEYS to R.string.invalid_store_no_keys,
        NO_WRAPPING to R.string.invalid_store_not_shared,
    )
}
