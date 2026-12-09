package com.nunatv.app.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import com.nunatv.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

object AppUpdateManager {
    private const val TAG = "AppUpdateManager"

    // Manifest JSON rilis. Disarankan upload sebagai asset "latest.json" di GitHub Release.
    private const val DEFAULT_MANIFEST_URL =
        "https://github.com/18mson/nuna-tv/releases/latest/download/latest.json"

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 20_000

    fun getCurrentVersionCode(): Int = BuildConfig.VERSION_CODE
    fun getCurrentVersionName(): String = BuildConfig.VERSION_NAME

    fun getPreferredAbi(): String {
        val supported = Build.SUPPORTED_ABIS?.toList().orEmpty()
        return when {
            supported.any { it.equals("arm64-v8a", ignoreCase = true) } -> "arm64-v8a"
            supported.any { it.equals("armeabi-v7a", ignoreCase = true) } -> "armeabi-v7a"
            supported.any { it.contains("64") } -> "arm64-v8a"
            else -> "armeabi-v7a"
        }
    }

    fun getUpdatesDir(context: Context): File {
        val dir = File(context.cacheDir, "updates")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    suspend fun checkForUpdate(
        context: Context,
        manifestUrl: String = DEFAULT_MANIFEST_URL
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        val currentCode = getCurrentVersionCode()
        val currentName = getCurrentVersionName()
        try {
            val manifest = fetchManifest(manifestUrl)
            val matched = selectAssetForDevice(manifest.assets)
            val updateAvailable = manifest.versionCode > currentCode && matched != null
            UpdateCheckResult(
                isUpdateAvailable = updateAvailable,
                currentVersionCode = currentCode,
                currentVersionName = currentName,
                manifest = manifest,
                matchedAsset = matched,
                errorMessage = if (manifest.versionCode > currentCode && matched == null) {
                    "Update tersedia, tetapi tidak ada APK yang cocok untuk perangkat ini (${getPreferredAbi()})."
                } else null
            )
        } catch (t: Throwable) {
            Log.e(TAG, "Gagal cek update: ${t.message}", t)
            UpdateCheckResult(
                isUpdateAvailable = false,
                currentVersionCode = currentCode,
                currentVersionName = currentName,
                errorMessage = t.message ?: "Gagal memeriksa pembaruan."
            )
        }
    }

    suspend fun downloadUpdate(
        context: Context,
        asset: UpdateAsset,
        versionName: String,
        onProgress: (Int) -> Unit = {}
    ): File = withContext(Dispatchers.IO) {
        val updatesDir = getUpdatesDir(context)
        val safeVersion = versionName.ifBlank { "latest" }.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val targetFile = File(updatesDir, "nuna-tv-v$safeVersion-${asset.abi}.apk")
        val tempFile = File(updatesDir, "${targetFile.name}.part")

        if (targetFile.exists() && isSha256Match(targetFile, asset.sha256)) {
            onProgress(100)
            return@withContext targetFile
        }
        if (tempFile.exists()) tempFile.delete()

        val connection = (URL(asset.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "NunaTV-Updater/${getCurrentVersionName()}")
            setRequestProperty("Accept", "application/octet-stream")
        }

        try {
            connection.connect()
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("Gagal download APK (HTTP $code)")
            }

            val total = connection.contentLengthLong.takeIf { it > 0L } ?: asset.sizeBytes.takeIf { it > 0L } ?: -1L
            var downloaded = 0L
            var lastProgress = -1

            connection.inputStream.use { input ->
                tempFile.outputStream().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        if (total > 0L) {
                            val progress = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                            if (progress != lastProgress) {
                                lastProgress = progress
                                onProgress(progress)
                            }
                        }
                    }
                    output.flush()
                }
            }

            if (!isSha256Match(tempFile, asset.sha256)) {
                tempFile.delete()
                throw IllegalStateException("Verifikasi SHA256 gagal. File APK tidak valid.")
            }

