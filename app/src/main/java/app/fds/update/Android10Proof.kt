package app.fds.update

import android.hardware.biometrics.BiometricPrompt
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory

/** API 29 cannot request STRONG | DEVICE_CREDENTIAL. Require a hardware
 * auth-per-operation key and finish the exact operation supplied to System UI. */
internal class Android10Proof private constructor(private val mac: Mac) {
    val crypto = BiometricPrompt.CryptoObject(mac)
    private val nonce = ByteArray(32).also { SecureRandom().nextBytes(it) }
    private val used = AtomicBoolean()

    fun verify(result: BiometricPrompt.AuthenticationResult): Boolean {
        if (!used.compareAndSet(false, true)) return false
        return try {
            result.cryptoObject?.mac === mac && mac.doFinal(nonce).size == 32
        } catch (_: Exception) { false }
    }

    companion object {
        private const val PROVIDER = "AndroidKeyStore"
        private const val ALIAS = "app.fds.sensitive-confirm.api29.hmac.v1"

        // A single reserved alias is replaced for each prompt. There is no
        // stored data encrypted by this key and no reusable authentication.
        @Suppress("DEPRECATION")
        @Synchronized fun prepare(): Android10Proof {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, PROVIDER)
            generator.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                .setKeySize(256)
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationValidityDurationSeconds(-1)
                .setInvalidatedByBiometricEnrollment(true)
                .build())
            val key = generator.generateKey()
            val info = SecretKeyFactory.getInstance(key.algorithm, PROVIDER)
                .getKeySpec(key, KeyInfo::class.java) as KeyInfo
            check(accepts(info.isInsideSecureHardware, info.isUserAuthenticationRequired,
                info.isUserAuthenticationRequirementEnforcedBySecureHardware,
                info.userAuthenticationValidityDurationSeconds))
            return Android10Proof(Mac.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256)
                .apply { init(key) })
        }

        internal fun accepts(hardware: Boolean, required: Boolean, enforced: Boolean, seconds: Int) =
            hardware && required && enforced && seconds == -1
    }
}
