// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.FillCredential
import wtf.metio.pasejo.core.HotpFill
import wtf.metio.pasejo.core.TotpCode

/**
 * The text of a secret the core handed over as UTF-8. The array is zero
 * afterwards, so the one copy left is the text, which nothing can clear.
 */
fun ByteArray.takeText(): String = try {
    String(this, Charsets.UTF_8)
} finally {
    fill(0)
}

/** A current one-time password and how long it stays valid. */
data class OtpCode(val code: String, val remainingSeconds: ULong)

/** The values of one secret for a login form; [hotp] says what the fill did to its HOTP entry. */
data class Credential(val username: String, val password: String, val totp: String?, val hotp: HotpFill?)

/** The code as text; the core's bytes are zero afterwards. */
fun TotpCode.taken() = OtpCode(code.takeText(), remainingSeconds)

/** The credential as text; the core's bytes are zero afterwards. */
fun FillCredential.taken() = Credential(username, password.takeText(), totp?.takeText(), hotp)
