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

import com.infomaniak.multiplatform_swisstransfer.common.models.DownloadLimit
import com.infomaniak.multiplatform_swisstransfer.common.models.EmailLanguage
import com.infomaniak.multiplatform_swisstransfer.common.models.ValidityPeriod
import java.nio.file.Path

data class UploadProgress(
    val uploadedBytes: Long,
    val totalBytes: Long,
) {
    val progress: Float
        get() = if (totalBytes <= 0L) 1f else (uploadedBytes.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f)
}

data class UploadFileInput(
    val path: Path,
    val name: String = path.fileName?.toString() ?: error("Path has no file name: $path"),
    val mimeType: String? = null,
)

data class TransferUploadOptions(
    val title: String? = null,
    val message: String = "",
    val password: String = "",
    val validityPeriod: ValidityPeriod = ValidityPeriod.THIRTY,
    val downloadCountLimit: DownloadLimit = DownloadLimit.TWO_HUNDRED_FIFTY,
    val language: EmailLanguage = EmailLanguage.ENGLISH,
    val recipientsEmails: Set<String> = emptySet(),
)

interface EmailValidationSession {
    val email: String
    val validationId: String

    /**
     * Requests a new validation email to be sent.
     *
     * @return `true` if a new validation email was sent, or `false` if the email is already validated.
     */
    suspend fun resendCode(): Boolean
}

sealed interface UploadAuth {
    class Connected(
        val bearerToken: () -> String,
        val organizationAccountId: Long? = null,
    ) : UploadAuth {
        constructor(
            bearerToken: String,
            organizationAccountId: Long? = null,
        ) : this(
            bearerToken = { bearerToken },
            organizationAccountId = organizationAccountId,
        )
    }

    class Guest(
        val authorEmail: String,
        val onEmailValidationCodeRequired: suspend (EmailValidationSession) -> String,
    ) : UploadAuth {
        init {
            require(authorEmail.isNotBlank()) { "Guest uploads require a non-blank authorEmail." }
        }
    }
}

data class CompletedTransfer(
    val transferId: String,
    val linkId: String,
    val shareUrl: String,
)
