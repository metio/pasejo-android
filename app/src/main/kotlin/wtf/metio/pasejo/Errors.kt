// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.InvalidReason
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

/** The text of a reason the core gave in [MobileException.Invalid]. */
fun invalidText(reason: InvalidReason): Int = when (reason) {
    InvalidReason.NOT_A_URL -> R.string.invalid_server_url
    InvalidReason.SERVER_NOT_HTTPS -> R.string.invalid_server_https
    InvalidReason.SERVER_WITH_PATH -> R.string.invalid_server_path
    InvalidReason.NOT_AN_IDENTIFIER -> R.string.invalid_organization
    InvalidReason.NOT_A_FINGERPRINT -> R.string.invalid_genesis
    InvalidReason.OTHER_ORGANIZATION -> R.string.invalid_other_organization
    InvalidReason.NOT_JOINED -> R.string.invalid_not_joined
    InvalidReason.NOT_APPROVED -> R.string.invalid_not_approved
    InvalidReason.NO_SIGN_IN -> R.string.invalid_no_sign_in
    InvalidReason.MALFORMED_STATE, InvalidReason.UNSUPPORTED_STATE -> R.string.invalid_device_state
    InvalidReason.ONLY_TOTP -> R.string.invalid_only_totp
    InvalidReason.INVALID_ONE_TIME_PASSWORD -> R.string.refusal_one_time_password_invalid
    InvalidReason.STORE_WITHOUT_KEYS -> R.string.invalid_store_no_keys
    InvalidReason.NOT_SHARED -> R.string.invalid_store_not_shared
    InvalidReason.EPOCH_KEYS -> R.string.invalid_store_epoch_keys
    InvalidReason.APP_LINKS, InvalidReason.NOT_A_HOST_NAME -> R.string.invalid_app_links
    // The core never refuses a request of this app for this reason.
    InvalidReason.UNSUPPORTED -> R.string.error_unexpected
}
