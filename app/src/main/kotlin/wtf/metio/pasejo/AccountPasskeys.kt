// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.content.Context
import android.content.pm.PackageManager
import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import wtf.metio.pasejo.core.FilePasskey
import wtf.metio.pasejo.core.PasskeyClient

/**
 * The WebAuthn origin of an app signed by `certificate`, as a server lists
 * it among its app origins: `android:apk-key-hash:` and the unpadded
 * base64url SHA-256 of the certificate.
 */
fun appOriginOf(certificate: ByteArray): String =
    "android:apk-key-hash:" + Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(certificate))

/**
 * This app's WebAuthn origin, from the certificate its contents are signed
 * with now; Android derives the origin of an app's own ceremonies the same
 * way, from the first signer.
 */
fun appOrigin(context: Context): String {
    val signer = context.packageManager
        .getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
        .signingInfo
        ?.apkContentsSigners
        ?.firstOrNull()
        ?: throw IllegalStateException("the app has no signing certificate")
    return appOriginOf(signer.toByteArray())
}

/**
 * What the core needs to run a passkey ceremony as this app. The core
 * exchanges the redirect itself, so nothing opens it. `verified` says
 * whether the person authenticated for this ceremony, which the server
 * requires.
 */
fun passkeyClient(origin: String, verified: Boolean) = PasskeyClient(origin, MainActivity.REDIRECT, verified)

/** A passkey kept in the store file `store` under `name`. */
data class StoredPasskey(val store: String, val name: String)

/**
 * The passkey among `passkeys` (each store's id with its passkeys) that
 * signs in at the server of `serverUrl`: one whose relying party is the
 * server's host or a domain above it. The core checks the relying party
 * the server names; this only picks the candidate.
 */
fun accountPasskey(serverUrl: String, passkeys: List<Pair<String, List<FilePasskey>>>): StoredPasskey? {
    val host = runCatching { URI(serverUrl).host }.getOrNull()?.lowercase() ?: return null
    return passkeys.firstNotNullOfOrNull { (store, keys) ->
        keys.firstOrNull { key -> key.rpId.lowercase().let { host == it || host.endsWith(".$it") } }?.let { StoredPasskey(store, it.name) }
    }
}
