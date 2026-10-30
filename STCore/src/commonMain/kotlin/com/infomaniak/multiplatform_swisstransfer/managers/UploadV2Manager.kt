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
@file:OptIn(ExperimentalContracts::class)

package com.infomaniak.multiplatform_swisstransfer.managers

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import androidx.sqlite.SQLiteException
import com.infomaniak.multiplatform_swisstransfer.AttestationTokenGenerator
import com.infomaniak.multiplatform_swisstransfer.common.exceptions.UnknownException
import com.infomaniak.multiplatform_swisstransfer.common.interfaces.upload.UploadSessionRequest
import com.infomaniak.multiplatform_swisstransfer.common.models.TransferDirection
import com.infomaniak.multiplatform_swisstransfer.common.models.TransferStatus
import com.infomaniak.multiplatform_swisstransfer.data.EmailValidation
import com.infomaniak.multiplatform_swisstransfer.data.STUser
import com.infomaniak.multiplatform_swisstransfer.database.AppDatabase
import com.infomaniak.multiplatform_swisstransfer.database.dao.EmailValidationsDao
import com.infomaniak.multiplatform_swisstransfer.database.dao.TransferDao
import com.infomaniak.multiplatform_swisstransfer.database.models.EmailValidationDB
import com.infomaniak.multiplatform_swisstransfer.database.models.transfers.v2.TransferDB
import com.infomaniak.multiplatform_swisstransfer.database.utils.FileUtilsForApiV2
import com.infomaniak.multiplatform_swisstransfer.mappers.toEmailValidation
import com.infomaniak.multiplatform_swisstransfer.mappers.toTransferDB
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.ApiException.ApiV2ErrorException
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.ApiException.UnexpectedApiErrorFormatException
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.EmailValidationException
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.NetworkException
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.TooManyRequestException
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.UnauthorizedException
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.UploadErrorsException
import com.infomaniak.multiplatform_swisstransfer.network.models.transfer.v2.TransferApi
import com.infomaniak.multiplatform_swisstransfer.network.models.upload.request.v2.BatchPresignedUrlRequest
import com.infomaniak.multiplatform_swisstransfer.network.models.upload.request.v2.ChunkEtag
import com.infomaniak.multiplatform_swisstransfer.network.models.upload.request.v2.CreateTransfer
import com.infomaniak.multiplatform_swisstransfer.network.models.upload.request.v2.TransferFile
import com.infomaniak.multiplatform_swisstransfer.network.models.upload.response.v2.BatchPresignedUrlResponse
import com.infomaniak.multiplatform_swisstransfer.network.models.upload.request.v2.email.CreateValidationRequest
import com.infomaniak.multiplatform_swisstransfer.network.repositories.UploadV2Repository
import com.infomaniak.multiplatform_swisstransfer.utils.EmailLanguageUtils
import io.ktor.http.content.OutgoingContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlin.contracts.ExperimentalContracts
import kotlin.contracts.InvocationKind
import kotlin.contracts.contract
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * Manages upload operations for SwissTransfer.
 *
 * This class handles the initialization, progress, and completion of uploads,
 * interacting with the database and the network repository.
 *
 * @property accountManager A manager used to orchestrate Accounts operations.
 * @property uploadRepository The repository for interacting with the SwissTransfer API for uploads.
 * @property appDatabase The provider for managing Room database operations.
 * @property transferDao The DAO for performing database operations on transfers.
 */
