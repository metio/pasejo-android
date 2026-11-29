// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

/**
 * The alias prefix of every key a test creates. Instrumented tests run in
 * the app's process and share its key store, so keys under the app's own
 * prefix would replace or delete the keys of the installed app.
 */
const val TEST_ALIAS_PREFIX = "pasejo.test"
