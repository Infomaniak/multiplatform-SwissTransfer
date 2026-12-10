/*
 * Infomaniak SwissTransfer - Multiplatform
 * Copyright (C) 2026 Infomaniak Network SA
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
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.close
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.io.readByteArray
import java.io.EOFException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class OutgoingContentExtTest {

    @Test
    fun writesFullFileContent() = runTest {
        val data = ByteArray(32 * 1024 + 137) { (it % 251).toByte() }
        withTempFile(data) { file ->
            val content = file.toOutgoingContent(offset = 0L, length = data.size.toLong())

            assertEquals(data.size.toLong(), content.contentLength)
            assertContentEquals(data, readAllBytes(content))
        }
    }

    @Test
    fun writesRequestedSliceAtOffset() = runTest {
        val data = ByteArray(40_000) { (it % 251).toByte() }
        val offset = 10_000L
        val length = 12_345L

        withTempFile(data) { file ->
            val content = file.toOutgoingContent(offset = offset, length = length)

            assertEquals(length, content.contentLength)
            val expected = data.copyOfRange(offset.toInt(), (offset + length).toInt())
            assertContentEquals(expected, readAllBytes(content))
        }
    }

    @Test
    fun writesZeroLengthWithoutError() = runTest {
        val data = ByteArray(1024) { it.toByte() }
        withTempFile(data) { file ->
            val content = file.toOutgoingContent(offset = 100L, length = 0L)

            assertEquals(0L, content.contentLength)
            assertContentEquals(ByteArray(0), readAllBytes(content))
        }
    }

    @Test
    fun throwsEofWhenLengthExceedsRemainingBytes() = runTest {
        val data = ByteArray(1024) { it.toByte() }
        withTempFile(data) { file ->
            val content = file.toOutgoingContent(offset = 512L, length = 1024L)
            val channel = ByteChannel(autoFlush = true)

            assertFailsWith<EOFException> {
                content.writeTo(channel)
            }
        }
    }

    @Test
    fun cancelsPromptlyDuringActiveStreaming() = runBlocking(Dispatchers.Default) {
        val totalSize = 4 * 1024 * 1024
        val data = ByteArray(totalSize) { (it % 251).toByte() }

        withTempFile(data) { file ->
            val content = file.toOutgoingContent(offset = 0L, length = totalSize.toLong())
            val channel = ByteChannel(autoFlush = false)
            var cancelled = false

            val writerJob = launch {
                try {
                    content.writeTo(channel)
                } catch (e: CancellationException) {
                    cancelled = true
                    throw e
                } finally {
                    channel.close()
                }
            }

            val buffer = ByteArray(16 * 1024)
            var totalRead = 0L
            while (true) {
                val n = channel.readAvailable(buffer, 0, buffer.size)
                if (n <= 0) break
                totalRead += n
                if (totalRead >= 64 * 1024 && writerJob.isActive) {
                    writerJob.cancel()
                }
            }

            withTimeout(2.seconds) {
                writerJob.join()
            }

            assertTrue(cancelled, "Expected writeTo to be cancelled with CancellationException")
            assertTrue(totalRead < totalSize, "Expected streaming to stop before full file ($totalRead < $totalSize)")
        }
    }

    @Test
    fun cancelsCleanlyUnderBackpressure() = runBlocking(Dispatchers.Default) {
        val totalSize = 4 * 1024 * 1024
        val data = ByteArray(totalSize) { (it % 251).toByte() }

        withTempFile(data) { file ->
            val content = file.toOutgoingContent(offset = 0L, length = totalSize.toLong())
            val channel = ByteChannel(autoFlush = false)
            var cancelled = false

            val writerJob = launch {
                try {
                    content.writeTo(channel)
                } catch (e: CancellationException) {
                    cancelled = true
                    throw e
                }
            }

            // Read one small chunk then stop reading so the channel fills and applies backpressure
            val buffer = ByteArray(4096)
            assertTrue(channel.readAvailable(buffer, 0, buffer.size) > 0)
            delay(50.milliseconds)

            // Cancel writer without closing the channel first
            writerJob.cancel()
            withTimeout(2.seconds) {
                writerJob.join()
            }
            channel.close()

            assertTrue(cancelled, "Expected writeTo to cancel cleanly while suspended on backpressure")
        }
    }

    private suspend fun readAllBytes(content: OutgoingContent.WriteChannelContent): ByteArray = coroutineScope {
        val channel = ByteChannel(autoFlush = true)
        val writer = async {
            try {
                content.writeTo(channel)
            } finally {
                channel.close()
            }
        }
        val bytes = channel.readBuffer().readByteArray()
        writer.await()
        bytes
    }

    private inline fun withTempFile(data: ByteArray, block: (Path) -> Unit) {
        val tempFile = Files.createTempFile("st-outgoing-content-test-", ".bin")
        try {
            Files.write(tempFile, data)
            block(tempFile)
        } finally {
            Files.deleteIfExists(tempFile)
        }
    }
}
