/*
 * Infomaniak SwissTransfer - Multiplatform
 * Copyright (C) 2024-2026 Infomaniak Network SA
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
package com.infomaniak.multiplatform_swisstransfer.network.repositories

import com.infomaniak.multiplatform_swisstransfer.common.exceptions.UnknownException
import com.infomaniak.multiplatform_swisstransfer.common.utils.ApiEnvironment
import com.infomaniak.multiplatform_swisstransfer.network.ApiClientProvider
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.ApiException.ApiV2ErrorException
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.ApiException.UnexpectedApiErrorFormatException
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.FetchTransferException
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.FetchTransferException.Companion.toFetchTransferException
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.FetchTransferException.DownloadLimitReached
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.FetchTransferException.ExpiredDateFetchTransferException
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.FetchTransferException.NotFoundFetchTransferException
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.FetchTransferException.PasswordNeededFetchTransferException
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.FetchTransferException.TransferCancelledException
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.FetchTransferException.VirusCheckFetchTransferException
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.FetchTransferException.VirusDetectedFetchTransferException
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.FetchTransferException.WrongPasswordFetchTransferException
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.NetworkException
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.UnauthorizedException
import com.infomaniak.multiplatform_swisstransfer.network.models.transfer.v2.TransferLinkResponse
import com.infomaniak.multiplatform_swisstransfer.network.requests.v2.TransferRequest
import com.infomaniak.multiplatform_swisstransfer.network.utils.ApiUrlMatcher
import io.ktor.client.HttpClient
import kotlinx.serialization.json.Json
import kotlin.coroutines.cancellation.CancellationException

class TransferV2Repository internal constructor(private val transferRequest: TransferRequest) {

    // for Obj-C https://youtrack.jetbrains.com/issue/KT-68288/KMP-Support-Kotlin-default-parameters-into-Swift-default-parameters-and-Objective-C-somehow-possibly-a-JvmOverloads-like
    constructor(environment: ApiEnvironment, token: () -> String?) : this(ApiClientProvider(), environment, token)
    constructor(
        apiClientProvider: ApiClientProvider = ApiClientProvider(),
        environment: ApiEnvironment,
        token: () -> String?,
    ) : this(
        environment = environment,
        json = apiClientProvider.json,
        httpClient = apiClientProvider.httpClient,
        token = token,
    )

    internal constructor(
        environment: ApiEnvironment,
        json: Json,
        httpClient: HttpClient,
        token: () -> String?,
    ) : this(TransferRequest(environment, json, httpClient, token))

    /**
     * Fetches metadata for a link UUID in hyphenated hexadecimal form.
     * @throws NotFoundFetchTransferException if the link UUID is malformed or the transfer is not found.
     */
    @Throws(
        CancellationException::class,
        ApiV2ErrorException::class,
        UnexpectedApiErrorFormatException::class,
        NetworkException::class,
        UnknownException::class,
        UnauthorizedException::class,
        PasswordNeededFetchTransferException::class,
        WrongPasswordFetchTransferException::class,
        NotFoundFetchTransferException::class,
        TransferCancelledException::class,
        ExpiredDateFetchTransferException::class,
        DownloadLimitReached::class,
        VirusCheckFetchTransferException::class,
        VirusDetectedFetchTransferException::class,
    )
    suspend fun getTransferByLinkUUID(
        linkUUID: String,
        password: String?
    ): TransferLinkResponse = withTransferErrorHandling {
        transferRequest.getTransfer(linkUUID, password).data
    }

    @Throws(
        CancellationException::class,
        ApiV2ErrorException::class,
        UnexpectedApiErrorFormatException::class,
        NetworkException::class,
        UnknownException::class,
        UnauthorizedException::class,
        PasswordNeededFetchTransferException::class,
        WrongPasswordFetchTransferException::class,
        NotFoundFetchTransferException::class,
        TransferCancelledException::class,
        ExpiredDateFetchTransferException::class,
        DownloadLimitReached::class,
        VirusCheckFetchTransferException::class,
        VirusDetectedFetchTransferException::class,
    )
    suspend fun getTransferByUrl(url: String, password: String?): TransferLinkResponse {
        return getTransferByLinkUUID(ApiUrlMatcher.extractUUID(url), password)
    }

    @Throws(
        CancellationException::class,
        ApiV2ErrorException::class,
        UnexpectedApiErrorFormatException::class,
        NetworkException::class,
        UnknownException::class,
        UnauthorizedException::class,
        PasswordNeededFetchTransferException::class,
        WrongPasswordFetchTransferException::class,
        NotFoundFetchTransferException::class,
        TransferCancelledException::class,
        ExpiredDateFetchTransferException::class,
        DownloadLimitReached::class,
    )
    suspend fun presignedDownloadUrl(
        linkId: String,
        fileId: String,
        password: String?
    ): String = withTransferErrorHandling {
        transferRequest.presignedDownloadUrl(linkId, fileId, password).data.url
    }

    @Throws(
        CancellationException::class,
        ApiV2ErrorException::class,
        UnexpectedApiErrorFormatException::class,
        NetworkException::class,
        UnknownException::class,
        NotFoundFetchTransferException::class,
        FetchTransferException::class,
    )
    suspend fun delete(
        transferId: String,
        organizationAccountId: Long,
    ): Boolean = withTransferErrorHandling {
        transferRequest.deleteTransfer(transferId, organizationAccountId)
    }

    @Throws(
        CancellationException::class,
        ApiV2ErrorException::class,
        UnexpectedApiErrorFormatException::class,
        NetworkException::class,
        UnknownException::class,
        NotFoundFetchTransferException::class,
        FetchTransferException::class,
    )
    suspend fun delete(
        transferId: String,
        signature: String,
    ): Boolean = withTransferErrorHandling {
        transferRequest.deleteGuestTransfer(transferId, signature)
    }

    private suspend fun <T> withTransferErrorHandling(block: suspend () -> T) = runCatching {
        block()
    }.getOrElse { exception ->
        throw when (exception) {
            is ApiV2ErrorException -> exception.toFetchTransferException()
            else -> exception
        }
    }
}
