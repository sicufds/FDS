
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Explicit disposable security profile: separate package; ARM64 only by opt-in for private device testing.
val securityEmulator = providers.gradleProperty("fdsSecurityEmulator").orNull == "true"
// 和正式版并排装的试验包：另一个包名，不碰正式版的数据。Public CI 用它出包。
val sideBySide = providers.gradleProperty("fdsSideBySide").orNull == "true" && !securityEmulator
val securityArm64 = providers.gradleProperty("fdsSecurityArm64").orNull == "true"
val embeddedPython = providers.gradleProperty("fdsEmbeddedPython").orNull == "true"
val productionWorker = providers.gradleProperty("fdsProductionWorker").orNull == "true"
// Bridge changes distribution only; both signed profiles require the worker.
// Missing or invalid worker must never select the shared-UID interpreter.
val migrationBridge = providers.gradleProperty("fdsMigrationBridge").orNull == "true"
val signedUpdateProfile = productionWorker || migrationBridge
// 1.9.268 创始人决定：正式版也带内嵌隔离 Python（设置里的实验开关，默认关）。签名分发档仍不允许。
require(!sideBySide || !signedUpdateProfile) { "Side-by-side trial is not a release profile" }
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
    // Share only the reviewed gateway sources. Never add the full debug source set.
    val gatewayDir = project.file("src/debug/java/app/fds/relay/link")
    val gatewayFiles = setOf("GatewayActivity.kt", "GatewayBrowser.kt", "GatewayCheck.kt", "GatewayRelay.kt", "GatewayVpn.kt", "GatewayIce.kt")
    require(gatewayDir.walkTopDown().filter { it.isFile }.map { it.relativeTo(gatewayDir).path }.toSet() == gatewayFiles)
    sourceSets.getByName("release").java.srcDir(gatewayDir)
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
        applicationId = if (securityEmulator) "app.fds.android.securitytest" else if (sideBySide) "app.fds.android.trial" else "app.fds.android"
        manifestPlaceholders["fdsCalcIsolationEnabled"] = (securityEmulator || embeddedPython).toString()
        // 测试包用自己的权限名，否则和正式 FDS 重复声明同名 signature 权限，系统拒装（“软件包冲突”）
        manifestPlaceholders["fdsLlmPermission"] = if (securityEmulator) "app.fds.securitytest.permission.LOCAL_LLM" else if (sideBySide) "app.fds.trial.permission.LOCAL_LLM" else "app.fds.permission.LOCAL_LLM"
        manifestPlaceholders["fdsModelPermission"] = if (securityEmulator) "app.fds.securitytest.permission.RUN_MODEL" else if (sideBySide) "app.fds.trial.permission.RUN_MODEL" else "app.fds.permission.RUN_MODEL"
        buildConfigField("boolean", "FDS_WORKER_PRODUCTION", signedUpdateProfile.toString())
        buildConfigField("boolean", "FDS_MIGRATION_BRIDGE", migrationBridge.toString())
        // GPT 的内嵌 Python 实验开关（默认关；由 GPT 的构建档打开）
        buildConfigField("boolean", "FDS_EMBEDDED_PYTHON", embeddedPython.toString())
        buildConfigField("String", "FDS_WORKER_CERT_SHA256", "\""+productionPin+"\"")
        // 最低版本暂定 Android 10（API 29），Phase 0 兼容性测试后再最终确定
        minSdk = 30
        targetSdk = 35
        versionCode = 630
        versionName = "1.9.365"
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
            require(!sideBySide || gradle.startParameter.taskNames.none { "Release" in it }) { "Side-by-side trial is debug only" }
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
    implementation("io.github.webrtc-sdk:android:150.7871.10")
    add("implementation", "com.zaneschepke:hevtunnel:1.0.1") { isTransitive = false }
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
    // 内置浏览器：和嵌在网页里、属于别的网站的框说话
    implementation("androidx.webkit:webkit:1.12.1")
    // Runs a GGUF model the user imports, on the phone (chat only).
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // 读 7z、tar、bz2、xz（Apache-2.0；xz 是公有领域）。用不到的部分打包时会删掉
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("org.tukaani:xz:1.10")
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

// 独立 Linux 环境的引擎：每次打包时从 native/linux 的源码编译，不存编译好的文件。
abstract class BuildLinuxEngine : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) abstract val sources: ConfigurableFileCollection
    @get:Internal abstract val script: RegularFileProperty
    @get:Internal abstract val sdk: DirectoryProperty
    @get:Input abstract val abis: ListProperty<String>
    @get:OutputDirectory abstract val out: DirectoryProperty
    @get:Inject abstract val exec: ExecOperations
    @TaskAction fun run() {
        val ndks = sdk.get().asFile.resolve("ndk").listFiles().orEmpty().filter { it.resolve("toolchains/llvm/prebuilt/linux-x86_64/bin/clang").isFile }
        // 优先用写死的版本，和内嵌 Python 一样；没有时用装着的最新一个
        val ndk = ndks.firstOrNull { it.name == "27.2.12479018" } ?: ndks.maxByOrNull { it.name.split('.').joinToString("") { n -> n.padStart(9, '0') } } ?: throw GradleException("需要安装 NDK 27.2.12479018")
        for (abi in abis.get()) exec.exec { commandLine("bash", script.get().asFile.path, ndk.resolve("toolchains/llvm/prebuilt/linux-x86_64/bin").path, if (abi == "x86_64") "x86_64" else "aarch64", out.get().dir(abi).asFile.path) }
    }
}
val buildLinuxEngine = tasks.register<BuildLinuxEngine>("buildLinuxEngine") {
    sources.from(rootProject.fileTree("native/linux") { include("*.c", "*.h", "*.ld", "build.sh") })
    script.set(rootProject.file("native/linux/build.sh"))
    sdk.set(androidComponents.sdkComponents.sdkDirectory)
    abis.set(listOf(if (securityEmulator && !securityArm64) "x86_64" else "arm64-v8a"))
}
androidComponents { onVariants { it.sources.jniLibs?.addGeneratedSourceDirectory(buildLinuxEngine, BuildLinuxEngine::out) } }
