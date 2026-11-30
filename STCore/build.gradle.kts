plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidKmpLibrary)
    alias(libs.plugins.skie)
    id("infomaniak.kotlinMultiplatform")
    id("infomaniak.publishPlugin")
}

private val commonProject = project(":STCommon")

kotlinMultiplatformConfig {
    appleExportedProjects = listOf(
        commonProject,
        project(":STNetwork"),
        project(":STDatabase"),
    )
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(commonProject)
            api(libs.ktor.client.core)
            api(libs.compose.runtime.annotations)
            api(project(":STDatabase"))
            api(project(":STNetwork"))
            implementation(project(":STUpload"))
        }
        androidMain.dependencies {
            implementation(libs.ktor.client.okhttp)
        }
        appleMain.dependencies {
            implementation(libs.ktor.client.darwin)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
