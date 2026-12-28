package dev.njzy.purevideo.core.update

import android.Manifest
import android.app.AppOpsManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.SigningInfo
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

data class ArchivePackageSnapshot(
    val packageName: String,
    val versionCode: Long,
    val certSha256s: Set<String>,
)

object ApkInstaller {
    private fun extractSigningSha256s(signingInfo: SigningInfo?): Set<String> {
        if (signingInfo == null) return emptySet()
        val sigs =
            if (signingInfo.hasMultipleSigners()) signingInfo.apkContentsSigners
            else signingInfo.signingCertificateHistory
        if (sigs.isNullOrEmpty()) return emptySet()
        val md = MessageDigest.getInstance("SHA-256")
        val out = LinkedHashSet<String>(sigs.size)
        for (sig in sigs) {
            val bytes = md.digest(sig.toByteArray())
            md.reset()
            val hex = bytes.joinToString("") { "%02x".format(it) }
            out.add(hex)
        }
        return out
    }

    fun readInstalledSigningCertSha256s(ctx: Context): Set<String> =
        runCatching {
            val info =
                ctx.packageManager.getPackageInfo(
                    ctx.packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
                )
            extractSigningSha256s(info.signingInfo)
        }.getOrDefault(emptySet())

    fun readArchiveSnapshot(ctx: Context, apkFile: File): ArchivePackageSnapshot? =
        runCatching {
            val info =
                ctx.packageManager.getPackageArchiveInfo(
                    apkFile.absolutePath,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
                ) ?: return null
            ArchivePackageSnapshot(
                packageName = info.packageName.orEmpty(),
                versionCode = info.longVersionCode,
                certSha256s = extractSigningSha256s(info.signingInfo),
            )
        }.getOrNull()

    fun canRequestPackageInstalls(ctx: Context): Boolean =
        runCatching { ctx.packageManager.canRequestPackageInstalls() }.getOrDefault(false)

    fun resolveRequestInstallPackagesOp(): String =
        runCatching {
            AppOpsManager.permissionToOp(Manifest.permission.REQUEST_INSTALL_PACKAGES)
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "android:request_install_packages"

    fun startWatchingInstallPermission(
        ctx: Context,
        onChanged: () -> Unit,
    ): InstallPermissionWatcherHandle? =
        runCatching {
            val appOps = ctx.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return null
            val op = resolveRequestInstallPackagesOp()
            val pkg = ctx.packageName
            val listener =
                AppOpsManager.OnOpChangedListener { changedOp, changedPkg ->
                    if (
                        (changedPkg == null || changedPkg == pkg) &&
                            (changedOp == null || changedOp == op)
                    ) {
                        onChanged()
                    }
                }
            appOps.startWatchingMode(op, pkg, listener)
            object : InstallPermissionWatcherHandle {
                private val stopped = AtomicBoolean(false)

                override fun stop() {
                    if (stopped.compareAndSet(false, true)) {
                        runCatching { appOps.stopWatchingMode(listener) }
                    }
                }
            }
        }.onFailure { err ->
            Log.w(
                "PureVideoUpdate",
                "AppOpsManager install-permission watch unavailable (${err.javaClass.simpleName}): ${err.message}",
            )
        }.getOrNull()

    fun openUnknownSourcesSettings(ctx: Context): Result<Unit> =
        runCatching {
            val intent =
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${ctx.packageName}"),
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            ctx.startActivity(intent)
        }

    fun launchInstall(ctx: Context, apkFile: File): Result<Unit> =
        runCatching {
            require(apkFile.isFile && apkFile.length() > 0L) { "安装包不存在" }
            val authority = "${ctx.packageName}.update.fileprovider"
            val contentUri = FileProvider.getUriForFile(ctx, authority, apkFile)
            val intent =
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(contentUri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            ctx.startActivity(intent)
        }

    fun exportApkToDownloads(ctx: Context, apkFile: File, displayName: String): Result<String> =
        runCatching {
            require(apkFile.isFile && apkFile.length() > 0L) { "安装包不存在" }
            val safeName =
                displayName.trim().ifBlank { apkFile.name }.let {
                    if (it.endsWith(".apk", ignoreCase = true)) it else "$it.apk"
                }
            val resolver = ctx.contentResolver
            val values =
                ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                    put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
                    put(
                        MediaStore.Downloads.RELATIVE_PATH,
                        "${Environment.DIRECTORY_DOWNLOADS}/PureVideo",
                    )
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
            val uri =
                resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: error("无法创建下载目录文件")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    apkFile.inputStream().use { input -> input.copyTo(out, bufferSize = 64 * 1024) }
                } ?: error("无法写入下载目录")
                val doneValues = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                resolver.update(uri, doneValues, null, null)
                "Download/PureVideo/$safeName"
            } catch (t: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw t
            }
        }

    fun openUrlInBrowser(ctx: Context, url: String): Result<Unit> =
        runCatching {
            val clean = url.trim()
            require(clean.startsWith("https://") || clean.startsWith("http://")) { "无效链接" }
            val intent =
                Intent(Intent.ACTION_VIEW, Uri.parse(clean)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            ctx.startActivity(intent)
        }

    fun copyToClipboard(ctx: Context, label: String, text: String): Boolean =
        runCatching {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
            cm.setPrimaryClip(ClipData.newPlainText(label, text))
            true
        }.getOrDefault(false)
}
