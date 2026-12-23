package com.nunatv.app.downloader

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.media.MediaExtractor
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.nunatv.app.data.local.DownloadStatus
import com.nunatv.app.data.local.DownloadedVideoEntity
import com.nunatv.app.data.local.NunaDatabase
import com.nunatv.app.data.preferences.AppPreferences
import com.nunatv.app.data.preferences.VideoResolution
import com.nunatv.app.util.CategoryDetector
import com.nunatv.app.util.StorageUtils
import okhttp3.Request
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

class DownloadService : Service() {

    private data class PendingDownload(val url: String, val resolution: VideoResolution, val dir: File)
    private val pendingDownloads = ArrayDeque<PendingDownload>()
    private var drainingQueue = false

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private lateinit var notificationManager: NotificationManager
    // Job coroutine aktif per download — agar bisa dibatalkan via ACTION_CANCEL
    private var activeDownloadJob: Job? = null
    private var activeRecordId: Long = -1L
    private var activeVideoId: String = ""

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action

        // Handle cancel request
        if (action == ACTION_CANCEL) {
            handleCancel()
            return START_NOT_STICKY
        }

        val videoUrl = intent?.getStringExtra(EXTRA_URL)
        val resolutionName = intent?.getStringExtra(EXTRA_RESOLUTION) ?: VideoResolution.HIGH.name
        val destDirPath = intent?.getStringExtra(EXTRA_DEST_DIR)

        if (videoUrl.isNullOrEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }

        val resolution = VideoResolution.fromLabel(resolutionName)
        val destDir = if (destDirPath != null) File(destDirPath) else StorageUtils.getDefaultDownloadDir(this)

        // Mulai Foreground Service dengan initial notification
        startForegroundWithNotification("Menyiapkan unduhan...", 0)

        // Jalankan proses download — simpan job agar bisa dicancel
        synchronized(pendingDownloads) { pendingDownloads.addLast(PendingDownload(videoUrl, resolution, destDir)) }
        drainQueue()

