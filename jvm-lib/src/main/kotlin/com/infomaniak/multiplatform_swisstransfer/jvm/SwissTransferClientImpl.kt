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
package com.infomaniak.multiplatform_swisstransfer.jvm

import com.infomaniak.multiplatform_swisstransfer.common.interfaces.CrashReportInterface
import com.infomaniak.multiplatform_swisstransfer.common.interfaces.upload.FileToUploadMetadata
import com.infomaniak.multiplatform_swisstransfer.common.interfaces.upload.UploadSessionRequest
import com.infomaniak.multiplatform_swisstransfer.common.models.EmailLanguage
import com.infomaniak.multiplatform_swisstransfer.common.utils.ApiEnvironment
import com.infomaniak.multiplatform_swisstransfer.jvm.models.CompletedTransfer
import com.infomaniak.multiplatform_swisstransfer.jvm.models.EmailValidationSession
import com.infomaniak.multiplatform_swisstransfer.jvm.models.TransferUploadOptions
import com.infomaniak.multiplatform_swisstransfer.jvm.models.UploadAuth
import com.infomaniak.multiplatform_swisstransfer.jvm.models.UploadFileInput
import com.infomaniak.multiplatform_swisstransfer.jvm.models.UploadProgress
import com.infomaniak.multiplatform_swisstransfer.network.ApiClientProvider
import com.infomaniak.multiplatform_swisstransfer.network.UnauthorizedHandler
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.UploadErrorsException
import com.infomaniak.multiplatform_swisstransfer.network.models.transfer.v2.TransferApi
import com.infomaniak.multiplatform_swisstransfer.network.repositories.UploadV2Repository
import com.infomaniak.multiplatform_swisstransfer.network.utils.SharedApiV2Routes
import com.infomaniak.multiplatform_swisstransfer.upload.FileChunkSizeManager
import com.infomaniak.multiplatform_swisstransfer.upload.FileUploadSource
import com.infomaniak.multiplatform_swisstransfer.upload.TransferUploaderV2
import com.infomaniak.multiplatform_swisstransfer.upload.UploadLogger
import com.infomaniak.multiplatform_swisstransfer.upload.UploadV2Client
import com.infomaniak.multiplatform_swisstransfer.upload.toOutgoingContent
import io.ktor.client.engine.HttpClientEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.collections.sumOf

