plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.fds.myapp"
    compileSdk = 35

    defaultConfig {
        // 想改应用名字：改 res/values/strings.xml 里的 app_name
        // 想让手机把它当成另一个应用：改下面这个 id（改了以后要卸载旧的再装）
        applicationId = "com.fds.myapp"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    // 正式签名钥匙来自仓库 Secrets（不存在仓库里）。没配置时用 Android 临时测试签名。
    val ks = rootProject.file("release.keystore")
    val ksPass = System.getenv("APP_KS_PASS")
    if (ks.exists() && !ksPass.isNullOrEmpty()) {
        signingConfigs {
            getByName("debug") {
                storeFile = ks
                storePassword = ksPass
                keyAlias = "app"
                keyPassword = ksPass
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
