/*
 * Infomaniak SwissTransfer - Multiplatform
 * Copyright (C) 2025-2026 Infomaniak Network SA
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.infomaniak.multiplatform_swisstransfer.upload

import io.ktor.http.content.OutgoingContent
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.invoke
import kotlinx.io.IOException
import java.io.EOFException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

fun inputStreamToOutgoingContent(
    offset: Long,
    length: Long,
    openInputStream: () -> InputStream,
): OutgoingContent.WriteChannelContent = object : OutgoingContent.WriteChannelContent() {
    override val contentLength = length

    override suspend fun writeTo(channel: ByteWriteChannel) = Dispatchers.IO {
        openInputStream().buffered().use { inputStream ->
            inputStream.skipExactly(numberOfBytes = offset, coroutineContext)
            inputStream.copyToUntil(channel, count = length)
        }
    }
}

fun Path.toOutgoingContent(
    offset: Long,
    length: Long,
): OutgoingContent.WriteChannelContent {
    return inputStreamToOutgoingContent(
        offset = offset,
        length = length,
        openInputStream = { Files.newInputStream(this) },
    )
}

/**
 * **DISCLAIMER: Code copied from the JDK, might not follow all our coding conventions.**
 *
 * The implementation is copied from [InputStream.skipNBytes] that is only available starting API 34,
 * but also supports cancellation if the [coroutineContext] is passed.
 */
@Throws(java.io.IOException::class)
private fun InputStream.skipExactly(
    numberOfBytes: Long,
    coroutineContext: CoroutineContext = EmptyCoroutineContext
) {
    var n = numberOfBytes
    while (n > 0) {
        coroutineContext.ensureActive()
        val ns: Long = skip(n)
        if (ns > 0 && ns <= n) {
            // adjust number to skip
            n -= ns
        } else if (ns == 0L) { // no bytes skipped
            // read one byte to check for EOS
            if (read() == -1) {
                throw EOFException()
            }
            // one byte read so decrement number to skip
            n--
        } else { // skipped negative or too many bytes
            throw IOException("Unable to skip exactly")
        }
    }
}

/**
 * Copies [count] bytes of this [InputStream] to [out].
 *
 * **Note** It is the caller's responsibility to close both of these resources.
 *
 * The implementation is based on the [java.io.InputStream.copyTo] extension from kotlin.io,
 * but supports coroutine cancellation and copies only the passed number of bytes in [count].
 */
@Throws(java.io.IOException::class)
private suspend fun InputStream.copyToUntil(
    out: ByteWriteChannel,
    bufferSize: Int = DEFAULT_BUFFER_SIZE,
    count: Long,
): Unit = Dispatchers.IO {
    var bytesRemaining: Long = count
    val buffer = ByteArray(bufferSize)
    while (bytesRemaining > 0) {
        ensureActive()
        val bytesToCopy = minOf(bytesRemaining, bufferSize.toLong()).toInt()
        val readBytesCount = read(/* b = */ buffer, /* off = */ 0, /* len = */ bytesToCopy)

        if (readBytesCount == 0) {
            throw IOException("Wanted to read $bytesToCopy bytes but got zero. $bytesRemaining/$count bytes couldn't be copied.")
        }
        if (readBytesCount < 0) throw EOFException("$bytesRemaining/$count bytes couldn't be copied.")

        out.writeFully(
            value = buffer,
            startIndex = 0,
            endIndex = readBytesCount,
        )
        bytesRemaining -= readBytesCount
    }
}