class UploadV2Manager(
    private val accountManager: AccountManager,
    private val uploadRepository: UploadV2Repository,
    private val emailLanguageUtils: EmailLanguageUtils,
    private val appDatabase: AppDatabase,
    private val transferDao: TransferDao,
    private val emailValidationsDao: EmailValidationsDao,
    private val attestationTokenManager: AttestationTokenManager,
) {

    private fun requireCurrentUserId(): Long {
        return accountManager.currentUser?.id ?: throw UnknownException(Exception("No user logged in"))
    }

    @Throws(CancellationException::class, SerializationException::class)
    suspend fun encodeSessionRequest(request: UploadSessionRequest): String = withContext(Dispatchers.Default) {
        Json.encodeToString(request)
    }

    @Throws(
        CancellationException::class,
        SerializationException::class,
        IllegalArgumentException::class,
    )
    suspend fun decodeSessionRequest(encodedString: String): UploadSessionRequest = withContext(Dispatchers.Default) {
        Json.decodeFromString(encodedString)
    }

    fun emailValidationStatus(email: String): Flow<EmailValidation?> {
        return emailValidationsDao.getEmailValidationFlow(email).map { it?.toEmailValidation() }
    }

    @Throws(
        CancellationException::class,
        ApiV2ErrorException::class,
        NetworkException::class,
        UnexpectedApiErrorFormatException::class,
        UnknownException::class,
        UnauthorizedException::class,
        TooManyRequestException::class,
        SQLiteException::class,
        RuntimeException::class,
    )
    @OptIn(ExperimentalTime::class)
    suspend fun prepareEmailValidationRequest(email: String): Unit = withContext(Dispatchers.Default) {
        val existingValidation = emailValidationsDao.getEmailValidation(email)
        if (existingValidation != null) {
            val codeExpiration = existingValidation.lastSentCodeExpirationTimestampSeconds?.let { Instant.fromEpochSeconds(it) }
            if (codeExpiration != null) {
                val expired = Clock.System.now() > codeExpiration
                if (expired) resendValidationEmail(existingValidation.id)
                return@withContext
            }
            // If there's no expiration, it means the previously valid email validation has been revoked,
            // so we proceed to replacing it with a new validation (though it might fail too).
        }
        val language = emailLanguageUtils.getEmailLanguageFromLocale()
        val body = CreateValidationRequest(email = email, language = language.shortCode())
        val response = uploadRepository.createEmailValidationRequest(body)
        val pendingValidation = EmailValidationDB(
            email = email,
            id = response.id,
            lastSentCodeExpirationTimestampSeconds = response.tokenExpiryUtcTimestampSeconds,
        )
        emailValidationsDao.upsertEmailValidation(pendingValidation)
    }

    /**
     * @throws NoSuchElementException if there's no pending validation
     */
    @Throws(
        CancellationException::class,
        ApiV2ErrorException::class,
        NetworkException::class,
        UnexpectedApiErrorFormatException::class,
        UnknownException::class,
        UnauthorizedException::class,
        TooManyRequestException::class,
        SQLiteException::class,
        EmailValidationException::class,
        NoSuchElementException::class,
        RuntimeException::class,
    )
    suspend fun validateEmailWithCode(email: String, code: String): Unit = withContext(Dispatchers.Default) {
        val validation = emailValidationsDao.getEmailValidation(email)
            ?: throw NoSuchElementException("No pending validation found in the database for the given email")
        uploadRepository.validateEmailWithCode(validationId = validation.id, code = code)
        emailValidationsDao.markAsValidated(validationId = validation.id)
    }

    /**
     * ##IMPORTANT:
     *
     * If you need to trigger something before anything is saved in the database, use the overload that takes the
     * `onSent` callback.
     *
     * @return Returns `false` if the email is already validated.
     * Note that in this latter case, the email will be marked as validated in the DB before returning.
     */
    @Throws(
        CancellationException::class,
        NetworkException::class,
        ApiV2ErrorException::class,
        UnexpectedApiErrorFormatException::class,
        UnknownException::class,
        UnauthorizedException::class,
        TooManyRequestException::class,
        SQLiteException::class,
        RuntimeException::class,
        EmailValidationException.TooManyAttempts::class,
        UploadErrorsException.NotFoundException::class,
    )
    suspend fun resendValidationEmail(validationId: String): Boolean {
        val wasEmailSent: Boolean
        resendValidationEmail(validationId, onSent = { wasEmailSent = it })
        return wasEmailSent
    }

    /**
     * @param onSent Is run on `Dispatchers.Default`. It passes `false` if the email is already validated,
     * `true` if a new validation email was sent.
     * Designed for telling the user the email was sent before the database is written to and [emailValidationStatus]
     * emits a new value (which leads to cancellation when listened with `xxxLatest` operators).
     */
    @Throws(
        CancellationException::class,
        NetworkException::class,
        ApiV2ErrorException::class,
        UnexpectedApiErrorFormatException::class,
        UnknownException::class,
        UnauthorizedException::class,
        TooManyRequestException::class,
        SQLiteException::class,
        RuntimeException::class,
        EmailValidationException.TooManyAttempts::class,
        UploadErrorsException.NotFoundException::class,
    )
    suspend fun resendValidationEmail(validationId: String, onSent: (emailWasSent: Boolean) -> Unit) {
        contract { callsInPlace(onSent, InvocationKind.EXACTLY_ONCE) }
        return withContext(Dispatchers.Default) {
            val updatedValidationRequest = uploadRepository.resendValidationEmail(validationId)?.also {
                check(it.id == validationId) { "The backend broke its contract of reusing the same validation id!" }
            }
            // We call onSent right after the backend response purposefully.
            // The UI should allow entering the code even in the (very) unlikely case of the database update not getting through.
            onSent(updatedValidationRequest != null)
            when (updatedValidationRequest) {
                null -> emailValidationsDao.markAsValidated(validationId = validationId)
                else -> emailValidationsDao.updatePendingValidation(
                    validationId = validationId,
                    lastSentCodeExpirationTimestampSeconds = updatedValidationRequest.tokenExpiryUtcTimestampSeconds
                )
            }
        }
    }

    /**
     * Prepare a transfer to be uploaded.
     *
     * @return The [TransferApi] object to use for [uploadFileChunk] and [uploadFile],
     * or [getUploadFileChunkUrl] and [getUploadFileUrl]
     *
     * @throws NetworkException If there is a network error.
     * @throws ApiV2ErrorException If there is a general API error.
     * @throws UnexpectedApiErrorFormatException If the API error format is unexpected.
     * @throws UnknownException If an unknown error occurs.
     * @throws UnauthorizedException If the request is unauthorized.
     * @throws TooManyRequestException If too many requests have been made.
     * @throws CancellationException If the operation is cancelled.
     * @throws UploadErrorsException.NotFoundException If the transfer is not found.
     * @throws UploadErrorsException.TransferExpired If the transfer has expired.
     * @throws UploadErrorsException.TransferCancelled If the transfer has been cancelled.
     * @throws UploadErrorsException.TransferFailed If the transfer has failed.
     */
    @Throws(
        CancellationException::class,
        ApiV2ErrorException::class,
        NetworkException::class,
        UnexpectedApiErrorFormatException::class,
        UnknownException::class,
        UnauthorizedException::class,
        TooManyRequestException::class,
        SQLiteException::class,
        RuntimeException::class,
        UploadErrorsException.NotFoundException::class,
        UploadErrorsException.TransferExpired::class,
        UploadErrorsException.TransferCancelled::class,
        UploadErrorsException.TransferFailed::class,
        UploadErrorsException.EmailValidationRequired::class,
    )
    suspend fun prepareTransfer(
        request: UploadSessionRequest,
        attestationTokenGenerator: AttestationTokenGenerator,
    ): TransferApi = withContext(Dispatchers.Default) {
        val emailAndAppValidationRequired = accountManager.currentUser is STUser.GuestUser
        if (emailAndAppValidationRequired) require(request.authorEmail.isNotEmpty())
        val authorEmail = request.authorEmail.takeUnless { it.isEmpty() }
        val emailValidationId: String? = authorEmail?.let { email ->
            emailValidationsDao.getEmailValidation(email = email)?.takeIf { it.isValidated }?.id
        }
        if (emailAndAppValidationRequired && emailValidationId == null) {
            throw UploadErrorsException.EmailValidationRequired(requestContextId = "")
        }

        val userId = requireCurrentUserId()
        transferDao.deleteAnyPendingTransfer(userId)

        val transferCreationPayload = CreateTransfer(
            title = request.title,
            message = request.message,
            password = request.password,
            email = authorEmail,
            emailValidationId = emailValidationId,
            language = request.languageCode.shortCode(),
            expiresInDays = request.validityPeriod.days,
            maxDownload = request.downloadCountLimit.value,
            files = request.filesMetadata.map {
                TransferFile(
                    path = it.name,
                    size = it.size,
                    mimeType = it.mimeType
                )
            },
            recipients = request.recipientsEmails.toList()
        )
        val apiTransfer: TransferApi = try {
            val attestationToken: String? = if (emailAndAppValidationRequired) attestationTokenManager.getAttestationToken() else null
            uploadRepository.createTransfer(transferCreationPayload, request.organizationAccountId, attestationToken)
        } catch (_: UploadErrorsException.InvalidAttestationTokenException) {
            val attestationToken: String = attestationTokenGenerator.generateAttestationToken(
                targetUrl = uploadRepository.createTransferUrl(organizationAccountId = request.organizationAccountId)
            ).also {
                attestationTokenManager.setAttestationToken(it)
            }
            // `createTransfer` might throw an `InvalidAttestationTokenException` again,
            // but in that case, it means the new token returned by the backend was bad,
            // so we let it propagate (but this should never happen, realistically).
            uploadRepository.createTransfer(transferCreationPayload, request.organizationAccountId, attestationToken)
        }
        val transferToPersist = apiTransfer.toTransferDB(
            direction = TransferDirection.SENT,
            linkId = null,
            userOwnerId = userId,
            organizationAccountId = request.organizationAccountId,
            password = transferCreationPayload.password,
            status = TransferStatus.PENDING_UPLOAD,
        )
        val filesToInsert = FileUtilsForApiV2.getFileDbTree(
            transferId = apiTransfer.id,
            files = apiTransfer.files
        )
        appDatabase.useWriterConnection {
            it.immediateTransaction {
                transferDao.upsertTransfer(transferToPersist)
                filesToInsert.forEach { file -> transferDao.upsertFile(file) }
            }
        }
        apiTransfer
    }

    /**
     * Returns a transfer previously created through [prepareTransfer], that hasn't been finalized yet.
     *
     * @throws UnknownException If no user is logged in.
     * @throws CancellationException If the operation is canceled.
     */
    @Throws(CancellationException::class, UnknownException::class)
    suspend fun getPendingTransferIfAny(): TransferDB? {
        val userId = requireCurrentUserId()
        return transferDao.getPendingTransfer(userId)
    }

    /**
     * Uploads a chunk of data for a file in a given transfer.
     *
     * @param transferId The id of the transfer created in [prepareTransfer].
     * @param fileId The id of the file being uploaded.
     * @param chunkIndex The index of the chunk being uploaded.
     * @param data The chunk data to upload.
     *
     * @return The etag of the uploaded chunk.
     *
     * @throws NetworkException If there is a network error.
     * @throws ApiV2ErrorException If there is a general API error.
     * @throws UnexpectedApiErrorFormatException If the API error format is unexpected.
     * @throws UnknownException If an unknown error occurs.
     * @throws UnauthorizedException If the request is unauthorized.
     * @throws TooManyRequestException If too many requests have been made.
     * @throws UploadErrorsException.NotFoundException If the transfer is not found.
     * @throws UploadErrorsException.TransferExpired If the transfer has expired.
     * @throws UploadErrorsException.TransferCancelled If the transfer has been cancelled.
     * @throws UploadErrorsException.TransferFailed If the transfer has failed.
     * @throws CancellationException If the operation is cancelled.
     */
    @Throws(
        CancellationException::class,
        NetworkException::class,
        ApiV2ErrorException::class,
        UnexpectedApiErrorFormatException::class,
        UnknownException::class,
        UnauthorizedException::class,
        TooManyRequestException::class,
        UploadErrorsException.NotFoundException::class,
        UploadErrorsException.TransferExpired::class,
        UploadErrorsException.TransferCancelled::class,
        UploadErrorsException.TransferFailed::class,
    )
    suspend fun uploadFileChunk(
        transferId: String,
        fileId: String,
        chunkIndex: Int,
        data: OutgoingContent.WriteChannelContent,
        onUpload: suspend (bytesSentTotal: Long, chunkSize: Long) -> Unit,
    ): String = withContext(Dispatchers.Default) {
        val cephUrl = getUploadFileChunkUrl(transferId = transferId, fileId = fileId, chunkIndex = chunkIndex)
        uploadRepository.uploadChunkToEtag(
            cephUrl = cephUrl,
            data = data,
            onUpload = onUpload,
        ) ?: throw UnknownException(Exception("No etag returned. Uncaught unsuccessful response?"))
    }

    /**
     * Returns the url where to upload a chunk of data for a file in a given transfer.
     *
     * @param transferId The id of the transfer created in [prepareTransfer].
     * @param fileId The UUID of the file to upload.
     * @param chunkIndex The index of the chunk to upload.
     *
     * @return The target url
     *
     * @throws NetworkException If there is a network error.
     * @throws ApiV2ErrorException If there is a general API error.
     * @throws UnexpectedApiErrorFormatException If the API error format is unexpected.
     * @throws UnknownException If an unknown error occurs.
     * @throws UnauthorizedException If the request is unauthorized.
     * @throws TooManyRequestException If too many requests have been made.
     * @throws UploadErrorsException.NotFoundException If the transfer is not found.
     * @throws UploadErrorsException.TransferExpired If the transfer has expired.
     * @throws UploadErrorsException.TransferCancelled If the transfer has been cancelled.
     * @throws UploadErrorsException.TransferFailed If the transfer has failed.
     * @throws CancellationException If the operation is cancelled.
     */
    @Throws(
        CancellationException::class,
        NetworkException::class,
        ApiV2ErrorException::class,
        UnexpectedApiErrorFormatException::class,
        UnknownException::class,
        UnauthorizedException::class,
        TooManyRequestException::class,
        UploadErrorsException.NotFoundException::class,
        UploadErrorsException.TransferExpired::class,
        UploadErrorsException.TransferCancelled::class,
        UploadErrorsException.TransferFailed::class,
    )
    suspend fun getUploadFileChunkUrl(
        transferId: String,
        fileId: String,
        chunkIndex: Int,
    ): String = uploadRepository.getPresignedUploadChunkUrl(
        transferId = transferId,
        fileId = fileId,
        chunkIndex = chunkIndex
    ).url

    /**
     * Finalizes a file after all its chunks have successfully been uploaded.
     *
     * @param transferId The id of the transfer created in [prepareTransfer].
     * @param fileId The id of the file to upload.
     * @param etags The etags from the previously uploaded chunks, returned by [uploadFileChunk],
     * or the completion of the url returned by [getUploadFileChunkUrl].
     *
     * @throws NetworkException If there is a network error.
     * @throws ApiV2ErrorException If there is a general API error.
     * @throws UnexpectedApiErrorFormatException If the API error format is unexpected.
     * @throws UnknownException If an unknown error occurs.
     * @throws UnauthorizedException If the request is unauthorized.
     * @throws TooManyRequestException If too many requests have been made.
     * @throws UploadErrorsException.NotFoundException If the transfer is not found.
     * @throws UploadErrorsException.TransferExpired If the transfer has expired.
     * @throws UploadErrorsException.TransferCancelled If the transfer has been cancelled.
     * @throws UploadErrorsException.TransferFailed If the transfer has failed.
     * @throws CancellationException If the operation is cancelled.
     */
    @Throws(
        CancellationException::class,
        NetworkException::class,
        ApiV2ErrorException::class,
        UnexpectedApiErrorFormatException::class,
        UnknownException::class,
        UnauthorizedException::class,
        TooManyRequestException::class,
        UploadErrorsException.NotFoundException::class,
        UploadErrorsException.TransferExpired::class,
        UploadErrorsException.TransferCancelled::class,
        UploadErrorsException.TransferFailed::class,
    )
    suspend fun finalizeFileUploadedInChunks(
        transferId: String,
        fileId: String,
        etags: List<ChunkEtag>,
    ) {
        val succeeded = uploadRepository.finalizeTransferFile(
            transferId = transferId,
            fileId = fileId,
            etags = etags,
        )
        if (!succeeded) {
            throw UnknownException(Exception("Unknown error while finalizing the file with id $fileId in transfer $transferId"))
        }
    }

    /**
     * Finalizes a file uploaded directly without chunks.
     * @param transferId The id of the transfer created in [prepareTransfer].
     * @param fileId The id of the file being uploaded.
     *
     * @throws NetworkException If there is a network error.
     * @throws ApiV2ErrorException If there is a general API error.
     * @throws UnexpectedApiErrorFormatException If the API error format is unexpected.
     * @throws UnknownException If an unknown error occurs.
     * @throws UnauthorizedException If the request is unauthorized.
     * @throws TooManyRequestException If too many requests have been made.
     * @throws UploadErrorsException.NotFoundException If the transfer is not found.
     * @throws UploadErrorsException.TransferExpired If the transfer has expired.
     * @throws UploadErrorsException.TransferCancelled If the transfer has been cancelled.
     * @throws UploadErrorsException.TransferFailed If the transfer has failed.
     * @throws CancellationException If the operation is cancelled.
     */
    @Throws(
        CancellationException::class,
        NetworkException::class,
        ApiV2ErrorException::class,
        UnexpectedApiErrorFormatException::class,
        UnknownException::class,
        UnauthorizedException::class,
        TooManyRequestException::class,
        UploadErrorsException.NotFoundException::class,
        UploadErrorsException.TransferExpired::class,
        UploadErrorsException.TransferCancelled::class,
        UploadErrorsException.TransferFailed::class,
    )
    suspend fun finalizeDirectFileUploaded(
        transferId: String,
        fileId: String,
    ) {
        finalizeFileUploadedInChunks(transferId, fileId, etags = emptyList())
    }

    /**
     * Uploads all the data of a file in a given transfer.
     *
     * @param transferId The id of the transfer created in [prepareTransfer].
     * @param fileId The id of the file being uploaded.
     * @param data The chunk data to upload.
     *
     * @throws NetworkException If there is a network error.
     * @throws ApiV2ErrorException If there is a general API error.
     * @throws UnexpectedApiErrorFormatException If the API error format is unexpected.
     * @throws UnknownException If an unknown error occurs.
     * @throws UnauthorizedException If the request is unauthorized.
     * @throws TooManyRequestException If too many requests have been made.
     * @throws UploadErrorsException.NotFoundException If the transfer is not found.
     * @throws UploadErrorsException.TransferExpired If the transfer has expired.
     * @throws UploadErrorsException.TransferCancelled If the transfer has been cancelled.
     * @throws UploadErrorsException.TransferFailed If the transfer has failed.
     * @throws CancellationException If the operation is cancelled.
     */
    @Throws(
        CancellationException::class,
        NetworkException::class,
        ApiV2ErrorException::class,
        UnexpectedApiErrorFormatException::class,
        UnknownException::class,
        UnauthorizedException::class,
        TooManyRequestException::class,
        UploadErrorsException.NotFoundException::class,
        UploadErrorsException.TransferExpired::class,
        UploadErrorsException.TransferCancelled::class,
        UploadErrorsException.TransferFailed::class,
    )
    suspend fun uploadFile(
        transferId: String,
        fileId: String,
        data: OutgoingContent.WriteChannelContent,
        onUpload: suspend (bytesSentTotal: Long, chunkSize: Long) -> Unit,
    ): Unit = withContext(Dispatchers.Default) {
        val cephUrl = getUploadFileUrl(transferId = transferId, fileId = fileId)
        uploadRepository.uploadFile(
            cephUrl = cephUrl,
            data = data,
            onUpload = onUpload,
        )
    }

    /**
     * Returns the url where to upload an entire file in a given transfer.
     *
     * @param transferId The id of the transfer created in [prepareTransfer].
     * @param fileId The id of the file to upload.
     *
     * @return The target url
     *
     * @throws NetworkException If there is a network error.
     * @throws ApiV2ErrorException If there is a general API error.
     * @throws UnexpectedApiErrorFormatException If the API error format is unexpected.
     * @throws UnknownException If an unknown error occurs.
     * @throws UnauthorizedException If the request is unauthorized.
     * @throws TooManyRequestException If too many requests have been made.
     * @throws UploadErrorsException.NotFoundException If the transfer is not found.
     * @throws UploadErrorsException.TransferExpired If the transfer has expired.
     * @throws UploadErrorsException.TransferCancelled If the transfer has been cancelled.
     * @throws UploadErrorsException.TransferFailed If the transfer has failed.
     * @throws CancellationException If the operation is cancelled.
     */
    @Throws(
        NetworkException::class,
        ApiV2ErrorException::class,
        UnexpectedApiErrorFormatException::class,
        UnknownException::class,
        UnauthorizedException::class,
        TooManyRequestException::class,
        UploadErrorsException.NotFoundException::class,
        UploadErrorsException.TransferExpired::class,
        UploadErrorsException.TransferCancelled::class,
        UploadErrorsException.TransferFailed::class,
        CancellationException::class,
    )
    suspend fun getUploadFileUrl(
        transferId: String,
        fileId: String,
    ): String = uploadRepository.getPresignedUploadUrl(
        transferId = transferId,
        fileId = fileId,
    ).url

    /**
     * Returns presigned upload URLs for a batch of files or file chunks in a given transfer.
     *
     * @param transferId The id of the transfer created in [prepareTransfer].
     * @param uploadUrlRequests The file ids and optional chunk indices to request upload URLs for.
     *
     * @return The file/chunk identifiers and their corresponding upload URLs.
     *
     * @throws NetworkException If there is a network error.
     * @throws ApiV2ErrorException If there is a general API error.
     * @throws UnexpectedApiErrorFormatException If the API error format is unexpected.
     * @throws UnknownException If an unknown error occurs.
     * @throws UnauthorizedException If the request is unauthorized.
     * @throws TooManyRequestException If too many requests have been made.
     * @throws UploadErrorsException.NotFoundException If the transfer is not found.
     * @throws UploadErrorsException.TransferExpired If the transfer has expired.
     * @throws UploadErrorsException.TransferCancelled If the transfer has been cancelled.
     * @throws UploadErrorsException.TransferFailed If the transfer has failed.
     * @throws CancellationException If the operation is cancelled.
     */
    @Throws(
        NetworkException::class,
        ApiV2ErrorException::class,
        UnexpectedApiErrorFormatException::class,
        ApiV2ErrorException::class,
        UnexpectedApiErrorFormatException::class,
        UnknownException::class,
        UnauthorizedException::class,
        TooManyRequestException::class,
        UploadErrorsException.NotFoundException::class,
        UploadErrorsException.TransferExpired::class,
        UploadErrorsException.TransferCancelled::class,
        UploadErrorsException.TransferFailed::class,
        CancellationException::class,
    )
    suspend fun getBatchPresignedUploadUrls(
        transferId: String,
        uploadUrlRequests: List<BatchPresignedUrlRequest>,
    ): List<BatchPresignedUrlResponse> = uploadRepository.getBatchPresignedUploadUrls(transferId, uploadUrlRequests)

    /**
     * Cancels an upload session and remove the transfer from the database.
     *
     * @throws NetworkException If there is a network error.
     * @throws ApiV2ErrorException If there is a general API error.
     * @throws UnexpectedApiErrorFormatException If the API error format is unexpected.
     * @throws UnknownException If an unknown error occurs.
     * @throws UnauthorizedException If the request is unauthorized.
     * @throws TooManyRequestException If too many requests have been made.
     * @throws UploadErrorsException.NotFoundException If the transfer is not found.
     * @throws UploadErrorsException.TransferExpired If the transfer has expired.
     * @throws UploadErrorsException.TransferCancelled If the transfer has been cancelled.
     * @throws UploadErrorsException.TransferFailed If the transfer has failed.
     * @throws CancellationException If the operation is cancelled.
     */
    @Throws(
        NetworkException::class,
        ApiV2ErrorException::class,
        UnexpectedApiErrorFormatException::class,
        UnknownException::class,
        UnauthorizedException::class,
        TooManyRequestException::class,
        UploadErrorsException.NotFoundException::class,
        UploadErrorsException.TransferExpired::class,
        UploadErrorsException.TransferCancelled::class,
        UploadErrorsException.TransferFailed::class,
        CancellationException::class,
    )
    suspend fun cancelTransfer(transferId: String, organizationAccountId: Long?, failed: Boolean): Boolean {
        return when (failed) {
            true -> uploadRepository.markTransferAsFailed(transferId, organizationAccountId)
            false -> uploadRepository.cancelTransfer(transferId, organizationAccountId)
        }.also { transferDao.deleteTransfer(transferId = transferId) }
    }

    /**
     * Finalizes an upload session and adds the transfer to the database.
     *
     * @see com.infomaniak.multiplatform_swisstransfer.SharedApiUrlCreator.shareTransferV2Url
     *
     * @throws NetworkException If there is a network error.
     * @throws ApiV2ErrorException If there is a general API error.
     * @throws UnexpectedApiErrorFormatException If the API error format is unexpected.
     * @throws UnknownException If an unknown error occurs.
     * @throws UnauthorizedException If the request is unauthorized.
     * @throws TooManyRequestException If too many requests have been made.
     * @throws UploadErrorsException.NotFoundException If the transfer is not found.
     * @throws UploadErrorsException.TransferExpired If the transfer has expired.
     * @throws UploadErrorsException.TransferCancelled If the transfer has been cancelled.
     * @throws UploadErrorsException.TransferFailed If the transfer has failed.
     * @throws CancellationException If the operation is cancelled.
     */
    @Throws(
        NetworkException::class,
        ApiV2ErrorException::class,
        UnexpectedApiErrorFormatException::class,
        UnknownException::class,
        UnauthorizedException::class,
        TooManyRequestException::class,
        UploadErrorsException.NotFoundException::class,
        UploadErrorsException.TransferExpired::class,
        UploadErrorsException.TransferCancelled::class,
        UploadErrorsException.TransferFailed::class,
        CancellationException::class,
    )
    suspend fun finalizeTransferAndGetLinkUuid(transferId: String, organizationAccountId: Long?): String {
        return uploadRepository.finalizeTransferAndGetLinkUuid(transferId, organizationAccountId).also {
            transferDao.markPendingTransferAsReady(transferId = transferId, linkId = it)
        }
    }
}
