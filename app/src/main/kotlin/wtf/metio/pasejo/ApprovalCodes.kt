// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

/** Crockford's base32 alphabet, without `I`, `L`, `O` and `U`. */
private const val CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

/** The hexadecimal digits of a device fingerprint. */
private const val FINGERPRINT_DIGITS = 40

/** The digits of the fingerprint that the approval code spells: 80 bits, in two halves of 40. */
private const val CODE_DIGITS = 20

private fun digits(fingerprint: String): String = fingerprint.filterNot { it.isWhitespace() }.lowercase().also { digits ->
    require(digits.length == FINGERPRINT_DIGITS && digits.all { it in '0'..'9' || it in 'a'..'f' }) { "not a device fingerprint" }
}

/**
 * The approval code of the device with `fingerprint`, as the core spells
 * it: the fingerprint's first 80 bits in Crockford's base32, in four groups
 * of four. The core hands out the code only for other devices, so a phone
 * that waits for its own approval derives it here from its own keys.
 */
fun approvalCode(fingerprint: String): String = digits(fingerprint).take(CODE_DIGITS).chunked(CODE_DIGITS / 2)
    .joinToString("") { half ->
        val bits = half.toLong(16)
        (7 downTo 0).map { CROCKFORD[(bits shr (it * 5) and 31).toInt()] }.joinToString("")
    }
    .chunked(4).joinToString("-")

/** The text of the QR code with which `device`, asking to join `org`, hands its whole fingerprint to an approver's camera. */
fun approvalLink(org: String, device: String, fingerprint: String): String = "pasejo-approve:1:$org:$device:${digits(fingerprint)}"
