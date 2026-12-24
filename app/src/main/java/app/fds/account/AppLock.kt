package app.fds.account

import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal

/**
 * 应用锁：用手机自己的指纹/面容，失败或不想用时用手机锁屏密码。
 * FDS 不保存任何口令，所以没有“FDS 口令忘记”这回事。
 */
object AppLock {
    fun isOn(context: Context): Boolean =
        context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getBoolean("lock_on", false)

    fun setOn(context: Context, on: Boolean) {
        context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).edit().putBoolean("lock_on", on).apply()
    }

    // 人脸解锁在很多手机上只算“弱”生物识别，所以用 WEAK；再加上锁屏密码兜底
    private val AUTH: Int
        get() = BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL

    private fun deviceSecure(context: Context): Boolean = try {
        context.getSystemService(KeyguardManager::class.java).isDeviceSecure
    } catch (e: Throwable) {
        false
    }

    /** 手机上有没有设置好锁屏密码或生物识别（任一即可）。 */
    fun available(context: Context): Boolean {
        if (deviceSecure(context)) return true
        return try {
            val bm = context.getSystemService(BiometricManager::class.java)
            if (Build.VERSION.SDK_INT >= 30) bm.canAuthenticate(AUTH) == BiometricManager.BIOMETRIC_SUCCESS
            else bm.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
        } catch (e: Throwable) {
            false
        }
    }

    /** 给排查用的一行诊断（不含任何隐私）。 */
    fun diagnose(context: Context): String {
        val secure = try { context.getSystemService(KeyguardManager::class.java).isDeviceSecure.toString() } catch (e: Throwable) { "异常:" + e.javaClass.simpleName }
        val auth = try {
            val bm = context.getSystemService(BiometricManager::class.java)
            (if (Build.VERSION.SDK_INT >= 30) bm.canAuthenticate(AUTH) else bm.canAuthenticate()).toString()
        } catch (e: Throwable) {
            "异常:" + e.javaClass.simpleName
        }
        return "诊断：锁屏已设置=$secure，生物识别检测码=$auth（0 表示可用）"
    }

    /** 弹出系统验证框。成功回调 onOk，取消或失败回调 onFail(原因)。 */
    fun prompt(context: Context, title: String, onOk: () -> Unit, onFail: (String) -> Unit) {
        try {
            val executor = context.mainExecutor
            val builder = BiometricPrompt.Builder(context).setTitle(title)
            if (Build.VERSION.SDK_INT >= 30) builder.setAllowedAuthenticators(AUTH)
            else builder.setNegativeButton("取消", executor) { _, _ -> onFail("已取消") }
            builder.build().authenticate(CancellationSignal(), executor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) = onOk()
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) = onFail(errString?.toString() ?: "验证失败")
            })
        } catch (e: Throwable) {
            onFail("这台手机无法弹出验证框")
        }
    }
}
