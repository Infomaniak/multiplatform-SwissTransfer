/*
 * Infomaniak SwissTransfer - Multiplatform
 * Copyright (C) 2026 Infomaniak Network SA
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */
package com.infomaniak.multiplatform_swisstransfer.upload

import com.infomaniak.multiplatform_swisstransfer.common.exceptions.UnknownException
import com.infomaniak.multiplatform_swisstransfer.common.interfaces.upload.UploadSessionRequest
import com.infomaniak.multiplatform_swisstransfer.network.models.transfer.v2.TransferApi
import com.infomaniak.multiplatform_swisstransfer.network.models.upload.request.v2.ChunkEtag
import com.infomaniak.multiplatform_swisstransfer.network.models.upload.request.v2.CreateTransfer
import com.infomaniak.multiplatform_swisstransfer.network.models.upload.request.v2.TransferFile
import com.infomaniak.multiplatform_swisstransfer.network.models.upload.request.v2.email.CreateValidationRequest
import com.infomaniak.multiplatform_swisstransfer.network.models.upload.request.v2.email.EmailValidationRequest
import com.infomaniak.multiplatform_swisstransfer.network.repositories.UploadV2Repository
import io.ktor.http.content.OutgoingContent

class UploadV2Client(private val repository: UploadV2Repository) : ChunkedUploadBackend {

    suspend fun createEmailValidationRequest(email: String, languageCode: String): EmailValidationRequest =
        repository.createEmailValidationRequest(
            CreateValidationRequest(email = email, language = languageCode)
        )

    suspend fun validateEmailWithCode(validationId: String, code: String) =
        repository.validateEmailWithCode(validationId, code)

    suspend fun resendValidationEmail(validationId: String): EmailValidationRequest? =
        repository.resendValidationEmail(validationId)

    suspend fun prepareTransfer(
        request: UploadSessionRequest,
        emailValidationId: String?,
        attestationToken: String?,
    ): TransferApi {
        val payload = CreateTransfer(
            title = request.title,
            message = request.message,
            password = request.password,
            email = request.authorEmail.takeUnless { it.isEmpty() },
            emailValidationId = emailValidationId,
            language = request.languageCode.shortCode(),
            expiresInDays = request.validityPeriod.days,
            maxDownload = request.downloadCountLimit.value,
            files = request.filesMetadata.map {
                TransferFile(path = it.name, size = it.size, mimeType = it.mimeType)
            },
            recipients = request.recipientsEmails.toList(),
        )
        return repository.createTransfer(payload, request.organizationAccountId, attestationToken)
    }

    suspend fun createTransfer(
        payload: CreateTransfer,
        organizationAccountId: Long?,
        attestationToken: String?,
    ): TransferApi =
        repository.createTransfer(payload, organizationAccountId, attestationToken)

    fun createTransferUrl(organizationAccountId: Long?): String =
        repository.createTransferUrl(organizationAccountId)

    suspend fun getUploadFileChunkUrl(transferId: String, fileId: String, chunkIndex: Int): String =
        repository.getPresignedUploadChunkUrl(transferId, fileId, chunkIndex).url

    override suspend fun uploadFileChunk(
        transferId: String,
        fileId: String,
        chunkIndex: Int,
        data: OutgoingContent.WriteChannelContent,
        onUpload: suspend (bytesSentTotal: Long, chunkSize: Long) -> Unit,
    ): String {
        val cephUrl = getUploadFileChunkUrl(transferId = transferId, fileId = fileId, chunkIndex = chunkIndex)
        return uploadFileChunk(
            cephUrl = cephUrl,
            data = data,
            onUpload = onUpload,
        ) ?: throw UnknownException(Exception("No etag returned. Uncaught unsuccessful response?"))
    }

    suspend fun uploadFileChunk(
        cephUrl: String,
        data: OutgoingContent.WriteChannelContent,
        onUpload: suspend (bytesSentTotal: Long, chunkSize: Long) -> Unit,
    ): String? = repository.uploadChunkToEtag(cephUrl, data, onUpload)

    override suspend fun finalizeFileUploadedInChunks(
        transferId: String,
        fileId: String,
        etags: List<ChunkEtag>,
    ) {
        val succeeded = repository.finalizeTransferFile(transferId, fileId, etags)
        if (!succeeded) {
            throw UnknownException(Exception("Unknown error while finalizing the file with id $fileId in transfer $transferId"))
        }
    }

    suspend fun getUploadFileUrl(transferId: String, fileId: String): String =
        repository.getPresignedUploadUrl(transferId, fileId).url

    suspend fun uploadFile(
        cephUrl: String,
        data: OutgoingContent.WriteChannelContent,
        onUpload: suspend (bytesSentTotal: Long, chunkSize: Long) -> Unit,
    ) = repository.uploadFile(cephUrl, data, onUpload)

    suspend fun cancelTransfer(
        transferId: String,
        organizationAccountId: Long?,
        failed: Boolean,
    ): Boolean = if (failed) {
        repository.markTransferAsFailed(transferId, organizationAccountId)
    } else {
        repository.cancelTransfer(transferId, organizationAccountId)
    }

    override suspend fun finalizeTransferAndGetLinkUuid(
        transferId: String,
        organizationAccountId: Long?,
    ): String = repository.finalizeTransferAndGetLinkUuid(transferId, organizationAccountId)
}
