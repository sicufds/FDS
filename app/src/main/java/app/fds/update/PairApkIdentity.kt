package app.fds.update

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import java.io.File
import java.security.MessageDigest

/** Preflight app-private downloaded files, before writing installer sessions.
 * The signed digest must ALSO be verified over the exact bytes streamed into
 * the session. PackageInstaller performs the final Android signature check.
 */
internal object PairApkIdentity {
    private const val SERVICE = "app.fds.securityworker.PythonFilePreviewService"
    private const val PERMISSION = "app.fds.android.pythonworker.prod.permission.PREVIEW"

    @Suppress("DEPRECATION")
    fun verify(context: Context, archive: File, artifact: PairRelease.Artifact,
        trustedPin: String): Boolean = try {
        require(archive.isFile && archive.length() == artifact.bytes)
        require(artifact.packageName == PairRelease.HOST || artifact.packageName == PairRelease.WORKER)
        val info = context.packageManager.getPackageArchiveInfo(archive.absolutePath,
            PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_PERMISSIONS or
                PackageManager.GET_SERVICES or PackageManager.GET_ACTIVITIES or
                PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS or
                PackageManager.GET_META_DATA) ?: error("invalid APK")
        val app = info.applicationInfo ?: error("missing application")
        require(info.packageName == artifact.packageName && info.longVersionCode == artifact.versionCode)
        require(info.sharedUserId == null && app.minSdkVersion == 29 &&
            app.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0)
        val cert = info.signingInfo?.apkContentsSigners?.singleOrNull() ?: error("invalid signer")
        val pin = MessageDigest.getInstance("SHA-256").digest(cert.toByteArray())
            .joinToString("") { "%02x".format(it) }
        require(pin == trustedPin && trustedPin.matches(Regex("[a-f0-9]{64}")))
        if (info.packageName == PairRelease.WORKER) {
            require(info.requestedPermissions.orEmpty().isEmpty())
            val declared = info.permissions.orEmpty().singleOrNull() ?: error("invalid worker permission")
            require(declared.name == PERMISSION && declared.packageName == PairRelease.WORKER &&
                declared.protectionLevel and PermissionInfo.PROTECTION_MASK_BASE ==
                    PermissionInfo.PROTECTION_SIGNATURE)
            require(info.activities.orEmpty().isEmpty() && info.receivers.orEmpty().isEmpty() &&
                info.providers.orEmpty().isEmpty())
            require(app.flags and ApplicationInfo.FLAG_ALLOW_BACKUP == 0)
            val service = info.services.orEmpty().singleOrNull() ?: error("invalid worker service")
            require(service.name == SERVICE && service.exported && service.enabled &&
                service.permission == PERMISSION &&
                service.processName == "${PairRelease.WORKER}:file_preview" &&
                service.metaData?.getInt("app.fds.workerprotocol.VERSION", -1) == PairRelease.PROTOCOL)
        } else {
            // Reject an incoming signed host which restores the retired service.
            require(info.services.orEmpty().none {
                it.name.substringAfterLast('.') == "PySandboxService" ||
                    it.processName == ":py" || it.processName == PairRelease.HOST + ":py"
            })
            require(PERMISSION in info.requestedPermissions.orEmpty())
        }
        true
    } catch (_: Exception) { false }
}
