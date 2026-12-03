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
package com.infomaniak.multiplatform_swisstransfer.jvm.models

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
