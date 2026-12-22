package com.nunatv.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.util.Log
import com.nunatv.app.data.local.NunaDatabase
import com.nunatv.app.downloader.DownloadService
import com.nunatv.app.updater.AppUpdateManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class NunaTvApplication : Application() {

    lateinit var database: NunaDatabase
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this

        // Prioritaskan IPv4 untuk mempercepat koneksi network dan mencegah timeout IPv6 di Android
        System.setProperty("java.net.preferIPv4Stack", "true")
        System.setProperty("java.net.preferIPv6Addresses", "false")

        // 1. Inisialisasi Room Database
        database = NunaDatabase.getInstance(this)

        // 2. Inisialisasi Notification Channel untuk Foreground Service
        createNotificationChannel()

        // 3. Inisialisasi youtubedl-android & FFmpeg secara asynchronous di background
        CoroutineScope(Dispatchers.IO).launch {
            try {
                // Bersihkan sisa APK update yang tertinggal (mis. .part / file lama) agar storage tidak menumpuk
                val cleanedUpdateFiles = AppUpdateManager.cleanupStaleUpdateArtifacts(applicationContext)
                if (cleanedUpdateFiles > 0) {
                    Log.d(TAG, "Membersihkan $cleanedUpdateFiles file cache update APK")
                }

                // Bersihkan sisa record gagal sebelumnya secara otomatis
                database.videoDao().deleteAllFailed()

                // Bersihkan record unduhan orphan (QUEUED/DOWNLOADING) dari proses
                // sebelumnya yang mati di tengah jalan; tanpa ini kartu video
                // menggantung di 0% di Beranda dan tidak bisa diunduh ulang.
                database.videoDao().deleteStaleDownloads()

                // Pulihkan video offline yang ada di folder internal maupun Download/NunaTV jika belum terdaftar di database
                val recoveredInternal = com.nunatv.app.util.StorageUtils.scanAndImportVideos(
                    applicationContext,
                    database.videoDao(),
                    com.nunatv.app.util.StorageUtils.getDefaultDownloadDir(applicationContext)
                )
                val recoveredPublic = com.nunatv.app.util.StorageUtils.scanAndImportVideos(
                    applicationContext,
                    database.videoDao(),
                    com.nunatv.app.util.StorageUtils.getPublicDownloadDir()
                )
                if (recoveredInternal + recoveredPublic > 0) {
                    Log.d(TAG, "Memulihkan ${recoveredInternal + recoveredPublic} video offline ke database")
                }

                // Hangatkan visitorData lebih awal agar play pertama tidak membayar
                // fetch homepage di jalur kritis. Kegagalan di sini tidak fatal.
                try {
                    val visitorData = com.nunatv.app.downloader.YoutubeDlManager
                        .warmUpVisitorData(applicationContext)
                    Log.d(TAG, "Warm-up visitorData selesai, ada=${!visitorData.isNullOrBlank()}")
                } catch (e: Throwable) {
                    Log.w(TAG, "Warm-up visitorData gagal: ${e.message}")
                }
            } catch (e: Throwable) {
                Log.e(TAG, "Gagal inisialisasi awal aplikasi: ${e.message}", e)
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                DownloadService.CHANNEL_ID,
                "Nuna TV Video Downloads",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Menampilkan progress unduhan video Nuna TV"
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    companion object {
        private const val TAG = "NunaTvApplication"
        lateinit var instance: NunaTvApplication
            private set
    }
}