            if (targetFile.exists()) targetFile.delete()
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }

            // Bersihkan APK update lama agar cache tidak menumpuk
            cleanupOldApks(updatesDir, keep = targetFile)
            onProgress(100)
            targetFile
        } finally {
            connection.disconnect()
        }
    }

    fun canRequestPackageInstalls(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun createUnknownAppSourcesIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            )
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS)
        }
    }

    fun createInstallIntent(context: Context, apkFile: File): Intent {
        val authority = "${context.packageName}.fileprovider"
        val apkUri = FileProvider.getUriForFile(context, authority, apkFile)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun cleanupOldApks(dir: File = File(""), keep: File? = null) {
        val targetDir = if (dir.path.isNotBlank()) dir else return
        if (!targetDir.exists() || !targetDir.isDirectory) return
        targetDir.listFiles()?.forEach { file ->
            val isApk = file.isFile && (file.name.endsWith(".apk", true) || file.name.endsWith(".apk.part", true))
            val shouldKeep = keep != null && file.absolutePath == keep.absolutePath
            if (isApk && !shouldKeep) {
                runCatching { file.delete() }
            }
        }
    }

    fun cleanupUpdateCache(context: Context, keepLatestForVersion: String? = null): Int {
        val dir = getUpdatesDir(context)
        if (!dir.exists()) return 0
        var deleted = 0
        val keepNamePrefix = keepLatestForVersion?.takeIf { it.isNotBlank() }?.let {
            "nuna-tv-v${it.replace(Regex("[^A-Za-z0-9._-]"), "_")}-"
        }

        dir.listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            val isUpdateArtifact = file.name.endsWith(".apk", true) || file.name.endsWith(".apk.part", true)
            if (!isUpdateArtifact) return@forEach

            val keep = keepNamePrefix != null && file.name.startsWith(keepNamePrefix) && file.name.endsWith(".apk", true)
            if (!keep) {
                if (runCatching { file.delete() }.getOrDefault(false)) deleted++
            }
        }
        return deleted
    }

    fun cleanupStaleUpdateArtifacts(context: Context): Int {
        val dir = getUpdatesDir(context)
        if (!dir.exists()) return 0
        var deleted = 0
        val now = System.currentTimeMillis()
        val staleMs = 24L * 60L * 60L * 1000L

        dir.listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            val name = file.name.lowercase(Locale.US)
            val isPart = name.endsWith(".apk.part")
            val isOldApk = name.endsWith(".apk") && (now - file.lastModified() > staleMs)
            if (isPart || isOldApk) {
                if (runCatching { file.delete() }.getOrDefault(false)) deleted++
            }
        }
        return deleted
    }

    fun getDownloadedUpdateFiles(context: Context): List<File> {
        val dir = getUpdatesDir(context)
        return dir.listFiles()
            ?.filter { it.isFile && (it.name.endsWith(".apk", true) || it.name.endsWith(".apk.part", true)) }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
    }

    private fun selectAssetForDevice(assets: List<UpdateAsset>): UpdateAsset? {
        if (assets.isEmpty()) return null
        val preferred = getPreferredAbi()
        return assets.firstOrNull { it.abi.equals(preferred, ignoreCase = true) }
            ?: assets.firstOrNull { preferred == "arm64-v8a" && it.abi.contains("arm64", true) }
            ?: assets.firstOrNull { preferred == "armeabi-v7a" && it.abi.contains("armeabi", true) }
            ?: assets.firstOrNull()
    }

    private fun fetchManifest(manifestUrl: String): UpdateManifest {
        val connection = (URL(manifestUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/json, text/plain, */*")
            setRequestProperty("User-Agent", "NunaTV-Updater/${getCurrentVersionName()}")
        }
        try {
            connection.connect()
            val code = connection.responseCode
            val body = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()
                ?.use { it.readText() }
                .orEmpty()
            if (code !in 200..299) {
                throw IllegalStateException("Gagal memuat manifest update (HTTP $code)")
            }
            return parseManifestJson(body)
        } finally {
            connection.disconnect()
        }
    }

    private fun parseManifestJson(raw: String): UpdateManifest {
        val root = JSONObject(raw)
        val versionCode = root.optInt("versionCode", -1)
        val versionName = root.optString("versionName", "").trim()
        if (versionCode <= 0 || versionName.isBlank()) {
            throw IllegalStateException("Format manifest update tidak valid (versionCode/versionName kosong).")
        }

        val assets = mutableListOf<UpdateAsset>()
        val assetsArray = root.optJSONArray("assets")
        if (assetsArray != null) {
            for (i in 0 until assetsArray.length()) {
                val obj = assetsArray.optJSONObject(i) ?: continue
                parseAssetObject(obj.optString("abi"), obj)?.let { assets += it }
            }
        } else {
            val assetsObj = root.optJSONObject("assets")
            if (assetsObj != null) {
                val keys = assetsObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val obj = assetsObj.optJSONObject(key) ?: continue
                    parseAssetObject(key, obj)?.let { assets += it }
                }
            }
        }

        return UpdateManifest(
            versionCode = versionCode,
            versionName = versionName,
            title = root.optString("title", ""),
            notes = root.optString("notes", ""),
            publishedAt = root.optString("publishedAt", ""),
            mandatory = root.optBoolean("mandatory", false),
            assets = assets
        )
    }

    private fun parseAssetObject(defaultAbi: String, obj: JSONObject): UpdateAsset? {
        val url = obj.optString("url", "").trim()
        if (url.isBlank()) return null
        val abi = obj.optString("abi", defaultAbi).ifBlank { defaultAbi }.trim()
        val sha = obj.optString("sha256", "").trim().lowercase(Locale.US)
        val size = obj.optLong("sizeBytes", obj.optLong("size", 0L))
        return UpdateAsset(
            abi = abi,
            url = url,
            sha256 = sha,
            sizeBytes = size
        )
    }

    private fun isSha256Match(file: File, expectedSha256: String): Boolean {
        if (!file.exists() || file.length() <= 0L) return false
        val expected = expectedSha256.trim().lowercase(Locale.US)
        if (expected.isBlank()) return true // fallback jika manifest tidak menyertakan hash
        val actual = sha256Hex(file)
        return actual.equals(expected, ignoreCase = true)
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
