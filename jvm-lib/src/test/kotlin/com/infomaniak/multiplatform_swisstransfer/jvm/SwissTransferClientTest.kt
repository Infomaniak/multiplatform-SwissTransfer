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

import com.infomaniak.multiplatform_swisstransfer.common.utils.ApiEnvironment
import com.infomaniak.multiplatform_swisstransfer.jvm.models.UploadAuth
import com.infomaniak.multiplatform_swisstransfer.jvm.models.UploadProgress
import com.infomaniak.multiplatform_swisstransfer.upload.FileChunkSizeManager
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SwissTransferJvmClientTest {

    @Test
    fun uploadsFilesAsConnectedUserAndReportsProgress() = runTest {
        val tempFile = Files.createTempFile("jvm-lib-connected-", ".txt")
        try {
            val content = "Hello SwissTransfer from JVM!".repeat(100).toByteArray()
            Files.write(tempFile, content)

            var createTransferAuthHeader: String? = null
            var createTransferAttestationHeader: String? = null
            var uploadedChunks = 0

            val mockEngine = MockEngine { request ->
                val url = request.url.toString()
                when {
                    request.method == HttpMethod.Post && url.endsWith("/transfers") -> {
                        createTransferAuthHeader = request.headers[HttpHeaders.Authorization]
                        createTransferAttestationHeader = request.headers["Ik-mobile-token"]
                        respondJson(
                            """
                            {
                              "result": "success",
                              "data": {
                                "id": "transfer-connected-1",
                                "created_at": 1700000000,
                                "expires_at": 1702592000,
                                "total_size": ${content.size},
                                "files": [
                                  { "id": "file-1", "path": "${tempFile.fileName}", "size": ${content.size} }
                                ]
                              }
                            }
                            """.trimIndent()
                        )
                    }
                    request.method == HttpMethod.Post && url.contains("/chunks/") -> {
                        val chunkIndex = url.substringAfterLast("/")
                        respondJson(
                            """
                            {
                              "result": "success",
                              "data": { "url": "https://ceph.example.test/upload/chunk-$chunkIndex" }
                            }
                            """.trimIndent()
                        )
                    }
                    request.method == HttpMethod.Put && url.startsWith("https://ceph.example.test/") -> {
                        request.body.toByteArray()
                        uploadedChunks++
                        val chunkId = url.substringAfterLast("chunk-")
                        respond(
                            content = "",
                            status = HttpStatusCode.OK,
                            headers = headersOf("Etag", "etag-$chunkId"),
                        )
                    }
                    request.method == HttpMethod.Patch && url.contains("/files/") -> {
                        respondJson("""{ "result": "success", "data": true }""")
                    }
                    request.method == HttpMethod.Patch && url.endsWith("/transfers/transfer-connected-1") -> {
                        respondJson(
                            """
                            {
                              "result": "success",
                              "data": {
                                "id": "transfer-connected-1",
                                "link": { "id": "link-connected-1" }
                              }
                            }
                            """.trimIndent()
                        )
                    }
                    else -> error("Unexpected request: ${request.method} $url")
                }
            }

            SwissTransferJvmClient.create(
                environment = ApiEnvironment.Preprod,
                engine = mockEngine,
                fileChunkSizeManager = FileChunkSizeManager(
                    chunkMinSize = 1024L,
                    chunkMaxSize = 1024L,
                    maxChunkCount = 100,
                    maxParallelChunks = 2,
                ),
            ).use { client ->
                val progressList = mutableListOf<UploadProgress>()
                val completed = client.uploadPaths(
                    files = listOf(tempFile),
                    auth = UploadAuth.Connected(bearerToken = "secret-token"),
                    onProgress = { synchronized(progressList) { progressList.add(it) } },
                )

                assertEquals("Bearer secret-token", createTransferAuthHeader)
                assertNull(createTransferAttestationHeader)
                assertEquals(3, uploadedChunks)
                assertEquals("transfer-connected-1", completed.transferId)
                assertEquals("link-connected-1", completed.linkId)
                assertEquals("${ApiEnvironment.Preprod.baseUrlV2}/dl/link-connected-1", completed.shareUrl)
                assertTrue(progressList.isNotEmpty())
                assertEquals(content.size.toLong(), progressList.last().uploadedBytes)
                assertEquals(content.size.toLong(), progressList.last().totalBytes)
            }
        } finally {
            Files.deleteIfExists(tempFile)
        }
    }

    @Test
    fun uploadsFilesAsGuestWithEmailValidationAndCachesValidationInMemory() = runTest {
        val tempFile = Files.createTempFile("jvm-lib-guest-", ".txt")
        try {
            val content = "Guest upload content".toByteArray()
            Files.write(tempFile, content)

            val emailValidationRequestsCount = AtomicInteger(0)
            val emailCodeConfirmationsCount = AtomicInteger(0)
            var createTransferAuthHeader: String? = "unexpected"
            var createTransferAttestationHeader: String? = "unexpected"

            val mockEngine = MockEngine { request ->
                val url = request.url.toString()
                when {
                    request.method == HttpMethod.Post && url.endsWith("/email-validations") -> {
                        emailValidationRequestsCount.incrementAndGet()
                        respondJson(
                            """
                            {
                              "result": "success",
                              "data": {
                                "id": "val-uuid-1",
                                "token_expires_at": 1799999999
                              }
                            }
                            """.trimIndent()
                        )
                    }
                    request.method == HttpMethod.Post && url.endsWith("/email-validations/val-uuid-1/confirm") -> {
                        emailCodeConfirmationsCount.incrementAndGet()
                        respondJson("""{ "result": "success", "data": true }""")
                    }
                    request.method == HttpMethod.Post && url.endsWith("/transfers") -> {
                        createTransferAuthHeader = request.headers[HttpHeaders.Authorization]
                        createTransferAttestationHeader = request.headers["Ik-mobile-token"]
                        respondJson(
                            """
                            {
                              "result": "success",
                              "data": {
                                "id": "transfer-guest-1",
                                "created_at": 1700000000,
                                "expires_at": 1702592000,
                                "total_size": ${content.size},
                                "files": [
                                  { "id": "file-1", "path": "${tempFile.fileName}", "size": ${content.size} }
                                ]
                              }
                            }
                            """.trimIndent()
                        )
                    }
                    request.method == HttpMethod.Post && url.contains("/chunks/") -> {
                        respondJson(
                            """
                            {
                              "result": "success",
                              "data": { "url": "https://ceph.example.test/upload/guest-chunk-1" }
                            }
                            """.trimIndent()
                        )
                    }
                    request.method == HttpMethod.Put && url.startsWith("https://ceph.example.test/") -> {
                        respond(
                            content = "",
                            status = HttpStatusCode.OK,
                            headers = headersOf("Etag", "etag-guest-1"),
                        )
                    }
                    request.method == HttpMethod.Patch && url.contains("/files/") -> {
                        respondJson("""{ "result": "success", "data": true }""")
                    }
                    request.method == HttpMethod.Patch && url.endsWith("/transfers/transfer-guest-1") -> {
                        respondJson(
                            """
                            {
                              "result": "success",
                              "data": {
                                "id": "transfer-guest-1",
                                "link": { "id": "link-guest-1" }
                              }
                            }
                            """.trimIndent()
                        )
                    }
                    else -> error("Unexpected request: ${request.method} $url")
                }
            }

            SwissTransferJvmClient.create(
                environment = ApiEnvironment.Prod,
                engine = mockEngine,
            ).use { client ->
                val guestAuth = UploadAuth.Guest(
                    authorEmail = "guest@example.com",
                    onEmailValidationCodeRequired = { session ->
                        assertEquals("guest@example.com", session.email)
                        assertEquals("val-uuid-1", session.validationId)
                        "123456"
                    },
                )

                val first = client.uploadPaths(files = listOf(tempFile), auth = guestAuth)
                val second = client.uploadPaths(files = listOf(tempFile), auth = guestAuth)

                assertEquals("link-guest-1", first.linkId)
                assertEquals("link-guest-1", second.linkId)
                assertEquals("${ApiEnvironment.Prod.baseUrlV2}/dl/link-guest-1", first.shareUrl)
                assertNull(createTransferAuthHeader)
                assertNull(createTransferAttestationHeader)
                assertEquals(1, emailValidationRequestsCount.get())
                assertEquals(1, emailCodeConfirmationsCount.get())
            }
        } finally {
            Files.deleteIfExists(tempFile)
        }
    }

    private fun io.ktor.client.engine.mock.MockRequestHandleScope.respondJson(json: String) = respond(
        content = json,
        status = HttpStatusCode.OK,
        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
    )
}
