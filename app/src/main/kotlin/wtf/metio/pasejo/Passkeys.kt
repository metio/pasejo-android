// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.json.JSONArray
import org.json.JSONObject
import wtf.metio.pasejo.core.PasskeyCaller

/**
 * Who asks Credential Manager for a passkey, as the provider reads it from
 * the platform's `CallingAppInfo`.
 */
sealed interface Requester {
    val packageName: String

    /**
     * A browser on the list of [Browsers]: Credential Manager reports the
     * page's web `origin` for it, and the browser builds the client data
     * itself and hands its hash, which is `null` in the begin phase.
     */
    data class Browser(override val packageName: String, val origin: String, val clientDataHash: ByteArray?) : Requester {
        override fun equals(other: Any?) = other is Browser && packageName == other.packageName &&
            origin == other.origin && clientDataHash.contentEquals(other.clientDataHash)

        override fun hashCode() = 31 * (31 * packageName.hashCode() + origin.hashCode()) + clientDataHash.contentHashCode()
    }

    /**
     * An app, by its signing certificates' SHA-256 fingerprints and its
     * origin `android:apk-key-hash:` of the first one. It may use a relying
     * party only when the relying party's Digital Asset Links name it.
     */
    data class App(override val packageName: String, val certificates: List<String>, val origin: String) : Requester
}

/** A request's relying party and the credentials it accepts. */
data class PasskeyRequest(val rpId: String?, val allow: List<String>)

/** A creation request's relying party and the account it registers. */
data class PasskeyCreation(val rpId: String, val userName: String)

/** Reads WebAuthn requests and maps callers for the core's provider calls. */
object Passkeys {
    /**
     * The relying party and allowed credentials of the request options
     * `json`, with or without their `publicKey` wrapper. A request may
     * leave the relying party out; a browser's then defaults to the page's
     * host, which the core fills in.
     */
    fun request(json: String): PasskeyRequest? {
        val options = options(json) ?: return null
        val allow = options.optJSONArray("allowCredentials")?.let { list ->
            (0 until list.length()).mapNotNull { list.optJSONObject(it)?.optString("id")?.takeIf(String::isNotEmpty) }
        }.orEmpty()
        return PasskeyRequest(options.optString("rpId").takeIf(String::isNotEmpty), allow)
    }

    /** The relying party and user name of the creation options `json`; `null` when either is missing. */
    fun creation(json: String): PasskeyCreation? {
        val options = options(json) ?: return null
        val rpId = options.optJSONObject("rp")?.optString("id")?.takeIf(String::isNotEmpty) ?: return null
        val userName = options.optJSONObject("user")?.optString("name").orEmpty()
        return PasskeyCreation(rpId, userName)
    }

    private fun options(json: String): JSONObject? = try {
        val parsed = JSONObject(json)
        parsed.optJSONObject("publicKey") ?: parsed
    } catch (_: org.json.JSONException) {
        null
    }

    /**
     * The relying party a request names, or for a browser the host of the
     * page's origin, as WebAuthn defaults it; `null` for an app's request
     * that names none.
     */
    fun rpId(request: PasskeyRequest, requester: Requester): String? = request.rpId ?: when (requester) {
        is Requester.Browser -> runCatching { java.net.URI(requester.origin).host }.getOrNull()?.lowercase()
        is Requester.App -> null
    }

    /** The origin the core matches a query against. */
    fun origin(requester: Requester): String = when (requester) {
        is Requester.Browser -> requester.origin
        is Requester.App -> requester.origin
    }

    /**
     * The caller the core signs for: a browser with the hash of the client
     * data it built, or an app, whose client data the core builds. `null`
     * for a browser that handed no hash, which cannot be answered.
     */
    fun caller(requester: Requester): PasskeyCaller? = when (requester) {
        is Requester.Browser -> requester.clientDataHash?.let { PasskeyCaller.Browser(requester.origin, it) }
        is Requester.App -> PasskeyCaller.App(requester.origin)
    }

    /**
     * The name of a new passkey of `rpId` for `userName` among the names
     * `taken` in its store: the relying party, as the login it belongs to
     * would be named, then the relying party with the user name, then a
     * number.
     */
    fun name(rpId: String, userName: String, taken: Set<String>): String {
        val candidates = sequenceOf(rpId, "$rpId (${userName.trim()})".takeIf { userName.isNotBlank() }) +
            generateSequence(2) { it + 1 }.map { "$rpId ($it)" }
        return candidates.filterNotNull().first { it !in taken }
    }

    /**
     * The browsers of [Browsers] in the JSON form of Google's allowlist of
     * privileged apps, which `CallingAppInfo.getOrigin` takes: each package
     * with its certificate fingerprints as colon-separated hex.
     */
    fun allowlist(signers: Map<String, List<String>> = Browsers.byPackage()): String {
        val apps = JSONArray()
        for ((pkg, fingerprints) in signers.toSortedMap()) {
            val signatures = JSONArray()
            for (fingerprint in fingerprints.sorted()) {
                signatures.put(JSONObject().put("build", "release").put("cert_fingerprint_sha256", fingerprint.chunked(2).joinToString(":")))
            }
            apps.put(JSONObject().put("type", "android").put("info", JSONObject().put("package_name", pkg).put("signatures", signatures)))
        }
        return JSONObject().put("apps", apps).toString()
    }
}
