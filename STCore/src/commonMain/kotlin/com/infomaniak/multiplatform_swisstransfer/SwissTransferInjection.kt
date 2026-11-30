/*
 * Infomaniak SwissTransfer - Multiplatform
 * Copyright (C) 2024-2026 Infomaniak Network SA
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

import com.infomaniak.multiplatform_swisstransfer.common.interfaces.CrashReportInterface
import com.infomaniak.multiplatform_swisstransfer.common.utils.ApiEnvironment
import com.infomaniak.multiplatform_swisstransfer.data.STUser
import com.infomaniak.multiplatform_swisstransfer.database.DatabaseConfig
import com.infomaniak.multiplatform_swisstransfer.database.DatabaseProvider
import com.infomaniak.multiplatform_swisstransfer.database.controllers.AttestationTokenStorage
import com.infomaniak.multiplatform_swisstransfer.database.getAppDatabase
import com.infomaniak.multiplatform_swisstransfer.managers.AccountManager
import com.infomaniak.multiplatform_swisstransfer.managers.AppSettingsManager
import com.infomaniak.multiplatform_swisstransfer.managers.AttestationTokenManager
import com.infomaniak.multiplatform_swisstransfer.managers.FileManager
import com.infomaniak.multiplatform_swisstransfer.managers.TransferManager
import com.infomaniak.multiplatform_swisstransfer.managers.UploadV2Manager
import com.infomaniak.multiplatform_swisstransfer.network.ApiClientProvider
import com.infomaniak.multiplatform_swisstransfer.network.UnauthorizedHandler
import com.infomaniak.multiplatform_swisstransfer.network.repositories.TransferV2Repository
import com.infomaniak.multiplatform_swisstransfer.network.repositories.UploadV2Repository
import com.infomaniak.multiplatform_swisstransfer.network.repositories.UserInfoRepository
import com.infomaniak.multiplatform_swisstransfer.utils.EmailLanguageUtils
import com.infomaniak.multiplatform_swisstransfer.upload.UploadV2Client

/**
 * SwissTransferInjection is a class responsible for initializing all the classes needed
 * to manage transfers and downloads. It replaces traditional dependency injections
 * and provides centralized access to all functionality via lazily initialized properties and methods.
 * lazily initialized properties and methods.
 *
 * This class serves as the main access point.
 *
 * @property environment Customize client api base url, for example [ApiEnvironment.Prod]
 * @property userAgent Customize client api userAgent.
 * @property databaseNameOrPath Full file path on iOS, just name (without extension) on Android.
 * @property crashReport A crash report interface used to report errors and add breadcrumbs.
 * @property unauthorizedHandler An interface used to handle unauthorized access events (HTTP 401).
 * @property transferManager A manager used to orchestrate transfer operations.
 * @property appSettingsManager A manager used to orchestrate AppSettings operations.
 * @property accountManager A manager used to orchestrate Accounts operations.
 * @property uploadV2Manager A manager used to orchestrate Uploads operations.
 * @property attestationTokenManager A manager used to orchestrate operations of tokens needed for the upload.
 * @property sharedApiUrlCreator A util to help use shared routes.
 */
class SwissTransferInjection(
    private val environment: ApiEnvironment,
    private val userAgent: String,
    private val databaseNameOrPath: String,
    private val crashReport: CrashReportInterface,
    private val unauthorizedHandler: UnauthorizedHandler,
) {

    private val getToken: () -> String? = { (accountManager.currentUser as? STUser.AuthUser)?.token }

    private val appDatabase by lazy {
        val databaseConfig = DatabaseConfig(databaseNameOrPath = databaseNameOrPath)
        DatabaseProvider(databaseConfig).getAppDatabase()
    }
    private val apiClientProvider by lazy {
        ApiClientProvider(
            engine = httpEngine,
            userAgent = userAgent,
            currentUserId = { accountManager.currentUser?.takeIf { it is STUser.AuthUser }?.id },
            crashReport = crashReport,
            unauthorizedHandler = unauthorizedHandler
        )
    }

    private val uploadV2Repository by lazy { UploadV2Repository(apiClientProvider, environment, getToken) }
    private val uploadV2Client by lazy { UploadV2Client(uploadV2Repository) }
    private val transferV2Repository by lazy { TransferV2Repository(apiClientProvider, environment, getToken) }
    private val userInfoRepository: UserInfoRepository by lazy { UserInfoRepository(apiClientProvider, environment, getToken) }

    private val attestationTokenStorage by lazy { AttestationTokenStorage(appDatabase) }

    private val emailLanguageUtils by lazy { EmailLanguageUtils() }

    /** A manager used to orchestrate Transfers operations. */
    val transferManager by lazy {
        TransferManager(
            accountManager,
            appDatabase,
            transferV2Repository,
        )
    }

    /** A manager used to orchestrate Files operations. */
    val fileManager by lazy { FileManager(appDatabase) }

    /** A manager used to orchestrate AppSettings operations. */
    val appSettingsManager by lazy {
        AppSettingsManager(appDatabase, emailLanguageUtils)
    }

    /** A manager used to orchestrate uploads' tokens operations (email token or attestation token). */
    val attestationTokenManager by lazy { AttestationTokenManager(attestationTokenStorage) }

    /** A manager used to orchestrate Accounts operations. */
    val accountManager by lazy {
        AccountManager(
            appDatabase = appDatabase,
            appSettingsManager = appSettingsManager,
            userInfoRepository = userInfoRepository,
        )
    }

    val uploadV2Manager by lazy {
        UploadV2Manager(
            accountManager = accountManager,
            uploadClient = uploadV2Client,
            emailLanguageUtils = emailLanguageUtils,
            appDatabase = appDatabase,
            transferDao = appDatabase.getTransferDao(),
            emailValidationsDao = appDatabase.emailValidationsDao,
            attestationTokenManager = attestationTokenManager,
        )
    }

    /** A util to help use shared routes  */
    val sharedApiUrlCreator by lazy {
        SharedApiUrlCreator(
            environment,
        )
    }
}
