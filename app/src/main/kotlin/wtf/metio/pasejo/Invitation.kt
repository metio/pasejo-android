// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.net.URI
import java.util.Base64

/** What a pasted text holds of an invitation. Its token is a secret, so its text leaves it out. */
sealed interface PastedInvitation {
    data class Found(val server: String, val org: String, val fingerprint: String, val token: String?) : PastedInvitation {
        override fun toString() = "Found(server=$server, org=$org, fingerprint=$fingerprint, token=${if (token == null) "none" else "…"})"
    }

    /** The text lacks the server, the organization or its fingerprint. */
    data object Incomplete : PastedInvitation

    /** The text names two servers, organizations, fingerprints or tokens, so none of them can be trusted to be meant. */
    data object Ambiguous : PastedInvitation
}

private const val WORD = "A-Za-z0-9_-"
private val SPACE = Regex("""[\s\p{Z}]+""")
private val TOKEN = Regex("pasejo-invite-[$WORD]{43}(?![$WORD])")

// The characters RFC 3986 allows, so a URL ends where a sentence in another script goes on.
private val LINK = Regex("""https://[A-Za-z0-9._~:/?#\[\]@!${'$'}&'()*+,;=%-]+""", RegexOption.IGNORE_CASE)

// The command line names an invitation by its own identifier, which looks like an organization's, and the time it ends right after.
private val OWN_IDENTIFIER = Regex("""(?<![$WORD])[0-9a-f]{32}(?![$WORD])[^0-9]{1,40}[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}""")
private val ORGANIZATION = Regex("(?<![$WORD])[0-9a-f]{32}(?![$WORD])")
private val WHOLE_HASH = Regex("(?<![$WORD])[$WORD]{43}(?![$WORD])")
private val PRINTED = Regex("(?<![$WORD])[0-9a-f]{8}(?: [0-9a-f]{8}){4}(?![$WORD])")

/** How many bytes of the genesis hash the printed fingerprint shows. */
private const val PRINTED_BYTES = 20

/**
 * Finds an invitation in `text` by the shape of its values, never by their
 * labels, so the app's shared text in any language and what the command
 * line prints both read. A token's body alone looks like a whole
 * fingerprint and a URL may hold either, so tokens leave the text first
 * and URLs second. The invitation's own identifier leaves it before the
 * organization's is looked for.
 */
fun parseInvitation(text: String): PastedInvitation {
    var rest = text.replace(SPACE, " ")
    fun take(shape: Regex): List<String> {
        val found = shape.findAll(rest).map { it.value }.distinct().toList()
        rest = rest.replace(shape, " ")
        return found
    }
    val tokens = take(TOKEN)
    val servers = take(LINK).mapNotNull(::originOf).distinct()
    take(OWN_IDENTIFIER)
    val organizations = take(ORGANIZATION)
    val whole = take(WHOLE_HASH)
    val printed = take(PRINTED)
    val disagree = whole.size == 1 && printed.size == 1 && printedOf(whole.single()) != printed.single()
    return when {
        disagree || listOf(tokens, servers, organizations, whole, printed).any { it.size > 1 } -> PastedInvitation.Ambiguous
        servers.isEmpty() || organizations.isEmpty() || (whole + printed).isEmpty() -> PastedInvitation.Incomplete
        else -> PastedInvitation.Found(servers.single(), organizations.single(), (whole + printed).first(), tokens.singleOrNull())
    }
}

/** The fingerprint the core prints for the whole genesis `hash`. */
private fun printedOf(hash: String): String? = runCatching {
    Base64.getUrlDecoder().decode(hash).take(PRINTED_BYTES).joinToString("") { "%02x".format(it) }.chunked(8).joinToString(" ")
}.getOrNull()

/** Scheme, host and port of `url`, with the host in lower case and the scheme's default port left out. */
private fun originOf(url: String): String? {
    // A sentence may end right after a URL.
    val uri = runCatching { URI(url.trimEnd('.', ',', ';', ':', '!', '?', ')', '\'')) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase() ?: return null
    val host = uri.host?.lowercase() ?: return null
    val port = uri.port.takeUnless { it == -1 || (scheme == "https" && it == 443) || (scheme == "http" && it == 80) }
    return "$scheme://$host" + if (port == null) "" else ":$port"
}

/** Whether two URLs name the same server. */
fun sameOrigin(a: String, b: String): Boolean = originOf(a).let { it != null && it == originOf(b) }
