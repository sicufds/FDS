import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.chaquo.python")
}

// 内置 Python（用来让 AI 写、跑、测试 Python 代码）。手机上用 Python 3.12；打包机器用自带的 python3 下载第三方库。
chaquopy {
    sourceSets.getByName("main") {
        srcDir(rootProject.file("shared/python").absolutePath)
    }
    defaultConfig {
        version = "3.12"
        // 打包机器上装哪个 python3 就用哪个（只用来下载和整理第三方库，不要求和手机上的 3.12 同一个小版本）
        buildPython("python3")
        // 处理常见文件格式：Excel、PDF、图片（都在手机上本地处理，不联网）
        pip {
            install("openpyxl")
            install("pypdf")
            install("Pillow")
        }
    }
}

// Explicit disposable security profile: separate package; ARM64 only by opt-in for private device testing.
val securityEmulator = providers.gradleProperty("fdsSecurityEmulator").orNull == "true"
val securityArm64 = providers.gradleProperty("fdsSecurityArm64").orNull == "true"
val embeddedPython = providers.gradleProperty("fdsEmbeddedPython").orNull == "true"
val productionWorker = providers.gradleProperty("fdsProductionWorker").orNull == "true"
// Bridge changes distribution only; both signed profiles require the worker.
// Missing or invalid worker must never select the shared-UID interpreter.
val migrationBridge = providers.gradleProperty("fdsMigrationBridge").orNull == "true"
val signedUpdateProfile = productionWorker || migrationBridge
// 1.9.268 创始人决定：正式版也带内嵌隔离 Python（设置里的实验开关，默认关）。签名分发档仍不允许。
require(!embeddedPython || !signedUpdateProfile) { "Embedded Python is not available to signed worker profiles" }
val embeddedPythonDir = layout.buildDirectory.dir("generated/fdsEmbeddedPython").get().asFile
if (embeddedPython) {
    require(listOf("jniLibs/arm64-v8a/libfds_embed_python.so", "jniLibs/x86_64/libfds_embed_python.so", "assets/licenses/MicroPython-LICENSE.txt").all { embeddedPythonDir.resolve(it).isFile }) { "Build test-only native runtime first" }
}
val productionPin = if (signedUpdateProfile)
    rootProject.extra["fdsProductionPin"] as String else ""

