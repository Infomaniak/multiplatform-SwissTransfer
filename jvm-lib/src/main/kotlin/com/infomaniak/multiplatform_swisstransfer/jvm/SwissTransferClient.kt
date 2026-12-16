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

import com.infomaniak.multiplatform_swisstransfer.common.exceptions.UnknownException
import com.infomaniak.multiplatform_swisstransfer.common.interfaces.CrashReportInterface
import com.infomaniak.multiplatform_swisstransfer.common.utils.ApiEnvironment
import com.infomaniak.multiplatform_swisstransfer.jvm.models.CompletedTransfer
import com.infomaniak.multiplatform_swisstransfer.jvm.models.TransferUploadOptions
import com.infomaniak.multiplatform_swisstransfer.jvm.models.UploadAuth
import com.infomaniak.multiplatform_swisstransfer.jvm.models.UploadFileInput
import com.infomaniak.multiplatform_swisstransfer.jvm.models.UploadProgress
import com.infomaniak.multiplatform_swisstransfer.network.UnauthorizedHandler
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.ApiException
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.EmailValidationException
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.NetworkException
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.TooManyRequestException
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.UnauthorizedException
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.UploadErrorsException
import com.infomaniak.multiplatform_swisstransfer.upload.FileChunkSizeManager
import com.infomaniak.multiplatform_swisstransfer.upload.UploadLogger
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.future.future
import java.io.Closeable
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.function.Consumer

sealed class SwissTransferClient : Closeable {

    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * Asynchronously uploads the given local [files] as a SwissTransfer transfer.
     *
     * Progress updates are delivered to [onProgress] as chunks are uploaded. Cancelling the returned
     * [CompletableFuture] or calling [close] on this client cancels the ongoing upload.
     *
     * @param files Non-empty list of paths to existing regular files to upload.
     * @param auth Authentication mode ([UploadAuth.Connected] or [UploadAuth.Guest]).
     * @param options Transfer configuration (expiration, password, recipients, etc.).
     * @param onProgress Callback invoked as uploaded bytes progress.
     * @return A [CompletableFuture] completing with the [CompletedTransfer] metadata and share URL.
     *
     * ### Expected failure exceptions
     * The returned [CompletableFuture] may complete exceptionally with:
     * - [IllegalArgumentException] if [files] is empty, a path has no file name, does not exist, or is not a regular file.
     * - [IOException] if reading local file metadata fails.
     * - [FileChunkSizeManager.AllowedFileSizeExceededException] if a file exceeds the configured maximum chunked size.
     * - [CancellationException] if the future is cancelled or this client is closed before completion.
     * - [NetworkException] on connectivity, DNS, timeout, or I/O errors during HTTP requests (including after chunk upload retries).
     * - [UnauthorizedException] if authentication fails (`not_authorized`).
     * - [TooManyRequestException] if the API rate limit is exceeded (`too_many_request`).
     * - [UploadErrorsException] for transfer-level API errors:
     *   [UploadErrorsException.CountryBlocked], [UploadErrorsException.AccessDenied],
     *   [UploadErrorsException.EmailValidationRequired], [UploadErrorsException.InvalidAttestationTokenException],
     *   [UploadErrorsException.NotFoundException], [UploadErrorsException.TransferCancelled],
     *   [UploadErrorsException.TransferExpired], [UploadErrorsException.TransferFailed].
     * - [EmailValidationException] during [UploadAuth.Guest] email validation:
     *   [EmailValidationException.InvalidCode], [EmailValidationException.CodeExpired],
     *   [EmailValidationException.TooManyAttempts].
     * - [ApiException.ApiV2ErrorException] for any other structured API error.
     * - [ApiException.UnexpectedApiErrorFormatException] if an error response cannot be parsed or an unexpected HTTP error occurs.
     * - [UnknownException] if response decoding fails, a chunk upload returns no `Etag`, or file finalization reports failure.
     * - Any exception thrown by [onProgress], [UploadAuth.Connected.bearerToken], or [UploadAuth.Guest.onEmailValidationCodeRequired].
     */
    @JvmOverloads
    fun uploadPathsAsync(
        files: List<Path>,
        auth: UploadAuth,
        options: TransferUploadOptions = TransferUploadOptions(),
        onProgress: Consumer<UploadProgress>,
    ): CompletableFuture<CompletedTransfer> = scope.future {
        uploadPaths(files = files, auth = auth, options = options, onProgress = onProgress::accept)
    }

    @JvmSynthetic
    suspend fun uploadPaths(
        files: List<Path>,
        auth: UploadAuth,
        options: TransferUploadOptions = TransferUploadOptions(),
        onProgress: (UploadProgress) -> Unit = {},
    ): CompletedTransfer = upload(
        files = files.map(::UploadFileInput),
        auth = auth,
        options = options,
        onProgress = onProgress,
    )

    protected abstract suspend fun upload(
        files: List<UploadFileInput>,
        auth: UploadAuth,
        options: TransferUploadOptions = TransferUploadOptions(),
        onProgress: (UploadProgress) -> Unit = {},
    ): CompletedTransfer

    final override fun close() {
        scope.cancel()
        onClose()
    }

    protected open fun onClose() = Unit

    companion object {
        private const val DEFAULT_USER_AGENT = "SwissTransfer-JVM"

        @JvmOverloads
        @JvmStatic
        fun create(
            environment: ApiEnvironment = ApiEnvironment.Prod,
            userAgent: String = DEFAULT_USER_AGENT,
            engine: HttpClientEngine = CIO.create(),
            crashReport: CrashReportInterface? = null,
            unauthorizedHandler: UnauthorizedHandler? = null,
            fileChunkSizeManager: FileChunkSizeManager = FileChunkSizeManager.v2Default(),
            logger: UploadLogger? = null,
        ): SwissTransferClient = SwissTransferClientImpl(
            environment = environment,
            userAgent = userAgent,
            engine = engine,
            crashReport = crashReport,
            unauthorizedHandler = unauthorizedHandler,
            fileChunkSizeManager = fileChunkSizeManager,
            logger = logger,
        )
    }
}
