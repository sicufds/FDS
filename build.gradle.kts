import java.security.KeyStore
import java.security.MessageDigest

plugins {
    id("com.android.application") version "8.9.1" apply false
    id("org.jetbrains.kotlin.android") version "2.2.20" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.20" apply false
    id("com.chaquo.python") version "17.2.0" apply false
}

// The build receives the public pin only. The existing FDS signing key is
// used later by apksigner, outside Gradle and outside the source checkout.
if (providers.gradleProperty("fdsProductionWorker").orNull == "true" ||
    providers.gradleProperty("fdsMigrationBridge").orNull == "true") {
    require(providers.gradleProperty("fdsSecurityEmulator").orNull != "true")
    val pin = providers.environmentVariable("FDS_PRODUCTION_CERT_SHA256").orNull
        ?.lowercase() ?: error("Missing public production certificate fingerprint")
    require(pin.matches(Regex("[a-f0-9]{64}"))) { "Invalid production certificate fingerprint" }
    val debug = KeyStore.getInstance(file("app/debug.keystore"), "android".toCharArray())
        .getCertificate("androiddebugkey") ?: error("Missing test certificate")
    val testPin = MessageDigest.getInstance("SHA-256").digest(debug.encoded)
        .joinToString("") { "%02x".format(it) }
    require(testPin != pin) { "Public test certificate is forbidden for production" }
    extra["fdsProductionPin"] = pin
}
