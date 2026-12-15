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
package com.infomaniak.multiplatform_swisstransfer.database

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LegacyRealmCleanupTest {

    @Test
    fun legacyRealmFilesAreMatched() {
        listOf(
            "AppSettings.realm",
            "AppSettings.realm.lock",
            "AppSettings.realm.note",
            "AppSettings.realm.management",
            "Uploads.realm",
            "Transfers--1.realm",
            "Transfers--1.realm.lock",
            "Transfers-123456.realm",
            "Transfers-123456.realm.management",
        ).forEach { assertTrue(isLegacyRealmFileName(it), it) }
    }

    @Test
    fun otherFilesAreNotMatched() {
        listOf(
            "transfers",
            "transfers-wal",
            "transfers-shm",
            "swisstransfer",
            "AppSettings",
            "Transfers-abc.realm",
            "Other.realm",
            "MyAppSettings.realm",
            "AppSettings.realmx",
        ).forEach { assertFalse(isLegacyRealmFileName(it), it) }
    }
}
