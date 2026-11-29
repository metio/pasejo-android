// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.git.sshPublicKey

class KeyFingerprintsTest {
    private val recipient = "age1ql3z7hjy54pw3hyww5ayyfg7zqgvc7w3j2elw8zmrj2kg5sfn9aqmcac8p"

    @Test
    fun theShortFingerprintIsFourGroupsOfFour() {
        val short = KeyFingerprints.short(recipient)
        assertTrue(short, Regex("[A-Z2-7]{4}( [A-Z2-7]{4}){3}").matches(short))
        assertEquals(16, short.replace(" ", "").length)
    }

    @Test
    fun theShortFingerprintIsStable() {
        // The first 16 base32 characters of the SHA-256 of the recipient's text.
        assertEquals("Z57F NARR GFIG QW7R", KeyFingerprints.short(recipient))
        assertEquals(KeyFingerprints.short(recipient), KeyFingerprints.short(" $recipient\n"))
        assertNotEquals(KeyFingerprints.short(recipient), KeyFingerprints.short(recipient.dropLast(1) + "q"))
    }

    @Test
    fun anSshKeysCommentLeavesItsFingerprintAlone() {
        assertEquals(
            KeyFingerprints.short("ssh-ed25519 AAAAkey phone / Team"),
            KeyFingerprints.short("ssh-ed25519 AAAAkey other"),
        )
    }

    @Test
    fun theSshFingerprintIsTheOneGitHostsPublish() {
        // GitHub's published Ed25519 host key and fingerprint.
        val github = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIOMqqnkVzrm0SdG6UOoqKLsabgH5C9okWi0dh2l9GKJl"
        assertEquals("SHA256:+DiY3wvvV6TuJJhbpZisF/zLDA0zPMSvHdkr4UvCOqU", KeyFingerprints.ssh(github))
        assertEquals("ssh-ed25519", KeyFingerprints.sshType(github))
    }

    @Test
    fun theCoresDeployKeysAreOpenSshKeysWithTheirComment() {
        val seed = ByteArray(32) { it.toByte() }
        val key = sshPublicKey(seed, deployKeyComment("Pixel 9a", "Team"))
        assertTrue(key, key.startsWith("ssh-ed25519 "))
        assertTrue(key, key.endsWith(" pasejo Pixel 9a / Team"))
        assertEquals(key, sshPublicKey(seed, deployKeyComment("Pixel 9a", "Team")))
        assertEquals(KeyFingerprints.short(key), KeyFingerprints.short(sshPublicKey(seed, "another comment")))
    }

    @Test
    fun aQrCodeHoldsTheWholeKey() {
        val modules = qrModules(recipient)
        assertTrue(modules.size >= 21)
        assertTrue(modules.all { it.size == modules.size })
        assertTrue(modules.size < qrModules("ssh-ed25519 " + "A".repeat(300)).size)
    }
}