android {
    namespace = "app.fds"
    compileSdk = 36
    sourceSets.getByName("main").java.srcDir(rootProject.file("shared/worker-protocol"))
    sourceSets.getByName("main").java.srcDir(rootProject.file("shared/model-wire"))
    // Only the isolated emulator debug variant may substitute model input.
    val fixture = securityEmulator && !signedUpdateProfile
    sourceSets.getByName("debug").java.srcDir(if (fixture) "src/securityFixture/java" else "src/noFixture/java")
    sourceSets.getByName("release").java.srcDir("src/noFixture/java")
    sourceSets.getByName("test").java.srcDir("src/admissionTest/java")
    if (fixture) {
        sourceSets.getByName("androidTest").java.srcDir("src/securityFixtureTest/java")
        sourceSets.getByName("androidTest").java.srcDir("src/admissionTest/java")
    }
    if (signedUpdateProfile) {
        sourceSets.getByName("release").manifest.srcFile("src/productionWorker/AndroidManifest.xml")
    }
    if (securityEmulator) {
        sourceSets.getByName("debug").manifest.srcFile("src/securityProbe/AndroidManifest.xml")
    }
    if (embeddedPython) {
        sourceSets.getByName("main").jniLibs.srcDir(embeddedPythonDir.resolve("jniLibs"))
        sourceSets.getByName("main").assets.srcDir(embeddedPythonDir.resolve("assets"))
    }

    defaultConfig {
        applicationId = if (securityEmulator) "app.fds.android.securitytest" else "app.fds.android"
        manifestPlaceholders["fdsCalcIsolationEnabled"] = (securityEmulator || embeddedPython).toString()
        // 测试包用自己的权限名，否则和正式 FDS 重复声明同名 signature 权限，系统拒装（“软件包冲突”）
        manifestPlaceholders["fdsLlmPermission"] = if (securityEmulator) "app.fds.securitytest.permission.LOCAL_LLM" else "app.fds.permission.LOCAL_LLM"
        manifestPlaceholders["fdsModelPermission"] = if (securityEmulator) "app.fds.securitytest.permission.RUN_MODEL" else "app.fds.permission.RUN_MODEL"
        buildConfigField("boolean", "FDS_WORKER_PRODUCTION", signedUpdateProfile.toString())
        buildConfigField("boolean", "FDS_MIGRATION_BRIDGE", migrationBridge.toString())
        // GPT 的内嵌 Python 实验开关（默认关；由 GPT 的构建档打开）
        buildConfigField("boolean", "FDS_EMBEDDED_PYTHON", embeddedPython.toString())
        buildConfigField("String", "FDS_WORKER_CERT_SHA256", "\""+productionPin+"\"")
        // 最低版本暂定 Android 10（API 29），Phase 0 兼容性测试后再最终确定
        minSdk = 30
        targetSdk = 35
        versionCode = 568
        versionName = "1.9.303"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Phones are 64-bit ARM; leaving out the other CPU types keeps the text-recognition library from bloating the APK.
        ndk {
            abiFilters += listOf(if (securityEmulator && !securityArm64) "x86_64" else "arm64-v8a")
        }
    }

    // Fixed test-signing key, so a new APK can be installed over the old one without uninstalling.
    // For testing only: the password is public. The store version will use a different, private key.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    // 1.9.191：重新打开删代码瘦身（R8）。以前关掉是因为它弄坏了本地模型和语音识别，这两样现在都不在主包里了。
    // 只删用不到的库代码：不改名、不优化，FDS 自己的代码全部保留（见 proguard-rules.pro）。
    buildTypes {
        // Only the standalone release uses the public beta UI and kernel policy.
        getByName("release") {
            buildConfigField("boolean", "FDS_PUBLIC_BETA", (!securityEmulator && !signedUpdateProfile).toString())
        }
        if (signedUpdateProfile) getByName("release") {
            // Unsigned intermediate; only sign-worker-pair.sh may emit verified pair.
            signingConfig = null
            isDebuggable = false
        }
        getByName("debug") {
            buildConfigField("boolean", "FDS_PUBLIC_BETA", "false")
            isMinifyEnabled = !securityEmulator
            // 1.9.198：用户装的包不再是「可调试」的——可调试模式下 Compose 界面明显卡。安全测试包保持可调试。
            isDebuggable = securityEmulator
            proguardFiles(getDefaultProguardFile("proguard-android.txt"), "proguard-rules.pro")
            testProguardFiles("proguard-rules.pro")
        }
    }

    // 控制安装包大小：只保留中文和英文的界面文字，第三方库自带的几十种语言翻译不打包。
    androidResources {
        localeFilters += listOf("zh", "en")
    }

    // 控制安装包大小：原生库（本地模型、语音识别、文字识别）在包里压缩存放，下载的包小很多；
    // 装好后系统会把它们解出来，手机上占用的空间和以前差不多。
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += setOf("DebugProbesKt.bin", "/META-INF/AL2.0", "/META-INF/LGPL2.1", "/META-INF/*.version", "/kotlin/**", "kotlin-tooling-metadata.json", "/META-INF/proguard/**", "/META-INF/com/android/build/gradle/**")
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
        // The local-model library was built with a newer Kotlin than ours; let the compiler read it anyway.
        freeCompilerArgs.add("-Xskip-metadata-version-check")
    }
}

