// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.content.Context
import android.content.pm.PackageManager
import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import wtf.metio.pasejo.core.FilePasskey
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.PasskeyClient
import wtf.metio.pasejo.core.PasskeyRefusal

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

/** A passkey of the account `userName` at the relying party `rpId`, kept in the store file `store` under `name`. */
data class StoredPasskey(val store: String, val name: String, val rpId: String, val userName: String)

/**
 * The passkeys among `passkeys` (each store's id with its passkeys) that
 * may sign in at the server of `serverUrl`: those whose relying party is
 * the server's host, then those of a domain above it, each in stored
 * order. The core checks the relying party the server names; this only
 * picks the candidates.
 */
fun accountPasskeys(serverUrl: String, passkeys: List<Pair<String, List<FilePasskey>>>): List<StoredPasskey> {
    val host = runCatching { URI(serverUrl).host }.getOrNull()?.lowercase() ?: return emptyList()
    return passkeys
        .flatMap { (store, keys) -> keys.map { StoredPasskey(store, it.name, it.rpId, it.userName) } }
        .filter { passkey -> passkey.rpId.lowercase().let { host == it || host.endsWith(".$it") } }
        .sortedBy { !it.rpId.equals(host, ignoreCase = true) }
}

/**
 * Tries `candidates` in order with `signIn` until one signs in; `false`
 * when the server takes none of them. A passkey the server does not accept
 * hands over only to those of the same user name, so the device never signs
 * in to another account than the refused one's. A passkey of another
 * relying party than the server's rules out the others of that party. Every
 * other failure is thrown, since the next passkey would meet it too.
 */
fun signInWithStored(candidates: List<StoredPasskey>, signIn: (StoredPasskey) -> Unit): Boolean {
    var left = candidates
    while (left.isNotEmpty()) {
        val passkey = left.first()
        left = left.drop(1)
        try {
            signIn(passkey)
            return true
        } catch (error: MobileException.Passkey) {
            left = when (error.refusal) {
                PasskeyRefusal.NOT_ACCEPTED -> left.filter { it.userName == passkey.userName }
                PasskeyRefusal.OTHER_RELYING_PARTY -> left.filterNot { it.rpId.equals(passkey.rpId, ignoreCase = true) }
                else -> throw error
            }
        }
    }
    return false
}