internal class SwissTransferClientImpl(
    private val environment: ApiEnvironment,
    userAgent: String,
    engine: HttpClientEngine,
    crashReport: CrashReportInterface?,
    unauthorizedHandler: UnauthorizedHandler?,
    private val fileChunkSizeManager: FileChunkSizeManager,
    private val logger: UploadLogger?,
) : SwissTransferClient() {

    private val apiClientProvider = ApiClientProvider(
        engine = engine,
        userAgent = userAgent,
        crashReport = crashReport,
        unauthorizedHandler = unauthorizedHandler,
    )

    private val validatedEmailIdsByEmail = ConcurrentHashMap<String, String>()

    override suspend fun upload(
        files: List<UploadFileInput>,
        auth: UploadAuth,
        options: TransferUploadOptions,
        onProgress: (UploadProgress) -> Unit,
    ): CompletedTransfer {
        require(files.isNotEmpty()) { "At least one file must be provided for upload." }

        val preparedFiles = withContext(Dispatchers.IO) {
            files.map { input ->
                require(Files.isRegularFile(input.path)) { "File does not exist or is not a regular file: ${input.path}" }
                val size = Files.size(input.path)
                val mimeType = input.mimeType ?: Files.probeContentType(input.path) ?: DEFAULT_MIME_TYPE
                PreparedFile(
                    metadata = FileToUploadMetadata(name = input.name, size = size, mimeType = mimeType),
                    source = FileUploadSource(
                        size = size,
                        openChunkContent = { offset, length -> input.path.toOutgoingContent(offset, length) },
                    ),
                )
            }
        }

        val totalSize = preparedFiles.sumOf { it.metadata.size }
        val organizationAccountId = (auth as? UploadAuth.Connected)?.organizationAccountId
        val authorEmail = (auth as? UploadAuth.Guest)?.authorEmail.orEmpty()

        val request = UploadSessionRequest(
            validityPeriod = options.validityPeriod,
            authorEmail = authorEmail,
            password = options.password,
            title = options.title,
            message = options.message,
            sizeOfUpload = totalSize,
            downloadCountLimit = options.downloadCountLimit,
            filesCount = preparedFiles.size,
            languageCode = options.language,
            filesMetadata = preparedFiles.map { it.metadata },
            recipientsEmails = options.recipientsEmails,
            organizationAccountId = organizationAccountId,
        )

        val tokenProvider: () -> String? = when (auth) {
            is UploadAuth.Connected -> auth.bearerToken
            is UploadAuth.Guest -> { -> null }
        }
        val uploadClient = UploadV2Client(
            UploadV2Repository(
                apiClientProvider = apiClientProvider,
                environment = environment,
                token = tokenProvider,
            )
        )

        val transfer = prepareTransfer(uploadClient, request, auth, options.language)

        val uploader = TransferUploaderV2(
            files = preparedFiles.map { it.source },
            uploadBackend = uploadClient,
            transfer = transfer,
            organizationAccountId = organizationAccountId,
            fileChunkSizeManager = fileChunkSizeManager,
            logger = logger,
        )

        val result = uploader.uploadRemainderOrThrow { uploadedBytes ->
            onProgress(UploadProgress(uploadedBytes = uploadedBytes, totalBytes = totalSize))
        }

        return CompletedTransfer(
            transferId = result.transferId,
            linkId = result.linkId,
            shareUrl = SharedApiV2Routes.shareTransfer(environment, result.linkId),
        )
    }

    private suspend fun prepareTransfer(
        uploadClient: UploadV2Client,
        request: UploadSessionRequest,
        auth: UploadAuth,
        language: EmailLanguage,
    ): TransferApi = when (auth) {
        is UploadAuth.Connected -> uploadClient.prepareTransfer(
            request = request,
            emailValidationId = null,
            attestationToken = null,
        )
        is UploadAuth.Guest -> {
            val existingValidationId = validatedEmailIdsByEmail[auth.authorEmail]
            val validationId = existingValidationId ?: validateGuestEmail(uploadClient, auth, language)
            try {
                uploadClient.prepareTransfer(
                    request = request,
                    emailValidationId = validationId,
                    attestationToken = null,
                )
            } catch (e: UploadErrorsException.EmailValidationRequired) {
                if (existingValidationId == null) throw e
                validatedEmailIdsByEmail.remove(auth.authorEmail, existingValidationId)
                val freshValidationId = validateGuestEmail(uploadClient, auth, language)
                uploadClient.prepareTransfer(
                    request = request,
                    emailValidationId = freshValidationId,
                    attestationToken = null,
                )
            }
        }
    }

    private suspend fun validateGuestEmail(
        uploadClient: UploadV2Client,
        auth: UploadAuth.Guest,
        language: EmailLanguage,
    ): String {
        val validationRequest = uploadClient.createEmailValidationRequest(
            email = auth.authorEmail,
            languageCode = language.shortCode(),
        )
        var alreadyValidated = false
        val session = object : EmailValidationSession {
            override val email: String = auth.authorEmail
            override val validationId: String = validationRequest.id

            override suspend fun resendCode(): Boolean {
                val resent = uploadClient.resendValidationEmail(validationRequest.id) != null
                if (!resent) alreadyValidated = true
                return resent
            }
        }
        val code = auth.onEmailValidationCodeRequired(session)
        if (!alreadyValidated) {
            uploadClient.validateEmailWithCode(validationId = validationRequest.id, code = code)
        }
        validatedEmailIdsByEmail[auth.authorEmail] = validationRequest.id
        return validationRequest.id
    }

    override fun onClose() {
        apiClientProvider.httpClient.close()
        apiClientProvider.httpClient.engine.close()
    }

    private class PreparedFile(
        val metadata: FileToUploadMetadata,
        val source: FileUploadSource,
    )

    companion object {
        private const val DEFAULT_MIME_TYPE = "application/octet-stream"
    }
}
