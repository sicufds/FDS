plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.chaquo.python")
}

val productionWorker = providers.gradleProperty("fdsProductionWorker").orNull == "true"
val securityArm64 = providers.gradleProperty("fdsSecurityArm64").orNull == "true"
val productionPin = if (productionWorker)
    rootProject.extra["fdsProductionPin"] as String else ""

android {
    namespace = "app.fds.securityworker"
    compileSdk = 36
    buildFeatures { buildConfig = true }
    sourceSets.getByName("main").java.srcDir(rootProject.file("shared/worker-protocol"))
    if (productionWorker) {
        sourceSets.getByName("release").manifest.srcFile("src/productionWorker/AndroidManifest.xml")
    }

    defaultConfig {
        applicationId = if (productionWorker) "app.fds.android.pythonworker.prod" else "app.fds.android.pythonworker"
        manifestPlaceholders["fdsWorkerHost"] = if (productionWorker) "app.fds.android" else "app.fds.android.securitytest"
        manifestPlaceholders["fdsWorkerPermission"] = if (productionWorker)
            "app.fds.android.pythonworker.prod.permission.PREVIEW" else "app.fds.android.pythonworker.permission.PROBE"
        manifestPlaceholders["fdsWorkerLabel"] = if (productionWorker) "FDS Python worker" else "FDS Python worker test"
        buildConfigField("boolean", "FDS_WORKER_PRODUCTION", productionWorker.toString())
        buildConfigField("String", "FDS_WORKER_CERT_SHA256", "\""+productionPin+"\"")
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = if (productionWorker) "1.0.0" else "0.0.1-test"
        ndk { abiFilters += if (productionWorker || securityArm64) "arm64-v8a" else "x86_64" }
    }
    signingConfigs {
        getByName("debug") {
            // Same disposable test signature as the host test APK.
            // Not a production credential.
            storeFile = rootProject.file("app/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        if (productionWorker) getByName("release") {
            // Unsigned intermediate; only sign-worker-pair.sh may emit verified pair.
            signingConfig = null
            isDebuggable = false
        }
    }
    packaging { jniLibs { useLegacyPackaging = true } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

chaquopy {
    sourceSets.getByName("main") {
        srcDir(rootProject.file("shared/python").absolutePath)
    }
    defaultConfig {
        version = "3.12"
        buildPython("python3")
    }
}

androidComponents.beforeVariants(androidComponents.selector().withBuildType("debug")) {
    if (productionWorker) it.enable = false
}
androidComponents.beforeVariants(androidComponents.selector().withBuildType("release")) {
    if (securityArm64) it.enable = false
}
