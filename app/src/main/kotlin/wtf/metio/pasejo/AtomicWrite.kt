// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.io.File

/**
 * Replaces the content of `file` with `bytes` through a temporary file
 * beside it and a rename, so a reader sees the old content or the new one,
 * never part of either. Callers serialize writes to one file, since they
 * share the temporary file.
 */
fun atomicWrite(file: File, bytes: ByteArray) {
    val temporary = File(file.parentFile, "${file.name}.tmp")
    temporary.writeBytes(bytes)
    check(temporary.renameTo(file)) { "cannot replace ${file.name}" }
}
