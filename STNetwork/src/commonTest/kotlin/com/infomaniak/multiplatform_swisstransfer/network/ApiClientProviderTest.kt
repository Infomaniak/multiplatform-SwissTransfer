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
package com.infomaniak.multiplatform_swisstransfer.network

import com.infomaniak.multiplatform_swisstransfer.common.interfaces.BreadcrumbType
import com.infomaniak.multiplatform_swisstransfer.common.interfaces.CrashReportInterface
import com.infomaniak.multiplatform_swisstransfer.common.interfaces.CrashReportLevel
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.ApiException
import com.infomaniak.multiplatform_swisstransfer.network.exceptions.NetworkException
import com.infomaniak.multiplatform_swisstransfer.network.models.ApiError
import com.infomaniak.multiplatform_swisstransfer.network.utils.CONTENT_REQUEST_ID_HEADER
import com.infomaniak.multiplatform_swisstransfer.network.utils.decode
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.delete
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.headersOf
import io.ktor.util.network.UnresolvedAddressException
import kotlinx.coroutines.runBlocking
import kotlinx.io.IOException
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.expect

class ApiClientProviderTest {

    private val unexpectedFormatExceptionApiClientProvider by lazy {
        ApiClientProvider(createMockEngine("""{"ip":"127.0.0.1"}"""), userAgent = TEST_USER_AGENT)
    }

    private val apiErrorExceptionApiClientProvider by lazy {
        ApiClientProvider(createMockEngine(Json.encodeToString(ApiError(errorCode = 422, message = ""))), TEST_USER_AGENT)
    }

    @Test
    fun requestContentIdTest_unexpectedApiErrorFormatException() {
        expect(TEST_CONTENT_REQUEST_ID) {
            runCatching {
                runBlocking {
                    post<Any>(apiClientProvider = unexpectedFormatExceptionApiClientProvider, url = Url(""), data = null)
                }
            }.getOrElse {
                if (it is ApiException.UnexpectedApiErrorFormatException) it.requestContextId else null
            }
        }
    }

    @Test
    fun requestContentIdTest_apiErrorException() {
        expect(TEST_CONTENT_REQUEST_ID) {
            runCatching {
                runBlocking {
                    post<Any>(apiClientProvider = apiErrorExceptionApiClientProvider, url = Url(""), data = null)
                }
            }.getOrElse {
                if (it is ApiException.ApiErrorException) it.requestContextId else null
            }
        }
    }

    @Test
    fun unresolvedAddressExceptionConvertedToNetworkException() {
        val apiClientProvider = ApiClientProvider(
            createFailingEngine(UnresolvedAddressException()),
            userAgent = TEST_USER_AGENT
        )

        val result = runCatching {
            runBlocking {
                post<Any>(apiClientProvider = apiClientProvider, url = Url("http://invalid-hostname.com"), data = null)
            }
        }

        val exception = result.exceptionOrNull()
        assertEquals(NetworkException::class, exception!!::class)
        assertEquals(UnresolvedAddressException::class, exception.cause!!::class)
    }

    @Test
    fun ioExceptionConvertedToNetworkException() {
        val apiClientProvider = ApiClientProvider(
            createFailingEngine(IOException("Connection refused")),
            userAgent = TEST_USER_AGENT
        )

        val result = runCatching {
            runBlocking {
                post<Any>(apiClientProvider = apiClientProvider, url = Url("http://localhost:8080"), data = null)
            }
        }

        val exception = result.exceptionOrNull()
        assertEquals(NetworkException::class, exception!!::class)
        assertEquals(IOException::class, exception.cause!!::class)
    }

    @Test
    fun signatureQueryParameterIsRedactedInBreadcrumbWhilePreservedInRequest() = runBlocking {
        val recordedBreadcrumbs = mutableListOf<Map<String, String>?>()
        var capturedRequestQuery: String? = null
        val engine = MockEngine { request ->
            capturedRequestQuery = request.url.encodedQuery
            respond(
                content = "",
                status = HttpStatusCode.NoContent,
                headers = headersOf(CONTENT_REQUEST_ID_HEADER to listOf(TEST_CONTENT_REQUEST_ID)),
            )
        }
        val apiClientProvider = ApiClientProvider(
            engine = engine,
            userAgent = TEST_USER_AGENT,
            crashReport = FakeCrashReport(recordedBreadcrumbs),
        )

        apiClientProvider.httpClient.delete(Url("https://swisstransfer.com/api/1/transfers/abc?signature=secret-sig"))

        assertEquals("signature=secret-sig", capturedRequestQuery)
        val breadcrumbData = recordedBreadcrumbs.single()!!
        assertEquals("signature=REDACTED", breadcrumbData["http.query"])
        assertFalse(breadcrumbData["http.query"]!!.contains("secret-sig"))
    }

