package app.fds.workerprotocol

import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Process
import java.security.MessageDigest

/** Exact, symmetric identity of the two APKs. No caller-supplied identity. */
internal object WorkerIdentity {
    const val HOST_TEST = "app.fds.android.securitytest"
    const val HOST_PROD = "app.fds.android"
    const val WORKER_TEST = "app.fds.android.pythonworker"
    const val WORKER_PROD = "app.fds.android.pythonworker.prod"
    const val SERVICE = "app.fds.securityworker.PythonFilePreviewService"
    const val PROTOCOL = 2
    const val DESCRIPTOR = "app.fds.securityworker.FILE_PREVIEW_V2"

    fun host(production: Boolean) = if (production) HOST_PROD else HOST_TEST
    fun worker(production: Boolean) = if (production) WORKER_PROD else WORKER_TEST
    fun permission(production: Boolean) = if (production)
        "$WORKER_PROD.permission.PREVIEW" else "$WORKER_TEST.permission.PROBE"

    fun workerUid(context: Context, production: Boolean, pin: String): Int? {
        if (context.packageName != host(production)) return null
        val pair = verify(context, production, pin) ?: return null
        if (pair.first.applicationInfo?.uid != Process.myUid()) return null
        return pair.second.applicationInfo?.uid
    }

    fun hostUid(context: Context, production: Boolean, pin: String): Int? {
        if (context.packageName != worker(production)) return null
        val pair = verify(context, production, pin) ?: return null
        if (pair.second.applicationInfo?.uid != Process.myUid()) return null
        return pair.first.applicationInfo?.uid
    }

    @Suppress("DEPRECATION")
    private fun verify(context: Context, production: Boolean, pin: String): Pair<PackageInfo, PackageInfo>? {
        if (production && !pin.matches(Regex("[a-f0-9]{64}"))) return null
        if (!production && pin.isNotEmpty()) return null
        return try {
            val pm = context.packageManager
            val h = host(production)
            val w = worker(production)
            val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_PERMISSIONS
            val host = pm.getPackageInfo(h, flags)
            val worker = pm.getPackageInfo(w, flags or PackageManager.GET_SERVICES or
                PackageManager.GET_ACTIVITIES or PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS)
            val ha = host.applicationInfo ?: return null
            val wa = worker.applicationInfo ?: return null
            if (ha.uid <= 0 || wa.uid <= 0 || ha.uid == wa.uid ||
                host.sharedUserId != null || worker.sharedUserId != null ||
                pm.getPackagesForUid(ha.uid)?.toSet() != setOf(h) ||
                pm.getPackagesForUid(wa.uid)?.toSet() != setOf(w) ||
                worker.requestedPermissions.orEmpty().isNotEmpty() ||
                pm.checkPermission(android.Manifest.permission.INTERNET, w) != PackageManager.PERMISSION_DENIED)
                return null
            val hSign = signer(host) ?: return null
            val wSign = signer(worker) ?: return null
            if (hSign != wSign ||
                pm.checkSignatures(ha.uid, wa.uid) != PackageManager.SIGNATURE_MATCH) return null
            if (production && (hSign != pin ||
                    ha.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 ||
                    wa.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)) return null
            val permission = permission(production)
            val declared = pm.getPermissionInfo(permission, 0)
            if (declared.packageName != w ||
                declared.protectionLevel and PermissionInfo.PROTECTION_MASK_BASE != PermissionInfo.PROTECTION_SIGNATURE ||
                pm.checkPermission(permission, h) != PackageManager.PERMISSION_GRANTED) return null
            val service = pm.getServiceInfo(ComponentName(w, SERVICE), PackageManager.GET_META_DATA)
            if (!service.exported || !service.enabled || service.permission != permission ||
                service.applicationInfo.uid != wa.uid || service.processName != "$w:file_preview" ||
                service.metaData?.getInt("app.fds.workerprotocol.VERSION", -1) != PROTOCOL) return null
            if (production && (worker.services.orEmpty().map { it.name }.toSet() != setOf(SERVICE) ||
                    worker.activities.orEmpty().isNotEmpty() || worker.receivers.orEmpty().isNotEmpty() ||
                    worker.providers.orEmpty().isNotEmpty())) return null
            host to worker
        } catch (_: Exception) { null }
    }

    private fun signer(info: PackageInfo): String? {
        val signing = info.signingInfo ?: return null
        // Require one current signer; old signing history does not authorize an update here.
        val cert = signing.apkContentsSigners?.singleOrNull() ?: return null
        return MessageDigest.getInstance("SHA-256").digest(cert.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
}