dependencies {
    if (securityEmulator && !signedUpdateProfile) {
        debugImplementation("org.conscrypt:conscrypt-android:2.5.2")
        debugImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
        // Resolve just the JAR. Only the verified copy reaches the classpath.
        val bootstrapJar = configurations.detachedConfiguration(
            project.dependencies.create("com.github.MuntashirAkon.spake2-java:spake2-java:3.0.0@jar")
        ).apply { isTransitive = false }
        val checkedJar = layout.buildDirectory.file("verified-b2/spake2-java-3.0.0.jar")
        val expected = "f7be2826afb0fd4fb2a9c328d4f26adc12fb8b8832413741367f476de4d1a30d"
        val verifyJar = tasks.register("verifyBridgeSpake2") {
            inputs.files(bootstrapJar)
            inputs.property("expectedSha256", expected)
            outputs.file(checkedJar)
            outputs.upToDateWhen { false }
            doLast {
                val bytes = bootstrapJar.singleFile.readBytes()
                val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
                    .joinToString("") { "%02x".format(it) }
                check(digest == expected) { "B2 SPAKE2 artifact checksum mismatch" }
                val dest = checkedJar.get().asFile
                dest.parentFile.mkdirs()
                dest.writeBytes(bytes)
            }
        }
        debugImplementation(files(checkedJar).builtBy(verifyJar))
    }
    implementation(platform("androidx.compose:compose-bom:2025.01.00"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    // code.lua：纯 Java 的 Lua 解释器（隔离运行，无 io/os）
    implementation("org.luaj:luaj-jse:3.0.1")
    // 插件的 JavaScript 隔离环境（代码在系统 WebView 的隔离进程里跑）
    implementation("androidx.javascriptengine:javascriptengine:1.1.1")
    // On-device Chinese text recognition (used to read screens that give no text to accessibility, e.g. games).
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
    // Runs a GGUF model the user imports, on the phone (chat only).
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:rules:1.6.1")
    // 单元测试里用真正的 org.json（手机上用系统自带的）
    testImplementation("org.json:json:20231013")
}

// 构建安装包前先跑单元测试：测试不通过，就不会产出安装包。
// 正式 worker profile 禁用了 debug 变体，改为打 release 包前跑 release 单元测试（测试门槛不降低）。
afterEvaluate {
    if (signedUpdateProfile) tasks.named("assembleRelease") { dependsOn("testReleaseUnitTest") }
    else tasks.named("assembleDebug") { dependsOn("testDebugUnitTest") }
}

// The production profile cannot accidentally produce a publicly signed debug APK.
androidComponents.beforeVariants(androidComponents.selector().withBuildType("debug")) {
    if (signedUpdateProfile) it.enable = false
}
androidComponents.beforeVariants(androidComponents.selector().withBuildType("release")) {
    if (securityArm64 || (embeddedPython && securityEmulator)) it.enable = false
}

// 在系统隔离进程里跑的 Python：打包时按写死的版本和校验值下载，整理进 assets/py（见 tools/pywasm）。
abstract class PreparePython : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) abstract val sources: ConfigurableFileCollection
    @get:Internal abstract val script: RegularFileProperty
    @get:Internal abstract val cache: DirectoryProperty
    @get:OutputDirectory abstract val out: DirectoryProperty
    @get:Inject abstract val exec: ExecOperations
    @TaskAction fun run() { exec.exec { commandLine("python3", script.get().asFile.path, out.get().dir("py").asFile.path, cache.get().asFile.path) } }
}
val preparePython = tasks.register<PreparePython>("preparePython") {
    sources.from(rootProject.fileTree("tools/pywasm"), rootProject.file("shared/python/fds_sandbox.py"), fileTree("src/main/python"))
    script.set(rootProject.file("tools/pywasm/prepare.py"))
    cache.set(File(gradle.gradleUserHomeDir, "fds-python"))
}
androidComponents { onVariants { it.sources.assets?.addGeneratedSourceDirectory(preparePython, PreparePython::out) } }
