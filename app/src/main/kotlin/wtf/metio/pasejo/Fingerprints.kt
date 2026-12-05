// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.security.MessageDigest

/** SHA-256 fingerprints of signing certificates, in one spelling. */
object Fingerprints {
    /** Upper-case hex without separators. */
    fun normalize(fingerprint: String): String =
        fingerprint.filter { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }.uppercase()

    fun sha256(certificate: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(certificate).joinToString("") { "%02X".format(it) }
}

/** Raw Curve25519 keys and their SubjectPublicKeyInfo encodings (RFC 8410). */
object Spki {
    private val X25519_PREFIX = byteArrayOf(
        0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x6e, 0x03, 0x21, 0x00,
    )

    /**
     * The raw 32-byte key at the end of an encoded Ed25519 or X25519 public
     * key. `XDHPublicKey.getU()` cannot be used: it reads the little-endian
     * bytes as a big-endian integer.
     */
    fun raw(encoded: ByteArray): ByteArray {
        require(encoded.size >= 32) { "not a Curve25519 public key" }
        return encoded.copyOfRange(encoded.size - 32, encoded.size)
    }

    /**
     * The DER prefix of a P-384 SubjectPublicKeyInfo with an uncompressed
     * point: `id-ecPublicKey`, `secp384r1` and a 98-byte BIT STRING.
     */
    private val P384_PREFIX = byteArrayOf(
        0x30, 0x76, 0x30, 0x10, 0x06, 0x07, 0x2a, 0x86.toByte(), 0x48, 0xce.toByte(), 0x3d, 0x02, 0x01,
        0x06, 0x05, 0x2b, 0x81.toByte(), 0x04, 0x00, 0x22, 0x03, 0x62, 0x00,
    )

    /**
     * The 97-byte uncompressed point (`04 ‖ x ‖ y`) of an encoded P-384
     * public key, the form the core joins into the composite signing key and
     * the server compares with the attested leaf.
     */
    fun p384Point(encoded: ByteArray): ByteArray {
        require(
            encoded.size == P384_PREFIX.size + 97 &&
                encoded.copyOfRange(0, P384_PREFIX.size).contentEquals(P384_PREFIX) &&
                encoded[P384_PREFIX.size] == 0x04.toByte(),
        ) { "not an uncompressed P-384 public key" }
        return encoded.copyOfRange(P384_PREFIX.size, encoded.size)
    }

    /** The SubjectPublicKeyInfo of a raw X25519 public key. */
    fun x25519(raw: ByteArray): ByteArray {
        require(raw.size == 32) { "not a raw X25519 public key" }
        return X25519_PREFIX + raw
    }
}
