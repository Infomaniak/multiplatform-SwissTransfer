/*
 * Infomaniak SwissTransfer - Multiplatform
 * Copyright (C) 2025 Infomaniak Network SA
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
package com.infomaniak.multiplatform_swisstransfer.data

import io.ktor.http.parseQueryString

sealed class DeepLinkType {
    /**
     * Deletion link received by email for guest transfers, like
     * `https://www.swisstransfer.com/transfers/{transferId}/delete?delete-signature={signature}&signature=…`
     */
    data class DeleteTransfer(val transferId: String, val signature: String) : DeepLinkType() {
        companion object {
            private val REGEX = "^https://[^/]+/transfers/(?<transferId>[^/?#]+)/delete\\?(?<query>[^#]+)(?:#.*)?$".toRegex()
            private const val SIGNATURE_PARAMETER = "delete-signature"

            fun fromURL(url: String): DeleteTransfer? {
                val matchResult = REGEX.matchEntire(url) ?: return null

                val transferId = matchResult.groups["transferId"]?.value ?: return null
                val query = matchResult.groups["query"]?.value ?: return null
                val signature = parseQueryString(query)[SIGNATURE_PARAMETER]?.takeIf { it.isNotEmpty() } ?: return null
                return DeleteTransfer(transferId, signature)
            }
        }
    }

    data class OpenTransfer(val linkId: String) : DeepLinkType() {
        companion object {
            private val REGEX = "^https://[^/]+/dl/(?<linkId>[^/?]+)$".toRegex()

            fun fromURL(url: String): OpenTransfer? {
                val matchResult = REGEX.matchEntire(url) ?: return null

                val linkId = matchResult.groups["linkId"]?.value ?: return null
                return OpenTransfer(linkId)
            }
        }
    }

    /**
     * ImportTransferFromExtension is only necessary for iOS
     */
    data class ImportTransferFromExtension(val uuid: String) : DeepLinkType() {
        companion object {
            private val REGEX = "^https://.+/import\\?uuid=(?<uuid>[^?]+)$".toRegex()

            fun fromURL(url: String): ImportTransferFromExtension? {
                val matchResult = REGEX.matchEntire(url) ?: return null

                val uuid = matchResult.groups["uuid"]?.value ?: return null
                return ImportTransferFromExtension(uuid)
            }
        }
    }

    companion object {
        fun fromURL(url: String): DeepLinkType? {
            return DeleteTransfer.fromURL(url)
                ?: OpenTransfer.fromURL(url)
                ?: ImportTransferFromExtension.fromURL(url)
        }
    }
}
