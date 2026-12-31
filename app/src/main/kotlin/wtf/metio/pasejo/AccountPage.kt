// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.Device
import wtf.metio.pasejo.core.DeviceSigner
import wtf.metio.pasejo.core.ServerInfo

/**
 * The page of the server at `serverUrl` where a person manages their
 * account's passkeys and recovery codes. Every server that reports
 * passkeys serves it.
 */
fun accountPageUrl(serverUrl: String): String = serverUrl.trimEnd('/') + "/auth/account"

/**
 * What the server of the device saved as `state` says about itself, asked
 * by a copy of that device. The core holds a device's lock until the server
 * answers or the request times out, so asking through the device itself
 * would hold up every screen that reads it. The request is anonymous, the
 * server's pinned checkpoint key is checked, and nothing the copy learns is
 * kept.
 */
fun serverInfo(state: String, signer: DeviceSigner, anchors: List<ByteArray>): ServerInfo =
    Device.restore(state, signer, anchors).use { it.connect(null) }
