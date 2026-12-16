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

import com.infomaniak.multiplatform_swisstransfer.network.exceptions.NetworkException
import com.infomaniak.multiplatform_swisstransfer.network.models.transfer.v2.FileApi
import com.infomaniak.multiplatform_swisstransfer.network.models.transfer.v2.TransferApi
import com.infomaniak.multiplatform_swisstransfer.network.models.upload.request.v2.ChunkEtag
import io.ktor.http.content.OutgoingContent
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import kotlinx.io.readByteArray
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TransferUploaderV2Test {

    @Test
    fun uploadsFileInChunksWithProgressAndBeforeFileHook() = runTest {
        val tempFile = Files.createTempFile("st-upload-test-", ".bin")
        try {
            val content = ByteArray(2500) { (it % 251).toByte() }
            Files.write(tempFile, content)

            val receivedChunks = ConcurrentHashMap<Int, ByteArray>()
            val finalizedEtags = mutableListOf<ChunkEtag>()
            var beforeFileCalls = 0

            val backend = object : ChunkedUploadBackend {
                override suspend fun uploadFileChunk(
                    transferId: String,
                    fileId: String,
                    chunkIndex: Int,
                    data: OutgoingContent.WriteChannelContent,
                    onUpload: suspend (bytesSentTotal: Long, chunkSize: Long) -> Unit,
                ): String {
                    val bytes = readOutgoingContent(data)
                    receivedChunks[chunkIndex] = bytes
                    onUpload(bytes.size.toLong(), bytes.size.toLong())
                    return "etag-$chunkIndex"
                }

                override suspend fun finalizeFileUploadedInChunks(
                    transferId: String,
                    fileId: String,
                    etags: List<ChunkEtag>,
                ) {
                    finalizedEtags.addAll(etags)
                }

                override suspend fun finalizeTransferAndGetLinkUuid(
                    transferId: String,
                    organizationAccountId: Long?,
                ): String = "link-123"
            }

            val transfer = TransferApi(
                id = "transfer-1",
                createdAt = 0L,
                expiresAt = 100L,
                files = listOf(FileApi(id = "file-1", path = "test.bin", size = content.size.toLong())),
                totalSize = content.size.toLong(),
            )

            val uploader = TransferUploaderV2(
                files = listOf(
                    FileUploadSource(
                        size = content.size.toLong(),
                        openChunkContent = { offset, length -> tempFile.toOutgoingContent(offset, length) },
                    )
                ),
                uploadBackend = backend,
                transfer = transfer,
                organizationAccountId = 42L,
                fileChunkSizeManager = FileChunkSizeManager(
                    chunkMinSize = 1000L,
                    chunkMaxSize = 1000L,
                    maxChunkCount = 10,
                    maxParallelChunks = 2,
                ),
                beforeFileUpload = { fileIndex, fileId ->
                    assertEquals(0, fileIndex)
                    assertEquals("file-1", fileId)
                    beforeFileCalls++
                },
            )

            val progressUpdates = mutableListOf<Long>()
            val result = uploader.uploadRemainderOrThrow { uploaded ->
                synchronized(progressUpdates) { progressUpdates.add(uploaded) }
            }

            assertEquals(TransferUploadResult(transferId = "transfer-1", linkId = "link-123"), result)
            assertEquals(1, beforeFileCalls)
            assertEquals(listOf(1, 2, 3), finalizedEtags.map { it.chunkIndex })
            assertEquals(listOf("etag-1", "etag-2", "etag-3"), finalizedEtags.map { it.etag })
            val reassembled = receivedChunks[1]!! + receivedChunks[2]!! + receivedChunks[3]!!
            assertContentEquals(content, reassembled)
            assertTrue(progressUpdates.isNotEmpty())
            assertEquals(content.size.toLong(), progressUpdates.last())
        } finally {
            Files.deleteIfExists(tempFile)
        }
    }

    @Test
    fun retriesChunkOnNetworkExceptionWithoutReuploadingCompletedChunks() = runTest {
        val tempFile = Files.createTempFile("st-upload-retry-", ".bin")
        try {
            val content = ByteArray(1500) { (it % 127).toByte() }
            Files.write(tempFile, content)

            val chunk2Attempts = AtomicInteger(0)
            val chunk1Attempts = AtomicInteger(0)

            val backend = object : ChunkedUploadBackend {
                override suspend fun uploadFileChunk(
                    transferId: String,
                    fileId: String,
                    chunkIndex: Int,
                    data: OutgoingContent.WriteChannelContent,
                    onUpload: suspend (bytesSentTotal: Long, chunkSize: Long) -> Unit,
                ): String {
                    val bytes = readOutgoingContent(data)
                    if (chunkIndex == 1) {
                        chunk1Attempts.incrementAndGet()
                    } else if (chunkIndex == 2 && chunk2Attempts.incrementAndGet() == 1) {
                        onUpload(100L, bytes.size.toLong())
                        throw NetworkException("Transient network error", null)
                    }
                    onUpload(bytes.size.toLong(), bytes.size.toLong())
                    return "etag-$chunkIndex"
                }

                override suspend fun finalizeFileUploadedInChunks(
                    transferId: String,
                    fileId: String,
                    etags: List<ChunkEtag>,
                ) = Unit

                override suspend fun finalizeTransferAndGetLinkUuid(
                    transferId: String,
                    organizationAccountId: Long?,
                ): String = "link-retry"
            }

            val transfer = TransferApi(
                id = "transfer-retry",
                createdAt = 0L,
                expiresAt = 100L,
                files = listOf(FileApi(id = "file-1", path = "retry.bin", size = content.size.toLong())),
                totalSize = content.size.toLong(),
            )

            val uploader = TransferUploaderV2(
                files = listOf(
                    FileUploadSource(
                        size = content.size.toLong(),
                        openChunkContent = { offset, length -> tempFile.toOutgoingContent(offset, length) },
                    )
                ),
                uploadBackend = backend,
                transfer = transfer,
                organizationAccountId = null,
                fileChunkSizeManager = FileChunkSizeManager(
                    chunkMinSize = 1000L,
                    chunkMaxSize = 1000L,
                    maxChunkCount = 10,
                    maxParallelChunks = 1,
                ),
            )

            var lastUploaded = -1L
            val result = uploader.uploadRemainderOrThrow { lastUploaded = it }

            assertEquals("link-retry", result.linkId)
            assertEquals(1, chunk1Attempts.get())
            assertEquals(2, chunk2Attempts.get())
            assertEquals(content.size.toLong(), lastUploaded)
        } finally {
            Files.deleteIfExists(tempFile)
        }
    }

    @Test
    fun retriesFileFinalizationUntilItSucceedsWithoutReuploadingChunks() = runTest {
        val tempFile = Files.createTempFile("st-upload-finalize-retry-", ".bin")
        try {
            val content = ByteArray(1500) { (it % 127).toByte() }
            Files.write(tempFile, content)

            val chunkUploadAttempts = AtomicInteger(0)
            val fileFinalizeAttempts = AtomicInteger(0)
            val transferFinalizeAttempts = AtomicInteger(0)
            val finalizedEtags = mutableListOf<ChunkEtag>()
            var beforeFileCalls = 0

            val backend = object : ChunkedUploadBackend {
                override suspend fun uploadFileChunk(
                    transferId: String,
                    fileId: String,
                    chunkIndex: Int,
                    data: OutgoingContent.WriteChannelContent,
                    onUpload: suspend (bytesSentTotal: Long, chunkSize: Long) -> Unit,
                ): String {
                    chunkUploadAttempts.incrementAndGet()
                    val bytes = readOutgoingContent(data)
                    onUpload(bytes.size.toLong(), bytes.size.toLong())
                    return "etag-$chunkIndex"
                }

                override suspend fun finalizeFileUploadedInChunks(
                    transferId: String,
                    fileId: String,
                    etags: List<ChunkEtag>,
                ) {
                    if (fileFinalizeAttempts.incrementAndGet() == 1) {
                        throw NetworkException("File finalization failed", null)
                    }
                    finalizedEtags.addAll(etags)
                }

                override suspend fun finalizeTransferAndGetLinkUuid(
                    transferId: String,
                    organizationAccountId: Long?,
                ): String {
                    if (transferFinalizeAttempts.incrementAndGet() == 1) {
                        throw NetworkException("Transfer finalization failed", null)
                    }
                    return "link-finalized"
                }
            }

            val transfer = TransferApi(
                id = "transfer-finalize-retry",
                createdAt = 0L,
                expiresAt = 100L,
                files = listOf(FileApi(id = "file-1", path = "finalize.bin", size = content.size.toLong())),
                totalSize = content.size.toLong(),
            )

            val uploader = TransferUploaderV2(
                files = listOf(
                    FileUploadSource(
                        size = content.size.toLong(),
                        openChunkContent = { offset, length -> tempFile.toOutgoingContent(offset, length) },
                    )
                ),
                uploadBackend = backend,
                transfer = transfer,
                organizationAccountId = null,
                fileChunkSizeManager = FileChunkSizeManager(
                    chunkMinSize = 1000L,
                    chunkMaxSize = 1000L,
                    maxChunkCount = 10,
                    maxParallelChunks = 1,
                ),
                beforeFileUpload = { _, _ -> beforeFileCalls++ },
            )

            assertFailsWith<NetworkException> {
                uploader.uploadRemainderOrThrow()
            }
            assertEquals(2, chunkUploadAttempts.get())
            assertEquals(1, beforeFileCalls)
            assertEquals(1, fileFinalizeAttempts.get())
            assertEquals(0, transferFinalizeAttempts.get())

            assertFailsWith<NetworkException> {
                uploader.uploadRemainderOrThrow()
            }
            assertEquals(2, chunkUploadAttempts.get())
            assertEquals(1, beforeFileCalls)
            assertEquals(2, fileFinalizeAttempts.get())
            assertEquals(1, transferFinalizeAttempts.get())

            val result = uploader.uploadRemainderOrThrow()
            assertEquals(TransferUploadResult(transferId = "transfer-finalize-retry", linkId = "link-finalized"), result)
            assertEquals(2, chunkUploadAttempts.get())
            assertEquals(1, beforeFileCalls)
            assertEquals(2, fileFinalizeAttempts.get())
            assertEquals(2, transferFinalizeAttempts.get())
            assertEquals(listOf(1, 2), finalizedEtags.map { it.chunkIndex })
            assertEquals(listOf("etag-1", "etag-2"), finalizedEtags.map { it.etag })
        } finally {
            Files.deleteIfExists(tempFile)
        }
    }

    private suspend fun readOutgoingContent(content: OutgoingContent.WriteChannelContent): ByteArray = coroutineScope {
        val channel = ByteChannel(autoFlush = true)
        val writer = async {
            content.writeTo(channel)
            channel.flushAndClose()
        }
        val bytes = channel.readRemaining().readByteArray()
        writer.await()
        bytes
    }
}
