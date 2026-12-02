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

import com.infomaniak.multiplatform_swisstransfer.network.models.upload.request.v2.ChunkEtag
import io.ktor.http.content.OutgoingContent

interface ChunkedUploadBackend {
    suspend fun uploadFileChunk(
        transferId: String,
        fileId: String,
        chunkIndex: Int,
        data: OutgoingContent.WriteChannelContent,
        onUpload: suspend (bytesSentTotal: Long, chunkSize: Long) -> Unit,
    ): String

    suspend fun finalizeFileUploadedInChunks(
        transferId: String,
        fileId: String,
        etags: List<ChunkEtag>,
    )

    suspend fun finalizeTransferAndGetLinkUuid(
        transferId: String,
        organizationAccountId: Long?,
    ): String
}