        return START_NOT_STICKY
    }

    private fun drainQueue() {
        if (drainingQueue) return
        drainingQueue = true
        activeDownloadJob = serviceScope.launch {
            try {
                while (true) {
                    val next = synchronized(pendingDownloads) { pendingDownloads.removeFirstOrNull() } ?: break
                    processDownload(next.url, next.resolution, next.dir)
                }
            } finally {
                drainingQueue = false
                activeDownloadJob = null
                ServiceCompat.stopForeground(this@DownloadService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                notificationManager.cancel(NOTIFICATION_ID)
                stopSelf()
            }
        }
    }

    private fun handleCancel() {
        activeDownloadJob?.cancel()
        activeDownloadJob = null
        // Hapus record dari DB dan bersihkan file parsial
        if (activeRecordId >= 0L) {
            serviceScope.launch {
                try {
                    val database = NunaDatabase.getInstance(applicationContext)
                    database.videoDao().deleteVideoById(activeRecordId)
                    if (activeVideoId.isNotBlank()) {
                        val destDir = StorageUtils.getDefaultDownloadDir(applicationContext)
                        cleanupPartialFiles(destDir, activeVideoId)
                    }
                } catch (_: Throwable) {}
            }
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        notificationManager.cancel(NOTIFICATION_ID)
        stopSelf()
    }

    private suspend fun processDownload(
        videoUrl: String,
        resolution: VideoResolution,
        destDir: File
    ) {
        try {
            processDownloadInternal(videoUrl, resolution, destDir)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Tanpa penanganan ini exception apa pun di tengah proses (mis. Room,
            // deteksi kategori, inisialisasi Python) akan membunuh coroutine dan
            // meninggalkan record QUEUED 0% + foreground service menggantung selamanya.
            Log.e(TAG, "Download gagal total: ${e.message}", e)
            try {
                val extractedId = com.nunatv.app.ui.screens.browser.YoutubeWebViewClient.extractVideoId(
                    YoutubeDlManager.cleanUrl(videoUrl)
                )
                if (!extractedId.isNullOrBlank()) {
                    val dao = NunaDatabase.getInstance(applicationContext).videoDao()
                    val orphan = dao.getVideoByVideoId(extractedId)
                    if (orphan != null && (
                        orphan.status == DownloadStatus.QUEUED ||
                            orphan.status == DownloadStatus.DOWNLOADING
                        )
                    ) {
                        cleanupPartialFiles(destDir, extractedId)
                        dao.deleteVideoById(orphan.id)
                    }
                }
            } catch (_: Throwable) {
            }
            showFailedNotification("Download Gagal", e.message ?: "Kesalahan tidak terduga")
            DownloadEventBus.emitError(
                DownloadErrorEvent(
                    videoTitle = "Video YouTube",
                    message = "Download gagal: ${e.message ?: "Kesalahan tidak terduga"}",
                    isStorageFull = false
                )
            )
            Log.d(TAG, "Queue melanjutkan item berikutnya setelah kegagalan")
        }
    }

    private suspend fun processDownloadInternal(
        videoUrl: String,
        resolution: VideoResolution,
        destDir: File
    ) {
        val targetUrl = YoutubeDlManager.cleanUrl(videoUrl)
        val extractedId = com.nunatv.app.ui.screens.browser.YoutubeWebViewClient.extractVideoId(targetUrl)
        val database = NunaDatabase.getInstance(applicationContext)
        val dao = database.videoDao()

        // Cegah duplikasi unduhan jika video sudah tersimpan atau sedang diunduh
        if (!extractedId.isNullOrBlank()) {
            val existing = dao.getVideoByVideoId(extractedId)
            val isCompletedFile = existing != null &&
                existing.status == DownloadStatus.COMPLETED &&
                existing.localFilePath.isNotEmpty() && File(existing.localFilePath).exists()
            // Record QUEUED/DOWNLOADING yang bukan milik job aktif saat ini adalah
            // orphan dari proses yang mati di tengah unduhan. Dulu record seperti ini
            // memblokir unduhan ulang selamanya lewat guard di bawah (kartu stuck 0%).
            val isStaleOrphan = existing != null &&
                (existing.status == DownloadStatus.DOWNLOADING || existing.status == DownloadStatus.QUEUED) &&
                !(existing.id == activeRecordId && activeDownloadJob?.isActive == true)
            if (isStaleOrphan && existing != null) {
                Log.w(TAG, "Membersihkan record unduhan orphan $extractedId (stuck 0%), mencoba ulang.")
                dao.deleteVideoById(existing.id)
            } else if (existing != null && (isCompletedFile ||
                    existing.status == DownloadStatus.DOWNLOADING ||
                    existing.status == DownloadStatus.QUEUED)
            ) {
                Log.d(TAG, "Video $extractedId sudah ada atau sedang diunduh, melewati duplikat.")
                return
            }
        }

        // 0. Cek kapasitas penyimpanan sebelum memulai download
        val initialStorage = StorageUtils.getStorageInfo(destDir)
        if (initialStorage.availableBytes > 0L &&
            initialStorage.availableBytes < StorageUtils.MIN_REQUIRED_FOR_DOWNLOAD_BYTES
        ) {
            val availStr = StorageUtils.formatFileSize(initialStorage.availableBytes)
            val minStr = StorageUtils.formatFileSize(StorageUtils.MIN_REQUIRED_FOR_DOWNLOAD_BYTES)
            val msg = "Penyimpanan tidak cukup untuk mengunduh video. Sisa ruang tersedia: $availStr (minimal butuh $minStr). Hapus beberapa video di Home terlebih dahulu."
            showFailedNotification("Penyimpanan Tidak Cukup", "Tersisa $availStr")
            DownloadEventBus.emitError(
                DownloadErrorEvent(
                    videoTitle = "Video YouTube",
                    message = msg,
                    isStorageFull = true
                )
            )
            stopForeground(STOP_FOREGROUND_REMOVE)
            return
        }

        // 1. Segera masukkan record awal (0% / skeleton) ke Room agar kartu langsung tampil instan di Home
        val initialVideoId = extractedId ?: targetUrl.substringAfter("v=").substringBefore("&")
        val initialThumb = if (!extractedId.isNullOrBlank()) "https://img.youtube.com/vi/$extractedId/hqdefault.jpg" else ""
        val initialEntity = DownloadedVideoEntity(
            videoId = initialVideoId,
            originalUrl = targetUrl,
            title = "",
            author = "",
            thumbnailUrl = initialThumb,
            resolution = resolution.label,
            durationSeconds = 0L,
            category = "Umum",
            status = DownloadStatus.QUEUED,
            progress = 0
        )
        val recordId = dao.insertVideo(initialEntity)
        activeRecordId = recordId
        activeVideoId = initialVideoId // akan diperbarui setelah info diambil

        // 2. Ambil metadata ringan & deteksi kategori lalu perbarui metadata kartu.
        // Dulu fase ini menjalankan yt-dlp getInfo() penuh (startup Python + sampai
        // 3 ekstraksi client berurutan) dan ekstraksi yang sama diulang lagi di fase
        // download, sehingga unduhan terasa lama untuk memulai. Sekarang metadata
        // diambil dari cache resolve pemutaran / satu request Innertube cepat; bila
        // gagal, langsung lanjut ke unduhan dengan judul/thumbnail fallback dari id.
        updateNotification("Mengambil info video...", 0, indeterminate = true)
        val info = try {
            withTimeoutOrNull(15_000L) {
                YoutubeDlManager.getFastVideoInfo(applicationContext, targetUrl)
            }
        } catch (_: Throwable) {
            null
        }
        val videoId = info?.id ?: initialVideoId
        activeVideoId = videoId // perbarui dengan id final
        val title = info?.title?.ifBlank { null } ?: "YouTube Video ($videoId)"
        val uploader = info?.uploader ?: ""
        val thumbnailUrl = info?.thumbnailUrl?.ifBlank { null }
            ?: "https://img.youtube.com/vi/$videoId/hqdefault.jpg"
        val duration = info?.durationSeconds ?: 0L

        val appPreferences = AppPreferences(applicationContext)
        val existingCategories = try {
            appPreferences.customCategories.first()
        } catch (_: Throwable) {
            emptySet()
        }
        val detectedCategory = CategoryDetector.detectCategory(
            title = title,
            uploader = uploader,
            ytCategories = info?.categories,
            tags = info?.tags,
            existingCategories = existingCategories
        )
        if (detectedCategory != "Umum" && existingCategories.none { it.equals(detectedCategory, ignoreCase = true) }) {
            appPreferences.addCategory(detectedCategory)
        }

        dao.updateMetadata(
            id = recordId,
            videoId = videoId,
            title = title,
            author = uploader,
            thumbnailUrl = thumbnailUrl,
            durationSeconds = duration,
            category = detectedCategory,
            status = DownloadStatus.DOWNLOADING
        )

        val isAudioOnly = resolution == VideoResolution.AUDIO || resolution == VideoResolution.AUDIO_ONLY
        val estimate = try {
            withTimeoutOrNull(15_000L) {
                YoutubeDlManager.estimateDownloadSize(
                    applicationContext,
                    targetUrl,
                    if (isAudioOnly) 360 else resolution.preferredHeight
                )
            }
        } catch (_: Throwable) {
            null
        }
        if (estimate != null) {
            dao.updateEstimatedSize(recordId, estimate)
            updateNotification("Perkiraan ${StorageUtils.formatFileSize(estimate)} • $title", 0, indeterminate = true)
        }

        // 3. Mulai Download — coba jalur cepat langsung (OkHttp HTTP/1.1 IPv4-pinned
        //    + paralel video/audio + native MediaMuxer) sebelum fallback ke yt-dlp.
        var usedLowFallback = false
        updateNotification("Mengunduh cepat • $title", 0, indeterminate = true)
        var fastDownloadedFile: File? = null
        repeat(3) { attempt ->
            if (fastDownloadedFile != null) return@repeat
            fastDownloadedFile = YoutubeDlManager.downloadVideoFast(
                context = applicationContext,
                videoUrl = targetUrl,
                title = title,
                preferredHeight = if (isAudioOnly) 0 else resolution.preferredHeight,
                isAudioOnly = isAudioOnly,
                destDirectory = destDir,
                targetVideoBitrateKbps = resolution.targetVideoBitrateKbps,
                targetAudioBitrateKbps = resolution.targetAudioBitrateKbps,
                transcodeHeight = resolution.transcodeHeight
            ) { progress, _, stageDesc ->
                if (stageDesc.contains("Rendah sebagai fallback", ignoreCase = true)) usedLowFallback = true
                val progressInt = progress.toInt().coerceIn(0, 100)
                updateNotification("$title • $stageDesc", progressInt, indeterminate = progressInt <= 0 || progressInt >= 94)
                serviceScope.launch { dao.updateProgress(recordId, progressInt, DownloadStatus.DOWNLOADING) }
            }
            if (fastDownloadedFile == null) {
                val reason = YoutubeDlManager.lastResolveError.orEmpty()
                val retryable = reason.contains("HTTP 403", true) ||
                    reason.contains("HTTP 429", true) || reason.contains("timeout", true) ||
                    reason.contains("network", true)
                if (retryable && attempt < 2) delay((attempt + 1) * 1500L) else return@repeat
            }
        }

        val result: Result<File> = if (fastDownloadedFile != null && fastDownloadedFile.exists()) {
            Log.d(TAG, "Fast direct download selesai untuk $videoId: ${fastDownloadedFile.name} (${fastDownloadedFile.length()} bytes)")
            Result.success(fastDownloadedFile)
        } else {
            val reason = YoutubeDlManager.lastResolveError?.takeIf { it.isNotBlank() }
                ?: "Gagal mengunduh stream video langsung (format tidak didukung atau koneksi terputus)"
            // Login YouTube adalah opsi tambahan, bukan prasyarat download.
            // Jangan mengubah error anonim menjadi instruksi login karena visitorData
            // dan client anonim tetap dicoba oleh resolver.
            val friendlyReason = when {
                reason.contains("LOGIN_REQUIRED", true) || reason.contains("not a bot", true) ->
                    "YouTube menolak akses anonim untuk video ini. Coba lagi nanti atau gunakan sesi YouTube."
                reason.contains("UNPLAYABLE", true) || reason.contains("not available", true) ->
                    "Video tidak tersedia dari server YouTube saat ini."
                reason.contains("HTTP 429", true) ->
                    "YouTube sedang membatasi permintaan. Tunggu beberapa saat lalu coba lagi."
                else -> reason
            }
            Result.failure(Exception(friendlyReason))
        }

        // 4. Update Database Sesuai Hasil
        result.fold(
            onSuccess = { downloadedFile ->
                if (usedLowFallback) {
                    dao.updateResolution(recordId, "Rendah (fallback)")
                    Log.d(TAG, "Kualitas kartu diperbarui menjadi Rendah (fallback) untuk $videoId")
                }
                var finalTitle = title
                var finalUploader = uploader
                var finalThumb = thumbnailUrl
                var finalDuration = duration

                // Jika metadata awal belum lengkap (mis. title masih fallback), ambil ulang dari
                // cache resolve yang baru saja terisi oleh downloadVideoFast.
                if (finalTitle.startsWith("YouTube Video (") || finalUploader.isBlank()) {
                    val refreshed = try {
                        YoutubeDlManager.getFastVideoInfo(applicationContext, targetUrl)
                    } catch (_: Throwable) {
                        null
                    }
                    if (refreshed != null) {
                        if (refreshed.title.isNotBlank()) finalTitle = refreshed.title
                        if (refreshed.uploader.isNotBlank()) finalUploader = refreshed.uploader
                        if (refreshed.thumbnailUrl.isNotBlank()) finalThumb = refreshed.thumbnailUrl
                        if (refreshed.durationSeconds > 0L) finalDuration = refreshed.durationSeconds
                    }
                }

                // Simpan cover thumbnail ke file lokal agar tetap tampil saat offline.
                val localCoverPath = downloadCoverThumbnail(finalThumb, destDir, videoId)
                if (!localCoverPath.isNullOrBlank()) {
                    finalThumb = localCoverPath
                }

                dao.updateMetadata(
                    id = recordId,
                    videoId = videoId,
                    title = finalTitle,
                    author = finalUploader,
                    thumbnailUrl = finalThumb,
                    durationSeconds = finalDuration,
                    category = detectedCategory,
                    status = DownloadStatus.DOWNLOADING
                )
                dao.markCompleted(
                    id = recordId,
                    filePath = downloadedFile.absolutePath,
                    fileSize = downloadedFile.length(),
                    codec = detectCodec(downloadedFile)
                )
                val subtitlePath = downloadSubtitle(videoId, info?.subtitleUrl, destDir)
                if (!subtitlePath.isNullOrBlank()) dao.updateSubtitlePath(recordId, subtitlePath)
                showCompletedNotification(finalTitle)
            },
            onFailure = { error ->
                Log.e(TAG, "Download gagal: ${error.message}", error)
                // Hapus otomatis record dari Room Database dan bersihkan file parsial/temp jika gagal
                dao.deleteVideoById(recordId)

                val errMsg = error.message ?: ""
                val availAfter = StorageUtils.getStorageInfo(destDir).availableBytes
                val isStorageFull = errMsg.contains("No space", ignoreCase = true) ||
                    errMsg.contains("ENOSPC", ignoreCase = true) ||
                    errMsg.contains("not enough space", ignoreCase = true) ||
                    (availAfter in 1 until StorageUtils.MIN_REQUIRED_FOR_DOWNLOAD_BYTES)

                val displayMessage = if (isStorageFull) {
                    "Download \"$title\" gagal karena ruang penyimpanan tidak cukup (sisa ruang: ${StorageUtils.formatFileSize(availAfter)}). Silakan hapus beberapa video di Home."
                } else {
                    "Download \"$title\" gagal: ${errMsg.ifBlank { "Kesalahan jaringan atau video tidak tersedia" }}"
                }
                showFailedNotification(
                    if (isStorageFull) "Penyimpanan Tidak Cukup" else "Download Gagal",
                    displayMessage
                )
                DownloadEventBus.emitError(
                    DownloadErrorEvent(
                        videoTitle = title,
                        message = displayMessage,
                        isStorageFull = isStorageFull
                    )
                )
            }
        )

        // Selesai: hapus notifikasi progres download agar tidak menempel di panel notifikasi
        // Foreground service tetap hidup sampai drainQueue menghabiskan antrean.
    }

    private fun detectCodec(file: File): String {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            val codecs = (0 until extractor.trackCount).mapNotNull { index ->
                extractor.getTrackFormat(index).getString(android.media.MediaFormat.KEY_MIME)
            }
            codecs.joinToString("+") { mime ->
                when {
                    mime.contains("av01", true) -> "AV1"
                    mime.contains("vp9", true) -> "VP9"
                    mime.contains("hevc", true) -> "HEVC"
                    mime.contains("avc", true) -> "H.264"
                    mime.contains("opus", true) -> "Opus"
                    mime.contains("mp4a", true) -> "AAC"
                    else -> mime.substringAfter('/').uppercase()
                }
            }
        } catch (_: Throwable) {
            ""
        } finally {
            extractor.release()
        }
    }

    private fun downloadSubtitle(videoId: String, url: String?, destDir: File): String? {
        if (url.isNullOrBlank()) return null
        return try {
            val subtitleFile = File(destDir, "$videoId.id.vtt")
            val subtitleUrl = if (url.contains("fmt=")) url else "$url&fmt=vtt"
            val request = Request.Builder().url(subtitleUrl).get().build()
            FastHttpClient.fastApiClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val text = response.body?.string().orEmpty()
                if (text.isBlank()) return null
                subtitleFile.writeText(text)
                subtitleFile.absolutePath
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun startForegroundWithNotification(title: String, progress: Int) {
        val notification = buildNotification(title, progress, indeterminate = true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(content: String, progress: Int, indeterminate: Boolean) {
        val notification = buildNotification(content, progress, indeterminate)
        notificationManager.notify(NOTIFICATION_ID, notification)
    }

    private fun buildNotification(content: String, progress: Int, indeterminate: Boolean): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Nuna TV Downloader")
            .setContentText(content)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setProgress(100, progress, indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun showCompletedNotification(title: String) {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Download Selesai")
            .setContentText(title)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setAutoCancel(true)
            .build()
        notificationManager.notify(System.currentTimeMillis().toInt(), notification)
    }

    private fun downloadCoverThumbnail(url: String, destDir: File, videoId: String): String? {
        if (url.isBlank() || !url.startsWith("http", ignoreCase = true) || videoId.isBlank()) return null
        return try {
            val coverFile = File(destDir, "$videoId.jpg")
            val req = Request.Builder().url(url).get().build()
            FastHttpClient.fastApiClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val bytes = resp.body?.bytes() ?: return null
                if (bytes.isEmpty()) return null
                coverFile.writeBytes(bytes)
                coverFile.absolutePath
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Gagal mengunduh cover thumbnail: ${e.message}")
            null
        }
    }

    private fun cleanupPartialFiles(destDir: File, videoId: String) {
        try {
            if (!destDir.exists()) return
            destDir.listFiles()?.forEach { file ->
                val name = file.name
                val matchesVideo = videoId.isNotEmpty() && name.contains("[$videoId]")
                val isTempFile = name.endsWith(".part") || name.endsWith(".ytdl") || name.endsWith(".temp")
                if (file.isFile && matchesVideo && (isTempFile || file.length() == 0L)) {
                    file.delete()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Gagal membersihkan file parsial: ${e.message}")
        }
    }

    private fun showFailedNotification(title: String, reason: String) {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Download Gagal (Dihapus Otomatis)")
            .setContentText("$title: $reason")
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setAutoCancel(true)
            .build()
        notificationManager.notify(System.currentTimeMillis().toInt(), notification)
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "DownloadService"
        const val CHANNEL_ID = "nuna_tv_downloads_channel"
        const val NOTIFICATION_ID = 1001

        const val EXTRA_URL = "extra_video_url"
        const val EXTRA_RESOLUTION = "extra_resolution"
        const val EXTRA_DEST_DIR = "extra_dest_dir"
        const val ACTION_CANCEL = "com.nunatv.app.action.CANCEL_DOWNLOAD"

        fun start(context: Context, videoUrl: String, resolutionName: String, destDir: String? = null) {
            val intent = Intent(context, DownloadService::class.java).apply {
                putExtra(EXTRA_URL, videoUrl)
                putExtra(EXTRA_RESOLUTION, resolutionName)
                putExtra(EXTRA_DEST_DIR, destDir)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun cancel(context: Context) {
            val intent = Intent(context, DownloadService::class.java).apply {
                action = ACTION_CANCEL
            }
            context.startService(intent)
        }
    }
}
