// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.PolicyEntry
import wtf.metio.pasejo.core.PolicyValue

/**
 * The managed configuration a device policy controller set for the app
 * (`res/xml/app_restrictions.xml`). Absent keys leave the choice to the
 * person. The policy keys are this phone's layer of the organization's
 * policy, see [policyEntries]: the core merges them with the
 * organization's and the server operator's, and the strictest value wins.
 */
data class ManagedConfig(
    val serverUrl: String? = null,
    val organization: String? = null,
    val genesisHash: String? = null,
    val checkpointKey: String? = null,
    val maxUnlockSeconds: Int? = null,
    val allowCopy: Boolean = true,
    val clipboardClearSeconds: Int? = null,
    val exportAllowed: Boolean? = null,
    val offlineReads: Boolean? = null,
    val keyProtection: String? = null,
    val minClientVersion: String? = null,
) {
    /**
     * The unlock period for a requested one, capped by the managed
     * configuration and by `policyMax`, the cap of the policy in force on
     * the server device.
     */
    fun unlockSeconds(requested: Int = DEFAULT_UNLOCK_SECONDS, policyMax: Int? = null): Int {
        val wanted = requested.coerceIn(MIN_UNLOCK_SECONDS, MAX_UNLOCK_SECONDS)
        val cap = listOfNotNull(maxUnlockSeconds, policyMax).minOrNull() ?: return wanted
        return minOf(wanted, cap.coerceAtLeast(MIN_UNLOCK_SECONDS))
    }

    /** The unlock periods a person may choose: the usual ones up to the cap, or the cap alone below them. */
    fun unlockChoices(policyMax: Int? = null): List<Int> {
        val longest = unlockSeconds(MAX_UNLOCK_SECONDS, policyMax)
        return CHOICES.filter { it <= longest }.ifEmpty { listOf(longest) }
    }

    /** The seconds a copied value stays on the clipboard before the server device's policy caps them further. */
    fun clipboardSeconds(): Int =
        clipboardClearSeconds?.let { minOf(DEFAULT_CLIPBOARD_SECONDS, it.coerceIn(MIN_CLIPBOARD_SECONDS, MAX_CLIPBOARD_SECONDS)) }
            ?: DEFAULT_CLIPBOARD_SECONDS

    /**
     * This phone's layer of the organization's policy, under the keys the
     * organization's log uses, for the keys the device policy controller
     * set. A period outside the range the policy accepts is moved into it,
     * as [unlockSeconds] reads it, since the core ignores a value out of
     * range. `allow_copy` enters only as `false`, because `true` is the
     * default and a layer can only tighten.
     */
    fun policyEntries(): List<PolicyEntry> = buildList {
        maxUnlockSeconds?.let { add(number("unlock_max_seconds", it.coerceIn(MIN_UNLOCK_SECONDS, POLICY_MAX_UNLOCK_SECONDS))) }
        if (!allowCopy) add(flag("clipboard_allowed", false))
        clipboardClearSeconds?.let { add(number("clipboard_clear_seconds", it.coerceIn(MIN_CLIPBOARD_SECONDS, MAX_CLIPBOARD_SECONDS))) }
        exportAllowed?.let { add(flag("export_allowed", it)) }
        offlineReads?.let { add(flag("offline_reads", it)) }
        keyProtection?.let { add(PolicyEntry("key_protection", PolicyValue.Text(it))) }
        minClientVersion?.let { add(PolicyEntry("min_client_version", PolicyValue.Text(it))) }
    }

    companion object {
        private val CHOICES = listOf(60, 300, 900, 3600)
        const val DEFAULT_UNLOCK_SECONDS = 300
        const val MIN_UNLOCK_SECONDS = 10
        const val MAX_UNLOCK_SECONDS = 3600
        private const val POLICY_MAX_UNLOCK_SECONDS = 86400
        const val DEFAULT_CLIPBOARD_SECONDS = 45
        private const val MIN_CLIPBOARD_SECONDS = 5
        private const val MAX_CLIPBOARD_SECONDS = 3600

        private fun number(key: String, value: Int) = PolicyEntry(key, PolicyValue.Number(value.toLong()))
        private fun flag(key: String, value: Boolean) = PolicyEntry(key, PolicyValue.Flag(value))

        /** Reads the restrictions through `get`, ignoring values of the wrong type. */
        fun parse(get: (String) -> Any?): ManagedConfig {
            fun text(key: String) = (get(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }
            fun seconds(key: String) = (get(key) as? Int)?.takeIf { it > 0 }
            return ManagedConfig(
                serverUrl = text("server_url"),
                organization = text("organization"),
                genesisHash = text("genesis_hash"),
                checkpointKey = text("checkpoint_key"),
                maxUnlockSeconds = seconds("max_unlock_seconds"),
                allowCopy = get("allow_copy") as? Boolean ?: true,
                clipboardClearSeconds = seconds("clipboard_clear_seconds"),
                exportAllowed = get("export_allowed") as? Boolean,
                offlineReads = get("offline_reads") as? Boolean,
                keyProtection = text("key_protection"),
                minClientVersion = text("min_client_version"),
            )
        }
    }
}
