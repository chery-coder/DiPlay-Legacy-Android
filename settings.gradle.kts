pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "xcertplay"
include(":common")
include(":mobile")
// The DiAuto Android Auto receiver, merged as a library (AGPL-3.0). See docs/AA_MERGE_M0.md.
include(":autoreceiver")
// ICCOA CarLink contract & receiver (AGPL-3.0). See docs/CARLINK_MERGE_C0.md.
include(":carlinkcontract")
include(":carlinkreceiver")
// OpenHC Huawei HiCar receiver (GPL-3.0). See docs/HICAR_MERGE_M0.md.
include(":hicarreceiver")
// include(":automotive")
include(":shared")
include(":maphost")
project(":maphost").projectDir = file("samples/maphost")
include(":home")
project(":home").projectDir = file("samples/home")
// The phone side of Android Auto, as an app: a test peer for the head unit, not a product.
include(":aapphone")
project(":aapphone").projectDir = file("samples/aapphone")
