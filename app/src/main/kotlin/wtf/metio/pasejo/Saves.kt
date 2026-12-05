// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.util.UUID
import wtf.metio.pasejo.core.AppRequest
import wtf.metio.pasejo.core.FillRequest

/** A login typed into a form of another app, offered to be saved as a secret. */
data class SaveDraft(
    /** The secret's name the save screen suggests: the site's domain or the app's package. */
    val name: String,
    val username: String,
    val password: String,
    /**
     * The `url:` field: `https://<domain>` for a site, `http://<domain>`
     * for a site reported on any other scheme, `androidapp://<package>`
     * for an app.
     */
    val url: String,
    /** The app's signing certificates as fingerprints, one `android-cert:` field each; empty for a site. */
    val certificates: List<String>,
) {
    /** Leaves the password out, so a draft logged by accident does not leak it. */
    override fun toString() = "SaveDraft(name=$name, username=$username, url=$url, certificates=$certificates)"
}

/**
 * Turns a typed login into secret text in the format the CLI and the
 * matcher read: the password on the first line, then `key: value` fields.
 */
object Saves {
    private const val USERNAME_KEY = "username"
    private const val URL_KEY = "url"
    private const val CERT_KEY = "android-cert"
    private const val APP_SCHEME = "androidapp://"
    private const val SITE_SCHEME = "https://"
    private const val PLAIN_SITE_SCHEME = "http://"

    /** The keys the matcher reads a username from, as the core's store settings name them by default. */
    private val USERNAME_KEYS = setOf("username", "user", "login", "email")

    /** The keys the matcher reads URLs from, as the core's store settings name them by default. */
    private val URL_KEYS = setOf("uri", "url", "link", "site")

    /**
     * The draft of a login `caller` submitted, or `null` when there is
     * nothing to save. As for a fill, a web domain counts only when a
     * listed browser reports it; any other app is named by its package
     * and pinned to its signing certificates, so the secret fills that app
     * and no app that merely claims its name. A password must be one line,
     * since the first line of a secret is its password. A site reported on
     * any scheme but `https` is saved for `http://`, so the page that saved
     * the login finds it again; an unreported scheme is saved for `https://`.
     */
    fun draft(caller: Caller, browser: Boolean, username: String?, password: String?): SaveDraft? {
        if (password.isNullOrEmpty() || password.any { it == '\n' || it == '\r' }) return null
        val user = username?.lineSequence()?.firstOrNull()?.trim().orEmpty()
        if (browser) {
            val domain = caller.webDomain?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            val scheme = Requests.scheme(caller.webScheme)
            val site = if (scheme == null || scheme == "https") SITE_SCHEME else PLAIN_SITE_SCHEME
            return SaveDraft(domain, user, password, site + domain, emptyList())
        }
        if (caller.certificates.isEmpty()) return null
        val certificates = caller.certificates.map(::spelled).distinct()
        return SaveDraft(caller.packageName, user, password, APP_SCHEME + caller.packageName, certificates)
    }

    /** A fingerprint as `AB:CD:…`, the spelling Android's tools print. */
    private fun spelled(fingerprint: String) = Fingerprints.normalize(fingerprint).chunked(2).joinToString(":")

    /**
     * The request `draft` came from, as a fill names it: the site's domain on the scheme of its URL,
     * or the app's package with its certificates. The core's
     * `autofillSecret` writes a server's secret from it, so a query of the
     * same request finds the secret.
     */
    fun request(draft: SaveDraft): FillRequest {
        val app = draft.url.removePrefix(APP_SCHEME).takeIf { it != draft.url }
        if (app != null) return FillRequest(domains = emptyList(), webScheme = null, app = AppRequest(app, draft.certificates))
        val plain = draft.url.startsWith(PLAIN_SITE_SCHEME)
        val domain = draft.url.removePrefix(if (plain) PLAIN_SITE_SCHEME else SITE_SCHEME)
        return FillRequest(domains = listOf(domain), webScheme = if (plain) "http" else "https", app = null)
    }

    /** The text of a new secret for `draft`. */
    fun text(draft: SaveDraft): String = buildString {
        append(draft.password)
        if (draft.username.isNotEmpty()) append("\n$USERNAME_KEY: ${draft.username}")
        append("\n$URL_KEY: ${draft.url}")
        for (certificate in draft.certificates) append("\n$CERT_KEY: $certificate")
    }

    /**
     * `existing` with the login of `draft`: its first line becomes the new
     * password, its first username field takes the new username (or one is
     * added), and the URL and certificate fields are added unless they are
     * there already. Every other line stays as it was, so notes, other
     * fields and one-time password settings survive a changed password.
     */
    fun merged(existing: String, draft: SaveDraft): String {
        val lines = existing.lines().drop(1).dropLastWhile { it.isBlank() }.toMutableList()
        val fields = lines.map(::field)
        if (draft.username.isNotEmpty()) {
            val at = fields.indexOfFirst { it != null && it.first in USERNAME_KEYS }
            if (at >= 0) lines[at] = "${fields[at]!!.first}: ${draft.username}" else lines += "$USERNAME_KEY: ${draft.username}"
        }
        if (fields.none { it != null && it.first in URL_KEYS && it.second == draft.url }) lines += "$URL_KEY: ${draft.url}"
        for (certificate in draft.certificates) {
            val pinned = Fingerprints.normalize(certificate)
            if (fields.none { it != null && it.first == CERT_KEY && Fingerprints.normalize(it.second) == pinned }) {
                lines += "$CERT_KEY: $certificate"
            }
        }
        return (listOf(draft.password) + lines).joinToString("\n")
    }

    /** The key and trimmed value of a `key: value` line, or `null` for any other line. */
    private fun field(line: String): Pair<String, String>? {
        val colon = line.indexOf(':')
        if (colon <= 0) return null
        return line.substring(0, colon).trim() to line.substring(colon + 1).trim()
    }
}

/**
 * The one login waiting for [SaveActivity], held in the app's memory and
 * handed out once. A newer save replaces it, so at most one typed
 * password stays in memory, and none once the process ends.
 */
class PendingSaves {
    private var waiting: Pair<String, SaveDraft>? = null

    @Synchronized
    fun put(draft: SaveDraft): String = UUID.randomUUID().toString().also { waiting = it to draft }

    /** The draft put under `token`, removed; `null` for any other token. */
    @Synchronized
    fun take(token: String?): SaveDraft? {
        val (key, draft) = waiting ?: return null
        if (key != token) return null
        waiting = null
        return draft
    }
}