    @Test
    fun signatureQueryParameterIsRedactedWhilePreservingOtherQueryParameters() = runBlocking {
        val recordedBreadcrumbs = mutableListOf<Map<String, String>?>()
        val engine = MockEngine {
            respond(
                content = "",
                status = HttpStatusCode.OK,
                headers = headersOf(CONTENT_REQUEST_ID_HEADER to listOf(TEST_CONTENT_REQUEST_ID)),
            )
        }
        val apiClientProvider = ApiClientProvider(
            engine = engine,
            userAgent = TEST_USER_AGENT,
            crashReport = FakeCrashReport(recordedBreadcrumbs),
        )

        apiClientProvider.httpClient.delete(
            Url("https://swisstransfer.com/api/1/transfers/abc?with=transfer&Signature=secret-sig")
        )

        val breadcrumbData = recordedBreadcrumbs.single()!!
        assertEquals("with=transfer&Signature=REDACTED", breadcrumbData["http.query"])
    }

    @Test
    fun signatureQueryParameterIsRedactedInBreadcrumbOnErrorResponse() = runBlocking {
        val recordedBreadcrumbs = mutableListOf<Map<String, String>?>()
        val engine = MockEngine {
            respond(
                content = """{"result":"error","error":{"code":"not_found","description":"Transfer not found"}}""",
                status = HttpStatusCode.NotFound,
                headers = headersOf(
                    HttpHeaders.ContentType to listOf("application/json"),
                    CONTENT_REQUEST_ID_HEADER to listOf(TEST_CONTENT_REQUEST_ID),
                ),
            )
        }
        val apiClientProvider = ApiClientProvider(
            engine = engine,
            userAgent = TEST_USER_AGENT,
            crashReport = FakeCrashReport(recordedBreadcrumbs),
        )

        runCatching {
            apiClientProvider.httpClient.delete(Url("https://swisstransfer.com/api/1/transfers/abc?signature=secret-sig"))
        }

        val breadcrumbData = recordedBreadcrumbs.single()!!
        assertEquals("signature=REDACTED", breadcrumbData["http.query"])
        assertFalse(breadcrumbData["http.query"]!!.contains("secret-sig"))
    }

    @Test
    fun breadcrumbOmitsHttpQueryWhenNoQueryParametersPresent() = runBlocking {
        val recordedBreadcrumbs = mutableListOf<Map<String, String>?>()
        val engine = MockEngine {
            respond(
                content = "",
                status = HttpStatusCode.NoContent,
                headers = headersOf(CONTENT_REQUEST_ID_HEADER to listOf(TEST_CONTENT_REQUEST_ID)),
            )
        }
        val apiClientProvider = ApiClientProvider(
            engine = engine,
            userAgent = TEST_USER_AGENT,
            crashReport = FakeCrashReport(recordedBreadcrumbs),
        )

        apiClientProvider.httpClient.delete(Url("https://swisstransfer.com/api/1/transfers/abc"))

        val breadcrumbData = recordedBreadcrumbs.single()!!
        assertNull(breadcrumbData["http.query"])
    }

    private class FakeCrashReport(
        private val breadcrumbs: MutableList<Map<String, String>?>,
    ) : CrashReportInterface {
        override fun addBreadcrumb(
            message: String,
            category: String,
            level: CrashReportLevel,
            type: BreadcrumbType,
            data: Map<String, String>?,
        ) {
            breadcrumbs.add(data)
        }

        override fun capture(message: String, error: Throwable, data: Map<String, String>?) = Unit
        override fun capture(message: String, data: Map<String, String>?, level: CrashReportLevel?) = Unit
    }

    private suspend inline fun <reified R> post(apiClientProvider: ApiClientProvider, url: Url, data: Any?): R {
        return apiClientProvider.httpClient.post(url) {
            contentType(ContentType.Application.Json)
            setBody(data)
        }.decode<R>()
    }

    private fun createMockEngine(content: String) = MockEngine { _ ->
        respond(
            content = content,
            status = HttpStatusCode.UnprocessableEntity,
            headers = headersOf(
                HttpHeaders.ContentType to listOf("application/json"),
                CONTENT_REQUEST_ID_HEADER to listOf(TEST_CONTENT_REQUEST_ID),
            ),
        )
    }

    private fun createFailingEngine(throwable: Throwable) = MockEngine { _ ->
        throw throwable
    }

    companion object {

        private const val TEST_USER_AGENT = "Ktor client test"
        private const val TEST_CONTENT_REQUEST_ID = "test_request_context_id"
    }
}

