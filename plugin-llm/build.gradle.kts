plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 1.9.191：本地模型插件。llama.cpp 的原生库（装好后约 35MB）只在这个单独的安装包里，主程序不再带。
// 必须和主程序用同一把钥匙签名：服务用 signature 权限保护，只有 FDS 能连。
android {
    namespace = "app.fds.plugin.llm"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.fds.plugin.llm"
        minSdk = 29
        targetSdk = 35
        versionCode = 3
        versionName = "1.0.2"
        ndk { abiFilters += listOf("arm64-v8a") }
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
    packaging { jniLibs { useLegacyPackaging = true } }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("io.github.ljcamargo:llamacpp-kotlin:0.4.0")
}
