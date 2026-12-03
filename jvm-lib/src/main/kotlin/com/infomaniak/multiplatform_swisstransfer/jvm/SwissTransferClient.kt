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
import com.infomaniak.multiplatform_swisstransfer.common.utils.ApiEnvironment
import com.infomaniak.multiplatform_swisstransfer.jvm.models.CompletedTransfer
import com.infomaniak.multiplatform_swisstransfer.jvm.models.TransferUploadOptions
import com.infomaniak.multiplatform_swisstransfer.jvm.models.UploadAuth
import com.infomaniak.multiplatform_swisstransfer.jvm.models.UploadFileInput
import com.infomaniak.multiplatform_swisstransfer.jvm.models.UploadProgress
import com.infomaniak.multiplatform_swisstransfer.network.UnauthorizedHandler
import com.infomaniak.multiplatform_swisstransfer.upload.FileChunkSizeManager
import com.infomaniak.multiplatform_swisstransfer.upload.UploadLogger
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import java.io.Closeable
import java.nio.file.Path

sealed class SwissTransferClient : Closeable {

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
