plugins {
    id("com.android.application") version "8.9.1"
}
android {
    namespace = "app.fds.experiment.wifiprobe"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.fds.experiment.wifiprobe.v4"
        minSdk = 30
        targetSdk = 35
        versionCode = 4
        versionName = "0.3.1"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
