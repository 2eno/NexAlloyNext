package io.github.nexalloy.manager

import io.github.nexalloy.core.InvalidBundleException
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

/** Upper bounds for data read from untrusted sources (remote URLs and content URIs). */
object SizeLimits {
    const val MAX_JSON_BYTES = 2L * 1024 * 1024
    const val MAX_BUNDLE_BYTES = 100L * 1024 * 1024
}

/** Reads the whole stream as text; throws [SourceException] once more than [max] bytes arrive. */
internal fun InputStream.readTextLimited(max: Long, what: String): String {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0L
    while (true) {
        val read = read(buffer)
        if (read < 0) break
        total += read
        if (total > max) throw SourceException("$what exceeds the limit of ${formatLimit(max)}")
        out.write(buffer, 0, read)
    }
    return out.toByteArray().decodeToString()
}

/** Copies the stream to [output], calling [onChunk] per chunk; throws [InvalidBundleException] beyond [max] bytes. */
internal fun InputStream.copyLimited(
    output: OutputStream,
    max: Long = SizeLimits.MAX_BUNDLE_BYTES,
    onChunk: (ByteArray, Int) -> Unit = { _, _ -> },
) {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0L
    while (true) {
        val read = read(buffer)
        if (read < 0) break
        total += read
        if (total > max) throw InvalidBundleException("Bundle exceeds the size limit of ${formatLimit(max)}")
        onChunk(buffer, read)
        output.write(buffer, 0, read)
    }
}

internal fun formatLimit(bytes: Long): String = "${bytes / (1024 * 1024)} MiB"
