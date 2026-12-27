plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 模型运行模块：ONNX Runtime 只在这个单独的安装包里，用到的人才下载，主程序不带。
// 必须和主程序用同一把钥匙签名：服务用 signature 权限保护，只有 FDS 能连。
val emulator = providers.gradleProperty("fdsSecurityEmulator").orNull == "true"

android {
    namespace = "app.fds.plugin.onnx"
    compileSdk = 36
    ndkVersion = "27.2.12479018"
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    sourceSets.getByName("main").java.srcDir(rootProject.file("shared/model-wire"))
    defaultConfig {
        applicationId = "app.fds.plugin.onnx"
        minSdk = 30
        targetSdk = 35
        versionCode = 2
        versionName = "1.1.0"
        manifestPlaceholders["fdsModelPermission"] = if (emulator) "app.fds.securitytest.permission.RUN_MODEL" else "app.fds.permission.RUN_MODEL"
        ndk { abiFilters += if (emulator) "x86_64" else "arm64-v8a" }
    }
    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file("app/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // 下载包小一些，装好后系统再解开
    packaging { jniLibs { useLegacyPackaging = true } }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
}
