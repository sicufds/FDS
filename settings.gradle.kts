pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven {
            url = uri("https://jitpack.io")
            content {
                includeGroup("com.github.k2-fsa.sherpa-onnx")
                includeModule("com.github.MuntashirAkon.spake2-java", "spake2-java")
            }
        }
    }
}

rootProject.name = "fds-android"
include(":app")
// 1.9.191：本地模型插件（单独的安装包）
include(":plugin-llm")
// 模型运行模块（单独的安装包，用到的人才下载）
include(":plugin-onnx")
// Worker is opt-in. The production pair and disposable emulator have distinct identities.
val securityWorker = providers.gradleProperty("fdsSecurityEmulator").orNull == "true"
val securityArm64 = providers.gradleProperty("fdsSecurityArm64").orNull == "true"
require(!securityArm64 || securityWorker) { "ARM64 security test requires the isolated test profile" }
val productionWorker = providers.gradleProperty("fdsProductionWorker").orNull == "true"
val migrationBridge = providers.gradleProperty("fdsMigrationBridge").orNull == "true"
require(listOf(securityWorker, productionWorker, migrationBridge).count { it } <= 1) {
    "Worker profiles are mutually exclusive"
}
if (securityWorker || productionWorker) {
    include(":security-python-worker")
}
