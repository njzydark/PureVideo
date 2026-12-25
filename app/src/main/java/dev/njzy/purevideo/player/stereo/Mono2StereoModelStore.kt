package dev.njzy.purevideo.player.stereo

import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile

/**
 * Version-agnostic extractor for the B3110 system player's `assets/mono2stereo/` subtree.
 *
 * Different system player builds may ship a different model version or file layout. PureVideo
 * intentionally does not pin model versions, file sizes, or hashes at runtime: it copies the
 * current system player's model subtree verbatim and lets the native Mono2Stereo pipeline decide
 * whether it can initialize. A lightweight source snapshot (entry names/sizes/CRCs) is kept only
 * to refresh the cache after a system player update.
 */
internal object Mono2StereoModelStore {
    const val ASSET_ROOT = "assets/mono2stereo"
    const val VERSION_FILE = "version.txt"
    const val CONFIG_FILE = "mono2stereo_sv_module.cpt"
    private const val BUFFER_SIZE = 256 * 1024
    private const val SNAPSHOT_SUFFIX = ".source"

    fun isModelDirUsable(dir: File): Boolean {
        if (!dir.isDirectory) return false
        val config = File(dir, CONFIG_FILE)
        return config.isFile && config.length() > 0L
    }

    fun readApkVersion(apkFile: File): String? =
        runCatching {
            ZipFile(apkFile).use { zip ->
                val entry = zip.getEntry("$ASSET_ROOT/$VERSION_FILE") ?: return null
                zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText().trim() }
                    .takeIf { it.isNotEmpty() }
            }
        }.getOrNull()

    fun readDirVersion(dir: File): String? {
        val versionFile = File(dir, VERSION_FILE)
        if (!versionFile.isFile) return null
        return runCatching { versionFile.readText(Charsets.UTF_8).trim() }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
    }

    fun prepareFromApk(apkFile: File, targetDir: File): Boolean {
        if (!apkFile.isFile) return false
        val apkSnapshot = runCatching { snapshotFromApk(apkFile) }.getOrNull() ?: return false
        if (isModelDirUsable(targetDir) && readSnapshot(targetDir) == apkSnapshot) return true
        val parent = targetDir.parentFile ?: return false
        if (!parent.isDirectory && !parent.mkdirs()) return false
        val stagingDir = File(parent, "${targetDir.name}.tmp")
        stagingDir.deleteRecursively()
        val extracted =
            runCatching { extractToDir(apkFile, stagingDir) }.getOrDefault(false)
        if (!extracted) {
            stagingDir.deleteRecursively()
            return false
        }
        val backupDir = File(parent, "${targetDir.name}.bak")
        backupDir.deleteRecursively()
        val hadExisting = targetDir.exists()
        if (hadExisting && !targetDir.renameTo(backupDir)) {
            stagingDir.deleteRecursively()
            return false
        }
        if (!stagingDir.renameTo(targetDir)) {
            stagingDir.deleteRecursively()
            if (hadExisting) backupDir.renameTo(targetDir)
            return false
        }
        backupDir.deleteRecursively()
        writeSnapshot(targetDir, apkSnapshot)
        return true
    }

    internal fun snapshotFromApk(apkFile: File): String? {
        ZipFile(apkFile).use { zip ->
            val entries = ArrayList<String>()
            val iterator = zip.entries()
            while (iterator.hasMoreElements()) {
                val entry = iterator.nextElement()
                if (entry.isDirectory || !entry.name.startsWith("$ASSET_ROOT/")) continue
                val relative = entry.name.removePrefix("$ASSET_ROOT/")
                if (!isSafeRelativePath(relative)) return null
                entries.add("$relative|${entry.size}|${entry.crc}")
            }
            if (entries.isEmpty()) return null
            entries.sort()
            return entries.joinToString("\n")
        }
    }

    private fun extractToDir(apkFile: File, targetDir: File): Boolean {
        if (!targetDir.mkdirs()) return false
        val rootCanonical = targetDir.canonicalFile
        var fileCount = 0
        var hasConfig = false
        ZipFile(apkFile).use { zip ->
            val iterator = zip.entries()
            while (iterator.hasMoreElements()) {
                val entry = iterator.nextElement()
                if (entry.isDirectory || !entry.name.startsWith("$ASSET_ROOT/")) continue
                val relative = entry.name.removePrefix("$ASSET_ROOT/")
                if (!isSafeRelativePath(relative)) return false
                val destination = File(targetDir, relative)
                val destinationCanonical = destination.canonicalFile
                if (!destinationCanonical.path.startsWith(rootCanonical.path + File.separator)) {
                    return false
                }
                destination.parentFile?.mkdirs()
                zip.getInputStream(entry).use { input ->
                    FileOutputStream(destination).use { output ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                        }
                    }
                }
                fileCount++
                if (relative == CONFIG_FILE && destination.isFile && destination.length() > 0L) {
                    hasConfig = true
                }
            }
        }
        return fileCount > 0 && hasConfig
    }

    private fun isSafeRelativePath(relative: String): Boolean {
        if (
            relative.isBlank() ||
                relative.startsWith("/") ||
                relative.contains('\\') ||
                relative.contains('\u0000')
        ) {
            return false
        }
        return relative.split('/').all { part -> part.isNotEmpty() && part != "." && part != ".." }
    }

    private fun snapshotFile(targetDir: File): File =
        File(targetDir.parentFile ?: File("."), "${targetDir.name}$SNAPSHOT_SUFFIX")

    private fun readSnapshot(targetDir: File): String? =
        runCatching {
            snapshotFile(targetDir).takeIf { it.isFile }?.readText(Charsets.UTF_8)
        }.getOrNull()

    private fun writeSnapshot(targetDir: File, snapshot: String) {
        runCatching {
            val file = snapshotFile(targetDir)
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeText(snapshot, Charsets.UTF_8)
            if (file.exists()) file.delete()
            if (!temp.renameTo(file)) temp.delete()
        }
    }
}
