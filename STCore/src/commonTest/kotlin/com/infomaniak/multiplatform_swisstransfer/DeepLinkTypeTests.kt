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
package com.infomaniak.multiplatform_swisstransfer

import com.infomaniak.multiplatform_swisstransfer.data.DeepLinkType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class DeepLinkTypeTests {
    // General tests

    @Test
    fun emptyURLTest() {
        assertNull(DeepLinkType.fromURL(""))
    }

    @Test
    fun notHandledURLTest() {
        assertNull(DeepLinkType.fromURL("https://somedomain.com/something/else"))
    }

    // DeleteTransfer

    @Test
    fun deleteTransfer_correctURLTest() {
        possibleURLs.forEach { url ->
            assertIs<DeepLinkType.DeleteTransfer>(
                DeepLinkType.fromURL("$url/transfers/$FAKE_UUID/delete?delete-signature=$FAKE_SIGNATURE&signature=abc")
            )
        }
    }

    @Test
    fun deleteTransfer_extractedValuesTest() {
        val deleteTransfer = DeepLinkType.fromURL(
            "$SWISSTRANSFER_PROD_URL/transfers/$FAKE_UUID/delete?delete-signature=$FAKE_SIGNATURE&signature=$OTHER_SIGNATURE"
        )
        assertIs<DeepLinkType.DeleteTransfer>(deleteTransfer)

        assertEquals(FAKE_UUID, deleteTransfer.transferId)
        assertEquals(FAKE_SIGNATURE, deleteTransfer.signature)
    }

    @Test
    fun deleteTransfer_parametersOrderTest() {
        val deleteTransfer = DeepLinkType.fromURL(
            "$SWISSTRANSFER_PROD_URL/transfers/$FAKE_UUID/delete?signature=$OTHER_SIGNATURE&delete-signature=$FAKE_SIGNATURE"
        )
        assertIs<DeepLinkType.DeleteTransfer>(deleteTransfer)

        assertEquals(FAKE_SIGNATURE, deleteTransfer.signature)
    }

    @Test
    fun deleteTransfer_missingSignatureTest() {
        assertNull(DeepLinkType.fromURL("$SWISSTRANSFER_PROD_URL/transfers/$FAKE_UUID/delete?delete-signature="))
        assertNull(DeepLinkType.fromURL("$SWISSTRANSFER_PROD_URL/transfers/$FAKE_UUID/delete?signature=$OTHER_SIGNATURE"))
        assertNull(DeepLinkType.fromURL("$SWISSTRANSFER_PROD_URL/transfers/$FAKE_UUID/delete"))
    }

    @Test
    fun deleteTransfer_fragmentTest() {
        val lastParamWithFragment = DeepLinkType.fromURL(
            "$SWISSTRANSFER_PROD_URL/transfers/$FAKE_UUID/delete?delete-signature=$FAKE_SIGNATURE#confirmation"
        )
        assertIs<DeepLinkType.DeleteTransfer>(lastParamWithFragment)
        assertEquals(FAKE_UUID, lastParamWithFragment.transferId)
        assertEquals(FAKE_SIGNATURE, lastParamWithFragment.signature)

        val middleParamWithFragment = DeepLinkType.fromURL(
            "$SWISSTRANSFER_PROD_URL/transfers/$FAKE_UUID/delete?delete-signature=$FAKE_SIGNATURE&signature=$OTHER_SIGNATURE#confirmation"
        )
        assertIs<DeepLinkType.DeleteTransfer>(middleParamWithFragment)
        assertEquals(FAKE_SIGNATURE, middleParamWithFragment.signature)

        val emptyFragment = DeepLinkType.fromURL(
            "$SWISSTRANSFER_PROD_URL/transfers/$FAKE_UUID/delete?delete-signature=$FAKE_SIGNATURE#"
        )
        assertIs<DeepLinkType.DeleteTransfer>(emptyFragment)
        assertEquals(FAKE_SIGNATURE, emptyFragment.signature)

        assertNull(
            DeepLinkType.fromURL("$SWISSTRANSFER_PROD_URL/transfers/$FAKE_UUID/delete?#delete-signature=$FAKE_SIGNATURE")
        )
    }

    @Test
    fun deleteTransfer_legacyURLTest() {
        assertNull(DeepLinkType.fromURL("$SWISSTRANSFER_PROD_URL/d/$FAKE_UUID?delete=$FAKE_SIGNATURE"))
    }

    // OpenTransfer

    @Test
    fun openTransfer_correctURLTest() {
        possibleURLs.forEach { url ->
            assertIs<DeepLinkType.OpenTransfer>(DeepLinkType.fromURL("$url/dl/$FAKE_UUID"))
        }
    }

    @Test
    fun openTransfer_legacyURLTest() {
        possibleURLs.forEach { url ->
            assertNull(DeepLinkType.fromURL("$url/d/$FAKE_UUID"))
        }
    }

    @Test
    fun openTransfer_missingLinkIdTest() {
        assertNull(DeepLinkType.fromURL("$SWISSTRANSFER_PROD_URL/dl/"))
    }

    @Test
    fun openTransfer_incorrectURLTest() {
        assertNull(DeepLinkType.fromURL("$SWISSTRANSFER_PROD_URL/$FAKE_UUID"))
    }

    @Test
    fun openTransfer_extractedValuesTest() {
        val openTransfer = DeepLinkType.fromURL("$SWISSTRANSFER_PROD_URL/dl/$FAKE_UUID")
        assertIs<DeepLinkType.OpenTransfer>(openTransfer)

        assertEquals(FAKE_UUID, openTransfer.linkId)
    }

    // ImportTransferFromExtension

    @Test
    fun importTransferFromExtension_correctURLTest() {
        possibleURLs.forEach { url ->
            assertIs<DeepLinkType.ImportTransferFromExtension>(DeepLinkType.fromURL("$url/import?uuid=1234-5678-9012"))
        }
    }

    @Test
    fun importTransferFromExtension_extractedValuesTest() {
        val importTransfer = DeepLinkType.fromURL("$SWISSTRANSFER_PROD_URL/import?uuid=$FAKE_UUID")
        assertIs<DeepLinkType.ImportTransferFromExtension>(importTransfer)

        assertEquals(FAKE_UUID, importTransfer.uuid)
    }

    @Test
    fun importTransferFromExtension_missingUUIDTest() {
        assertNull(DeepLinkType.fromURL("$SWISSTRANSFER_PROD_URL/import"))
    }

    @Test
    fun importTransferFromExtension_missingUUIDValueTest() {
        assertNull(DeepLinkType.fromURL("$SWISSTRANSFER_PROD_URL/import?uuid="))
    }

    companion object {
        private const val SWISSTRANSFER_PROD_URL = "https://www.swisstransfer.com"
        private const val SWISSTRANSFER_PREPROD_URL = "https://swisstransfer-legacy.preprod.dev.infomaniak.ch"
        private const val SWISSTRANSFER_RANDOM_URL = "https://custom_st_url.ch"

        private val possibleURLs = arrayOf(SWISSTRANSFER_PROD_URL, SWISSTRANSFER_PREPROD_URL, SWISSTRANSFER_RANDOM_URL)

        private val FAKE_UUID = "01a25a69-70fe-7bc6-912a-7026917d51c7"
        private const val FAKE_SIGNATURE = "ab33d9b86a867d1b31b60a224bd6dc1e792f64659e77beca19f160f6973ce76e"
        private const val OTHER_SIGNATURE = "2b646e6a4c03ef126d3b9a3eb1abae56b2951a6d3ad1fd8d750975ae99d3bb5e"
    }
}
