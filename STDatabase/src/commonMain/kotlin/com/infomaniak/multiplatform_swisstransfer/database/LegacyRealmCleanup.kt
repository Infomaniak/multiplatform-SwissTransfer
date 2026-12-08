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

import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch

/**
 * Matches the files of the Realm databases that were used before Room (`AppSettings.realm`, `Uploads.realm`
 * and `Transfers-<userId>.realm`), along with their companion files and directories created by Realm
 * (`.lock`, `.note`, `.management`…).
 */
private val legacyRealmFileNameRegex = Regex("""^(AppSettings|Uploads|Transfers--?\d+)\.realm(\..+)?$""")

internal fun isLegacyRealmFileName(fileName: String): Boolean = legacyRealmFileNameRegex.matches(fileName)

internal fun DatabaseProvider.deleteLegacyRealmFilesInBackground() {
    @OptIn(DelicateCoroutinesApi::class)
    GlobalScope.launch(Dispatchers.IO) {
        // Failures are ignored, deletion will be attempted again on the next launch.
        runCatching { deleteLegacyRealmFiles() }
    }
}
