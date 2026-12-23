package io.github.nexalloy.core

import java.io.File
import java.io.IOException
import java.io.InputStream

/*
 * Files in the code cache of a target app, which all of its processes share and may write at the same time.
 */

/** Temp files older than this were left behind by a process that died while writing. */
private const val STALE_TEMP_MILLIS = 10 * 60 * 1000L

/** Lets [write] fill a temp file of its own and renames it to [dest], so [dest] never exists half-written. */
internal fun writeViaTempFile(dest: File, write: (File) -> Unit) {
    val tmp = File.createTempFile("${dest.name}.", ".tmp", dest.parentFile)
    try {
        write(tmp)
        // Losing against another process writing the same file is fine.
        if (!tmp.renameTo(dest) && !dest.exists()) throw IOException("Cannot write $dest")
    } finally {
        tmp.delete()
    }
}

internal fun copyToCache(input: InputStream, dest: File) =
    writeViaTempFile(dest) { tmp -> tmp.outputStream().use { input.copyTo(it) } }

/** Deletes files of bundles not in [activeFileNames] and stale temp files. */
internal fun cleanBundleCache(dir: File, activeFileNames: List<String>, now: Long = System.currentTimeMillis()) {
    dir.listFiles()?.forEach { file ->
        val obsolete = if (file.name.endsWith(".tmp")) {
            // Another process may still be writing it, even for a bundle this one does not know yet.
            now - file.lastModified() > STALE_TEMP_MILLIS
        } else {
            // Bundle APKs and the dex files remapped from them start with the bundle's file name.
            activeFileNames.none { file.name.startsWith(it) }
        }
        if (obsolete) file.delete()
    }
}
