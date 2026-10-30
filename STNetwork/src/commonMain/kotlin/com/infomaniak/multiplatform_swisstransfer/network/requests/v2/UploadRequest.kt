/*
 * Infomaniak SwissTransfer - Multiplatform
 * Copyright (C) 2024 Infomaniak Network SA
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
package com.infomaniak.multiplatform_swisstransfer.network.requests.v2

import com.infomaniak.multiplatform_swisstransfer.common.utils.ApiEnvironment
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.ApiException.ApiV2ErrorException
import com.infomaniak.multiplatform_swisstransfer.network.models.ApiResponseV2Success
import com.infomaniak.multiplatform_swisstransfer.network.models.transfer.v2.TransferApi
import com.infomaniak.multiplatform_swisstransfer.network.models.upload.request.v2.ChunkEtag
import com.infomaniak.multiplatform_swisstransfer.network.models.upload.request.v2.ChunkedFileUploadFinalizationPayload
import com.infomaniak.multiplatform_swisstransfer.network.models.upload.request.v2.CreateTransfer
import com.infomaniak.multiplatform_swisstransfer.network.models.upload.request.v2.UploadTransferStatus
import com.infomaniak.multiplatform_swisstransfer.network.models.upload.request.v2.email.ValidateEmailCodeBody
import com.infomaniak.multiplatform_swisstransfer.network.models.upload.request.v2.email.CreateValidationRequest
import com.infomaniak.multiplatform_swisstransfer.network.models.upload.request.v2.email.EmailValidationRequest
import com.infomaniak.multiplatform_swisstransfer.network.models.upload.request.v2.email.EmailValidationRequestStatus
import com.infomaniak.multiplatform_swisstransfer.network.models.upload.response.v2.CompletionResponse
import com.infomaniak.multiplatform_swisstransfer.network.models.upload.response.v2.PresignedUrlResponse
import com.infomaniak.multiplatform_swisstransfer.network.models.upload.request.v2.BatchPresignedUrlRequest
import com.infomaniak.multiplatform_swisstransfer.network.models.upload.request.v2.BatchPresignedUrlRequestPayload
import com.infomaniak.multiplatform_swisstransfer.network.models.upload.response.v2.BatchPresignedUrlResponse
import com.infomaniak.multiplatform_swisstransfer.network.requests.BaseRequest
import com.infomaniak.multiplatform_swisstransfer.network.utils.ApiRoutes
import com.infomaniak.multiplatform_swisstransfer.network.utils.decode
import com.infomaniak.multiplatform_swisstransfer.network.utils.longTimeout
import io.ktor.client.HttpClient
import io.ktor.client.plugins.onUpload
import io.ktor.client.plugins.retry
import io.ktor.client.request.headers
import io.ktor.client.request.patch
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.Url
import io.ktor.http.content.OutgoingContent
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.serialization.json.Json

internal class UploadRequest(
    environment: ApiEnvironment,
    json: Json,
    httpClient: HttpClient,
    token: () -> String?,
) : BaseRequest(environment, json, httpClient, token) {

    suspend fun createTransfer(
        createTransfer: CreateTransfer,
        organizationAccountId: Long?,
        attestationToken: String?,
    ): ApiResponseV2Success<TransferApi> {
        val nullableJson = Json(json) {
            explicitNulls = false
        }
        return post(
            url = createTransferUrl(organizationAccountId),
            data = nullableJson.encodeToString(createTransfer),
            appendHeaders = {
                when (attestationToken) {
                    null -> appendBearer()
                    else -> append("Ik-mobile-token", attestationToken)
                }
            }
        )
    }

    fun createTransferUrl(organizationAccountId: Long?): Url {
        return createV2Url(
            path = ApiRoutes.createTransfer(organizationAccountId = organizationAccountId)
        )
    }

    /**
     * [API online doc](https://developer.infomaniak.com/docs/api/post/1/swisstransfer/email-validations)
     */
    suspend fun createEmailValidationRequest(request: CreateValidationRequest): ApiResponseV2Success<EmailValidationRequest> {
        return post(
            url = createV2Url(ApiRoutes.emailValidations),
            data = request,
        )
    }

    /**
     * [API online doc](https://developer.infomaniak.com/docs/api/post/1/swisstransfer/email-validations/%7Buuid%7D/confirm)
     */
    suspend fun validateEmailWithCode(validationId: String, code: String): ApiResponseV2Success<Boolean> {
        return post(
            url = createV2Url(ApiRoutes.validateEmail(validationId)),
            data = ValidateEmailCodeBody(token = code),
        )
    }

    /**
     * @return Returns [EmailValidationRequest] if the re-send request was successful, `null` if the email is already validated.
     */
    suspend fun reSendValidationEmail(validationId: String): EmailValidationRequest? = try {
        post<ApiResponseV2Success<EmailValidationRequest>>(
            url = createV2Url(ApiRoutes.resendValidationEmail(validationId)),
            data = null,
        ).data
    } catch (e: ApiV2ErrorException) {
        if (e.code == "email_already_validated") null else throw e
    }

    suspend fun checkEmailValidationStatus(
        validationId: String,
        email: String,
    ): ApiResponseV2Success<EmailValidationRequestStatus> {
        return get(
            url = createV2Url(ApiRoutes.emailValidationStatus(validationId), "email" to email),
        )
    }

    /**
     * This route is used for authenticated users
     */
    suspend fun getPresignedUploadUrl(transferId: String, fileId: String): ApiResponseV2Success<PresignedUrlResponse> {
        return post(
            url = createV2Url(ApiRoutes.uploadDirectly(transferId, fileId)),
            data = null,
            appendHeaders = { appendBearer() }
        )
    }

    /**
     * This route is used for authenticated users
     */
    suspend fun getPresignedUploadChunkUrl(
        transferId: String,
        fileId: String,
        chunkIndex: Int,
    ): ApiResponseV2Success<PresignedUrlResponse> {
        return post(
            url = createV2Url(ApiRoutes.uploadChunk(transferId, fileId, chunkIndex)),
            data = null,
            appendHeaders = { appendBearer() }
        )
    }

    suspend fun getBatchPresignedUploadUrls(
        transferId: String,
        requests: List<BatchPresignedUrlRequest>,
    ): ApiResponseV2Success<List<BatchPresignedUrlResponse>> {
        val nullableJson = Json(json) { explicitNulls = false }
        return post(
            url = createV2Url(ApiRoutes.batchPresignedUploadUrls(transferId)),
            data = nullableJson.encodeToString(BatchPresignedUrlRequestPayload(requests)),
            appendHeaders = { appendBearer() }
        )
    }

    /**
     * This route is used for authenticated users
     */
    suspend fun finalizeTransferFile(transferId: String, fileId: String, etags: List<ChunkEtag>): Boolean {
        val response = httpClient.patch(createV2Url(ApiRoutes.uploadDirectly(transferId, fileId))) {
            headers { appendBearer() }
            if (etags.isNotEmpty()) {
                contentType(ContentType.Application.Json)
                setBody(ChunkedFileUploadFinalizationPayload(etags))
            }
        }
        return response.status.isSuccess()
    }

    suspend fun finalizeTransferAndGetLinkUuid(
        transferId: String,
        organizationAccountId: Long?,
    ): ApiResponseV2Success<CompletionResponse> {
        return httpClient.patch(url = createV2Url(ApiRoutes.finishTransfer(transferId, organizationAccountId))) {
            headers { appendBearer() }
            contentType(ContentType.Application.Json)
            setBody(mapOf("status" to UploadTransferStatus.Completed.apiValue))
        }.decode()
    }

    suspend fun abortTransfer(
        transferId: String,
        organizationAccountId: Long?,
        status: UploadTransferStatus.Aborted,
    ): Boolean {
        val response = httpClient.patch(createV2Url(ApiRoutes.finishTransfer(transferId, organizationAccountId))) {
            headers { appendBearer() }
            contentType(ContentType.Application.Json)
            setBody(mapOf("status" to status.apiValue))
        }
        return response.status.isSuccess()
    }

    suspend fun uploadFile(
        cephUrl: String,
        data: OutgoingContent.WriteChannelContent,
        onUpload: suspend (bytesSentTotal: Long, chunkSize: Long) -> Unit,
    ) {
        httpClient.put(urlString = cephUrl) {
            retry { noRetry() }
            longTimeout()
            setBody(data)
            onUpload { bytesSentTotal, contentLength -> onUpload(bytesSentTotal, contentLength ?: 0) }
        }
    }

    suspend fun uploadChunk(
        cephUrl: String,
        data: OutgoingContent.WriteChannelContent,
        onUpload: suspend (bytesSentTotal: Long, chunkSize: Long) -> Unit,
    ): String? {
        val response = httpClient.put(urlString = cephUrl) {
            retry { noRetry() }
            longTimeout()
            setBody(data)
            onUpload { bytesSentTotal, contentLength -> onUpload(bytesSentTotal, contentLength ?: 0) }
        }

        return if (response.status.isSuccess()) response.headers["Etag"] else null
    }
}
