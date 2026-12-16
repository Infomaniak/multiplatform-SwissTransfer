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

import com.infomaniak.multiplatform_swisstransfer.network.exceptions.NetworkException
import com.infomaniak.multiplatform_swisstransfer.network.models.transfer.v2.TransferApi
import com.infomaniak.multiplatform_swisstransfer.network.models.upload.request.v2.ChunkEtag
import io.ktor.http.content.OutgoingContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.invoke
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.minusAssign
import kotlin.concurrent.atomics.plusAssign
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

data class FileUploadSource(
    val size: Long,
    val openChunkContent: (offset: Long, length: Long) -> OutgoingContent.WriteChannelContent,
)

data class TransferUploadResult(
    val transferId: String,
    val linkId: String,
)

enum class UploadLogLevel {
    DEBUG,
    INFO,
    WARN,
}

fun interface UploadLogger {
    fun log(level: UploadLogLevel, message: String, throwable: Throwable?)
}

@OptIn(ExperimentalAtomicApi::class)
class TransferUploaderV2(
    private val files: List<FileUploadSource>,
    private val uploadBackend: ChunkedUploadBackend,
    private val transfer: TransferApi,
    private val organizationAccountId: Long?,
    private val fileChunkSizeManager: FileChunkSizeManager = FileChunkSizeManager.v2Default(),
    private val beforeFileUpload: (suspend (fileIndex: Int, fileId: String) -> Unit)? = null,
    private val logger: UploadLogger? = null,
) {

    init {
        require(files.size == transfer.files.size) {
            "Expected ${transfer.files.size} files to match transfer ${transfer.id}, got ${files.size}"
        }
    }

    private val singleUploadOperationMutex = Mutex()

    private val uploadedBytes = AtomicLong(value = 0)
    private val uploadedBytesUpdates = MutableSharedFlow<Unit>(extraBufferCapacity = 1, replay = 1).also {
        it.tryEmit(Unit)
    }

    private val filesToUploadMetadata = files.mapIndexed { index, file ->
        FileToUploadMetaData(
            index = index,
            file = file,
            chunkConfig = fileChunkSizeManager.computeChunkConfig(fileSize = file.size),
            uuid = transfer.files[index].id,
        )
    }

    private class FileToUploadMetaData(
        val index: Int,
        val file: FileUploadSource,
        val chunkConfig: FileChunkSizeManager.ChunkConfig,
        val uuid: String,
    ) {
        val chunksEtags = Array<ChunkEtag?>(chunkConfig.totalChunks) { null }
        var beforeFileUploadCalled = false
        var isUploadFinalized = false
    }

    /**
     * Uploads any remaining chunks for all files and finalizes the transfer.
     *
     * @param onUploadedBytesChanged Invoked as total uploaded bytes change across all files.
     * @return The [TransferUploadResult] containing the transfer ID and share link ID.
     */
    suspend fun uploadRemainderOrThrow(
        onUploadedBytesChanged: (uploadedBytes: Long) -> Unit = {},
    ): TransferUploadResult = coroutineScope {
        check(singleUploadOperationMutex.tryLock()) { "Concurrent calls not supported." }
        val progressJob = launch {
            uploadedBytesUpdates.collect {
                onUploadedBytesChanged(uploadedBytes.load())
            }
        }
        try {
            uploadRemainderOrThrow().also {
                onUploadedBytesChanged(uploadedBytes.load())
            }
        } finally {
            singleUploadOperationMutex.unlock()
            progressJob.cancel()
        }
    }

    private suspend fun uploadRemainderOrThrow(): TransferUploadResult {
        uploadFiles()
        val linkId = uploadBackend.finalizeTransferAndGetLinkUuid(
            transferId = transfer.id,
            organizationAccountId = organizationAccountId,
        )
        return TransferUploadResult(transferId = transfer.id, linkId = linkId)
    }

    private suspend fun uploadFiles() {
        filesToUploadMetadata.forEach {
            uploadFileIfNeeded(it)
        }
    }

    private suspend fun uploadFileIfNeeded(metadata: FileToUploadMetaData) {
        if (metadata.isUploadFinalized) return

        val fileUUID: String = metadata.uuid
        log(UploadLogLevel.INFO, "start upload file $fileUUID, with size ${metadata.file.size}")

        if (!metadata.beforeFileUploadCalled) {
            beforeFileUpload?.invoke(metadata.index, fileUUID)
            metadata.beforeFileUploadCalled = true
        }
        uploadFileInChunks(metadata = metadata)
    }

    private suspend fun uploadFileInChunks(metadata: FileToUploadMetaData) = Dispatchers.IO {
        val chunkConfig = metadata.chunkConfig
        val totalChunks = chunkConfig.totalChunks

        val requestSemaphore = Semaphore(chunkConfig.parallelChunks)

        val lastChunkIndex = totalChunks - 1

        log(UploadLogLevel.DEBUG, "$chunkConfig")

        val etags = coroutineScope {
            List(totalChunks) { chunkIndex ->
                async {
                    requestSemaphore.withPermit {
                        uploadChunkIfNeeded(
                            metadata = metadata,
                            chunkIndex = chunkIndex,
                            isLastChunk = chunkIndex == lastChunkIndex
                        )
                    }
                }
            }.awaitAll().sortedBy { it.chunkIndex }
        }
        uploadBackend.finalizeFileUploadedInChunks(transfer.id, metadata.uuid, etags)
        metadata.isUploadFinalized = true
    }

    private suspend fun uploadChunkIfNeeded(metadata: FileToUploadMetaData, chunkIndex: Int, isLastChunk: Boolean): ChunkEtag {
        val fileUuid = metadata.uuid
        when (val etag = metadata.chunksEtags[chunkIndex]) {
            null -> {}
            else -> {
                log(UploadLogLevel.DEBUG, "skipping chunk #$chunkIndex since it's already been uploaded (file $fileUuid)")
                return etag
            }
        }

        val chunkSize = metadata.chunkConfig.fileChunkSize
        val totalFileSize = metadata.file.size
        val chunkedContent = metadata.file.openChunkContent(
            chunkSize * chunkIndex,
            if (isLastChunk) {
                (totalFileSize % chunkSize).let { if (it == 0L) chunkSize else it }
            } else {
                chunkSize
            }
        )
        val etag = withRetries { isRetrying ->
            if (isRetrying) {
                val etag = metadata.chunksEtags[chunkIndex]
                if (etag != null) {
                    log(UploadLogLevel.DEBUG, "no need to retry")
                    log(UploadLogLevel.DEBUG, "skipping chunk #$chunkIndex since it's already been uploaded (file $fileUuid)")
                    return etag
                }
            }
            log(UploadLogLevel.INFO, "Uploading chunk #$chunkIndex of $fileUuid")
            uploadChunk(
                fileUUID = fileUuid,
                chunkIndex = chunkIndex,
                data = chunkedContent
            )
        }
        metadata.chunksEtags[chunkIndex] = etag
        return etag
    }

    private suspend inline fun <R> withRetries(block: (isRetrying: Boolean) -> R): R {
        val maxGiveUpDelay = 40.seconds
        val maxDelayBetweenRetries = 10.seconds
        val minDelayBetweenRetries = 500.milliseconds
        val attemptTimeMark = TimeSource.Monotonic.markNow()
        var attemptNumber = 0
        while (true) {
            try {
                attemptNumber++
                return block(attemptNumber > 1)
            } catch (e: NetworkException) {
                val timeUntilGiveUp = maxGiveUpDelay - attemptTimeMark.elapsedNow()
                val retryIn = (minDelayBetweenRetries * attemptNumber).coerceAtMost(maxDelayBetweenRetries)
                if (retryIn > timeUntilGiveUp) throw e
                delay(retryIn)
            }
        }
    }

    private suspend fun uploadChunk(
        fileUUID: String,
        chunkIndex: Int,
        data: OutgoingContent.WriteChannelContent,
    ): ChunkEtag {
        var oldBytesSentTotal = 0L
        try {
            val chunkNumber = chunkIndex + 1
            val etag = uploadBackend.uploadFileChunk(
                transferId = transfer.id,
                fileId = fileUUID,
                chunkIndex = chunkNumber,
                data = data,
                onUpload = { bytesSentTotal, _ ->
                    val bytesJustSent = bytesSentTotal - oldBytesSentTotal
                    oldBytesSentTotal = bytesSentTotal
                    uploadedBytes += bytesJustSent
                    uploadedBytesUpdates.tryEmit(Unit)
                }
            )
            return ChunkEtag(etag, chunkNumber)
        } catch (t: Throwable) {
            log(UploadLogLevel.WARN, "Chunk upload failed for chunk #${chunkIndex + 1} of $fileUUID", t)
            uploadedBytes -= oldBytesSentTotal
            uploadedBytesUpdates.tryEmit(Unit)
            throw t
        }
    }

    private fun log(level: UploadLogLevel, message: String, throwable: Throwable? = null) {
        logger?.log(level, message, throwable)
    }
}
