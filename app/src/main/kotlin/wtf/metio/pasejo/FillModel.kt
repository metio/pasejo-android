// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.DomainVerifier
import wtf.metio.pasejo.core.FillCredential
import wtf.metio.pasejo.core.FillMatch
import wtf.metio.pasejo.core.FillRequest
import wtf.metio.pasejo.core.HotpFill
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.QueryResult

/** What the fill screen shows: a message, or the matches of one query with the match waiting for confirmation. */
data class FillUi(
    val text: String = "",
    val found: QueryResult? = null,
    val offline: Boolean = false,
    /** Why the server's stores are missing from [found]; see [deviceProblem]. */
    val notice: String? = null,
    val confirming: FillMatch? = null,
)

/** What the fill screen needs beyond [Platform]. */
interface FillEnvironment<Id> : Platform {
    /** Whether the caller is a listed browser, whose reported web domain counts. */
    val browser: Boolean

    /** Whether `domain` lets the caller receive its credentials. */
    fun verified(domain: String): Boolean

    /** Hands the values to the form and closes the screen. */
    fun deliver(values: List<Pair<Id, String>>)

    fun close()
}

/**
 * The credential's values for the form's fields, in the order username,
 * password, code; `code` is the TOTP code the fill attached, or the HOTP
 * code the core released once the advanced counter was written.
 */
fun <Id> fillValues(targets: Targets<Id>, credential: FillCredential, code: String? = credential.totp): List<Pair<Id, String>> =
    listOf(targets.username to credential.username, targets.password to credential.password, targets.otp to code)
        .mapNotNull { (id, value) -> if (id != null && !value.isNullOrEmpty()) id to value else null }

/**
 * Fills one login form: builds the request (trusting a web domain only from
 * a listed browser), unlocks when needed, lists the matches and delivers the
 * chosen credential; secrets that ask for it are confirmed first. A HOTP
 * code from a store file reaches the form only once the store file holds
 * the counter its fill advanced.
 */
class FillModel<Id>(
    private val env: FillEnvironment<Id>,
    private val targets: Targets<Id>,
    private val caller: Caller,
    private val changed: (FillUi) -> Unit = {},
) {
    var ui = FillUi()
        private set(value) {
            field = value
            changed(value)
        }

    private val verifier = object : DomainVerifier {
        override fun verified(domain: String) = env.verified(domain)
    }

    fun start() {
        if (env.device == null && env.vault.files.listed().isEmpty()) {
            val error = env.restoreError ?: return env.close()
            return message(R.string.restore_failed, env.describe(error))
        }
        message(R.string.fill_checking)
        // Whether the stores are open is asked inside the request, where no
        // other request can hold the core's lock.
        env.background({ Requests.build(caller, env.browser, env::verified) to env.unlocked() }) { result ->
            val (request, open) = result.getOrNull() ?: return@background message(R.string.fill_nothing)
            if (request == null) return@background message(R.string.fill_nothing)
            if (open) {
                query(request)
            } else {
                env.unlockStores { opened ->
                    opened.onFailure { ui = FillUi(text = env.describe(it)) }
                    opened.onSuccess { query(request) }
                }
            }
        }
    }

    /** Fills `match` at once, or asks first when its secret wants a confirmation. */
    fun choose(match: FillMatch) {
        if (match.confirm) ui = ui.copy(confirming = match) else fill(match)
    }

    fun confirm() {
        val match = ui.confirming ?: return
        ui = ui.copy(confirming = null)
        fill(match)
    }

    fun dismiss() {
        ui = ui.copy(confirming = null)
    }

    private fun query(request: FillRequest) {
        val stores = env.vault
        env.background({ Triple(stores.query(request, verifier), stores.offline(), env.deviceProblem()) }) { result ->
            result.onFailure { ui = FillUi(text = env.describe(it)) }
            result.onSuccess { (found, offline, problem) ->
                ui = FillUi(found = found, offline = offline, notice = problem?.let { env.text(R.string.stores_device_problem, it) })
            }
        }
    }

    private fun fill(match: FillMatch) {
        val stores = env.vault
        val request = ui.found?.request ?: return
        if (env.requests.busy) return
        env.background({
            if (!env.unlocked()) throw MobileException.Locked()
            val credential = env.persisting { stores.fill(request, match.store, match.name) }
            val saved = if (credential.hotp is HotpFill.Advanced) runCatching { editor(match).save(match.store, null) } else null
            credential to saved
        }) { result ->
            result.onFailure { ui = FillUi(text = env.describe(it)) }
            result.onSuccess { (credential, saved) ->
                when {
                    saved == null -> deliver(credential, withheld = (credential.hotp as? HotpFill.Refused)?.let { MobileException.File(it.refusal) })
                    saved.getOrNull() == SaveResult.NeedsIdentity -> env.withIdentitiesAfter(
                        { editor(match).reread(match.store) },
                        { identities, read -> editor(match).save(match.store, identities, read) },
                    ) { merged -> hotpCode(match, credential, merged) }
                    else -> hotpCode(match, credential, saved)
                }
            }
        }
    }

    /**
     * The fill advanced the HOTP entry of the filled secret, and `saved`
     * says how saving the advance went. The core releases the code only
     * once the advanced counter is written, so a save that waits for a
     * repository, conflicts or fails fills without it. Stores that locked
     * meanwhile fill nothing.
     */
    private fun hotpCode(match: FillMatch, credential: FillCredential, saved: Result<SaveResult>) {
        saved.exceptionOrNull()?.let { error ->
            if (error is MobileException.Locked) return message(R.string.error_locked)
            return deliver(credential, withheld = error)
        }
        env.background({ editor(match).hotpCode(match.store, match.name) }) { code ->
            deliver(credential, code.getOrNull(), code.exceptionOrNull())
        }
    }

    private fun editor(match: FillMatch): StoreEditor = env.vault.editor(match.store) ?: throw MobileException.NotFound()

    /**
     * Hands the form what it has fields for. A form left with nothing to
     * fill says why: the entry has no value for it, or, for a form asking
     * for a code, why the code stayed out.
     */
    private fun deliver(credential: FillCredential, code: String? = credential.totp, withheld: Throwable? = null) {
        val values = fillValues(targets, credential, code)
        when {
            values.isNotEmpty() -> env.deliver(values)
            withheld != null && targets.otp != null -> message(R.string.fill_no_code, env.describe(withheld))
            else -> message(R.string.fill_empty)
        }
    }

    private fun message(text: Int, vararg args: Any) {
        ui = FillUi(text = env.text(text, *args))
    }
}
