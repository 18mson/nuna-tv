package com.nunatv.app.downloader

import android.content.Context
import android.util.Log
import com.nunatv.app.util.StorageUtils
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.mapper.VideoFormat
import com.yausername.youtubedl_android.mapper.VideoInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

data class StreamQualityOption(
    val label: String,
    val height: Int,
    val videoUrl: String,
    val audioUrl: String? = null
)

data class ResolvedYoutubeVideo(
    val videoId: String,
    val title: String,
    val channel: String,
    val channelId: String,
    val thumbnailUrl: String,
    val durationText: String,
    val streamUrl: String,
    val audioStreamUrl: String?,
    val activeQuality: StreamQualityOption,
    val qualityOptions: List<StreamQualityOption>,
    val isLive: Boolean = false,
    val userAgent: String? = null
)

// Metadata ringan untuk kartu unduhan, diambil tanpa menjalankan yt-dlp.
data class FastVideoInfo(
    val id: String,
    val title: String,
    val uploader: String,
    val thumbnailUrl: String,
    val durationSeconds: Long,
    val categories: List<String> = emptyList(),
    val tags: List<String> = emptyList()
)

object YoutubeDlManager {

    private const val TAG = "YoutubeDlManager"

    // Urutan client yt-dlp: default (tanpa player_client) HARUS dicoba pertama.
    // Sejak perubahan YouTube 2026, client ios tidak lagi memberikan format apa pun
    // dan android hanya memberikan muxed itag 18 (360p), sedangkan web-first kosong.
    // Client default (web_safari/mweb/dll + pemecah tantangan JS via QuickJS/EJS)
    // masih memberikan daftar format adaptif lengkap — terverifikasi dengan yt-dlp
    // 2025.11.12 (bundle) maupun terbaru, dengan QuickJS saja tanpa deno.
    // Kombinasi lama dipertahankan hanya sebagai fallback berurutan.
    private const val YOUTUBE_FAST_STREAM_ARGS =
        "youtube:player_client=ios,web,android"
    private const val YOUTUBE_EXTRACTOR_ARGS =
        "youtube:player_client=web,ios,android"
    // Args khusus untuk download dengan QuickJS
    private const val YOUTUBE_DOWNLOAD_ARGS =
        "youtube:player_client=ios,android,web"
    private const val STREAM_CACHE_TTL_MS = 10 * 60 * 1000L

    private val streamCache = ConcurrentHashMap<String, Pair<Long, ResolvedYoutubeVideo>>()

    @Volatile
    private var isInitialized = false
    private val initMutex = Mutex()

    /**
     * Mengekstrak cookies dari WebView (Android CookieManager) ke file format Netscape
     * agar yt-dlp diotentikasi layaknya browser sungguhan dan menghindari HTTP 403 Forbidden.
     */
    fun getCookiesFile(context: Context): File? {
        return try {
            val cookieManager = android.webkit.CookieManager.getInstance()
            val cookieString = cookieManager.getCookie("https://www.youtube.com")
                ?: cookieManager.getCookie("https://m.youtube.com")
            if (cookieString.isNullOrBlank()) return null

            val file = File(context.cacheDir, "youtube_cookies.txt")
            val sb = StringBuilder()
            sb.append("# Netscape HTTP Cookie File\n")
            val pairs = cookieString.split(";").map { it.trim() }
            for (pair in pairs) {
                val idx = pair.indexOf('=')
                if (idx > 0) {
                    val name = pair.substring(0, idx).trim()
                    val value = pair.substring(idx + 1).trim()
                    sb.append(".youtube.com\tTRUE\t/\tTRUE\t2147483647\t$name\t$value\n")
                }
            }
            file.writeText(sb.toString())
            file
        } catch (e: Exception) {
            Log.w(TAG, "Gagal mengekstrak cookies WebView: ${e.message}")
            null
        }
    }

    /**
     * Memastikan YoutubeDL & FFmpeg telah diinisialisasi sebelum digunakan.
     */
    suspend fun init(context: Context) = withContext(Dispatchers.IO) {
        if (isInitialized) return@withContext
        initMutex.withLock {
            if (!isInitialized) {
                try {
                    YoutubeDL.getInstance().init(context.applicationContext)
                    FFmpeg.getInstance().init(context.applicationContext)
                    isInitialized = true
                    Log.d(TAG, "YoutubeDL & FFmpeg berhasil diinisialisasi")
                } catch (e: Exception) {
                    Log.e(TAG, "Gagal menginisialisasi YoutubeDL/FFmpeg: ${e.message}", e)
                    throw e
                }
            }
        }
    }

    private const val YTDLP_UPDATE_PREFS = "youtube_dl_prefs"
    private const val YTDLP_LAST_UPDATE_CHECK_KEY = "yt_dlp_last_update_check_ms"
    private const val YTDLP_UPDATE_INTERVAL_MS = 24L * 60L * 60L * 1000L

    /**
     * Memperbarui binary yt-dlp ke versi stabil terbaru dari repository resmi.
     * Dibatasi maksimal sekali per 24 jam: sebelumnya update binary ini berjalan
     * setiap aplikasi dibuka dan bersaing dengan Python saat unduhan pertama dimulai.
     */
    suspend fun updateYtDlp(context: Context, force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val prefs = context.applicationContext.getSharedPreferences(YTDLP_UPDATE_PREFS, Context.MODE_PRIVATE)
        val lastCheckMs = prefs.getLong(YTDLP_LAST_UPDATE_CHECK_KEY, 0L)
        if (!force && lastCheckMs > 0L && System.currentTimeMillis() - lastCheckMs < YTDLP_UPDATE_INTERVAL_MS) {
            Log.d(TAG, "Cek update yt-dlp dilewati (terakhir <24 jam lalu)")
            return@withContext true
        }
        try {
            init(context)
            val status = YoutubeDL.getInstance().updateYoutubeDL(
                context.applicationContext,
                YoutubeDL.UpdateChannel.STABLE
            )
            Log.d(TAG, "Update yt-dlp selesai dengan status: $status")
            prefs.edit().putLong(YTDLP_LAST_UPDATE_CHECK_KEY, System.currentTimeMillis()).apply()
            true
        } catch (e: Exception) {
            Log.w(TAG, "Gagal update yt-dlp: ${e.message}")
            false
        }
    }

    /**
     * Mengekstrak ID video YouTube (11 karakter) dari berbagai format URL (watch, youtu.be, shorts, live, embed).
     */
    fun extractVideoId(rawInput: String): String? {
        val trimmed = rawInput.trim()
        if (trimmed.isBlank()) return null

        val patterns = listOf(
            Regex("""(?:v=|/v/|youtu\.be/|/shorts/|/live/|/embed/)([A-Za-z0-9_-]{11})"""),
            Regex("""^([A-Za-z0-9_-]{11})$""")
        )
        for (pattern in patterns) {
            val match = pattern.find(trimmed)
            if (match != null) {
                return match.groupValues[1]
            }
        }
        return null
    }

    /**
     * Membersihkan URL YouTube dari parameter playlist, mix, atau tracking agar unduhan fokus pada video tunggal.
     */
    fun cleanUrl(url: String): String {
        val trimmed = url.trim()
        val id = extractVideoId(trimmed)
        return if (!id.isNullOrBlank()) {
            "https://www.youtube.com/watch?v=$id"
        } else {
            trimmed
        }
    }

    /**
     * Mengambil URL stream video+audio siap putar:
     * 1) Cek cache memori 10 menit
     * 2) Coba API Innertube /player langsung (~200-500ms, tanpa Python)
     * 3) Fallback ke yt-dlp bila diperlukan
     */
    suspend fun resolvePlayableVideo(
        context: Context,
        videoUrl: String,
        preferredHeight: Int = 720,
        onStage: ((String) -> Unit)? = null
    ): ResolvedYoutubeVideo? = withContext(Dispatchers.IO) {
        try {
            val resolveStartedAt = System.currentTimeMillis()
            val targetUrl = cleanUrl(videoUrl)
            val fallbackId = extractVideoId(targetUrl) ?: ""
            val cacheKey = if (fallbackId.isNotBlank()) "$fallbackId:$preferredHeight" else "$targetUrl:$preferredHeight"
            val now = System.currentTimeMillis()
            streamCache[cacheKey]?.let { (cachedAt, cachedResult) ->
                if (now - cachedAt < STREAM_CACHE_TTL_MS) {
                    return@withContext cachedResult
                }
                streamCache.remove(cacheKey)
            }

            // Jalur cepat: Innertube /youtubei/v1/player tanpa overhead Python/yt-dlp.
            // Kegagalan di jalur cepat tidak boleh menggagalkan seluruh proses; selalu
            // lanjut ke fallback yt-dlp agar pemutaran tidak langsung berakhir error.
            if (fallbackId.isNotBlank()) {
                onStage?.invoke("Menghubungi YouTube (jalur cepat)…")
                val fastStartedAt = System.currentTimeMillis()
                val fastResolved = try {
                    resolveViaInnertubePlayerFast(fallbackId, preferredHeight)
                } catch (e: Throwable) {
                    Log.w(TAG, "Jalur cepat Innertube gagal untuk $fallbackId: ${e.message}")
                    null
                }
                Log.d(TAG, "Jalur cepat Innertube $fallbackId selesai dalam ${System.currentTimeMillis() - fastStartedAt}ms, hasil=${fastResolved?.activeQuality?.label ?: "null"}")
                if (fastResolved != null) {
                    streamCache[cacheKey] = System.currentTimeMillis() to fastResolved
                    return@withContext fastResolved
                }
                onStage?.invoke("Jalur cepat gagal, memakai yt-dlp (bisa lebih lama)…")
            }

            val ytDlpResult = resolveViaYtDlpOnly(context, targetUrl, preferredHeight)
            Log.d(TAG, "Resolve $fallbackId total ${System.currentTimeMillis() - resolveStartedAt}ms, hasil=${ytDlpResult?.activeQuality?.label ?: "null"}")
            ytDlpResult
        } catch (e: Throwable) {
            Log.e(TAG, "Gagal mengambil stream URL: ${e.message}", e)
            null
        }
    }

    /**
     * Mengekstrak daftar resolusi lengkap (1080p, 720p, 480p, 360p, dst.) via yt-dlp.
     * Dipakai sebagai fallback utama maupun pengaya opsi resolusi di background.
     */
    suspend fun resolveViaYtDlpOnly(
        context: Context,
        videoUrl: String,
        preferredHeight: Int = 720
    ): ResolvedYoutubeVideo? = withContext(Dispatchers.IO) {
        try {
            val targetUrl = cleanUrl(videoUrl)
            val fallbackId = extractVideoId(targetUrl) ?: ""
            val cacheKey = if (fallbackId.isNotBlank()) "$fallbackId:$preferredHeight" else "$targetUrl:$preferredHeight"

            init(context)
            val cookiesFile = getCookiesFile(context)

            fun fetchInfoWithArgs(extractorArgs: String? = null): VideoInfo? {
                val request = YoutubeDLRequest(targetUrl).apply {
                    addOption("--js-runtimes", "quickjs")
                    if (!extractorArgs.isNullOrBlank()) {
                        addOption("--extractor-args", extractorArgs)
                    }
                    addOption("--no-playlist")
                    addOption("--no-warnings")
                    addOption("--no-check-certificates")
                    addOption("--socket-timeout", "20")
                    if (cookiesFile != null && cookiesFile.exists() && cookiesFile.length() > 0) {
                        addOption("--cookies", cookiesFile.absolutePath)
                    }
                }
                val result = YoutubeDL.getInstance().getInfo(request)
                // Client yang sudah tidak didukung YouTube bisa "berhasil" tetapi hanya
                // mengembalikan storyboard (ext=mhtml) tanpa format video/audio apa pun.
                // Perlakukan itu sebagai kegagalan agar rantai fallback lanjut ke client
                // berikutnya, bukan berhenti pada info kosong.
                val hasUsableFormat = result.formats.orEmpty().any { format ->
                    !format.url.isNullOrBlank() && format.ext != "mhtml"
                }
                if (!hasUsableFormat) {
                    Log.w(TAG, "yt-dlp client args='$extractorArgs' tidak memberikan format yang bisa dipakai untuk $targetUrl")
                    return null
                }
                return result
            }

            val info = try {
                // Client default yt-dlp pertama: satu-satunya jalur yang masih
                // memberikan format adaptif lengkap (lihat catatan konstanta di atas).
                fetchInfoWithArgs(null)
            } catch (_: Throwable) {
                null
            } ?: try {
                fetchInfoWithArgs(YOUTUBE_DOWNLOAD_ARGS)
            } catch (_: Throwable) {
                null
            } ?: try {
                fetchInfoWithArgs(YOUTUBE_EXTRACTOR_ARGS)
            } catch (_: Throwable) {
                null
            } ?: run {
                // Semua client gagal: kemungkinan besar binary yt-dlp beku karena
                // update runtime terakhir gagal/terkena throttle 24 jam. Paksa update
                // sekarang lalu coba sekali lagi dengan client default.
                Log.w(TAG, "Semua client yt-dlp gagal untuk $targetUrl, memaksa update binary lalu mencoba ulang")
                if (updateYtDlp(context, force = true)) {
                    try {
                        fetchInfoWithArgs(null)
                    } catch (_: Throwable) {
                        null
                    }
                } else {
                    null
                }
            } ?: return@withContext null

            val formats = info.formats.orEmpty()
            val isHlsUrl: (String?) -> Boolean = { url ->
                !url.isNullOrBlank() && (
                    url.contains(".m3u8", ignoreCase = true) ||
                        url.contains("manifest/hls", ignoreCase = true)
                    )
            }
            val isDashUrl: (String?) -> Boolean = { url ->
                !url.isNullOrBlank() && (
                    url.contains(".mpd", ignoreCase = true) ||
                        url.contains("manifest/dash", ignoreCase = true)
                    )
            }

            // Pilih audio terbaik (MP4/M4A non-manifest untuk merge adaptif)
            val bestProgressiveAudio = formats
                .filter { f ->
                    !f.url.isNullOrBlank() &&
                        !isHlsUrl(f.url) &&
                        !isDashUrl(f.url) &&
                        !f.acodec.isNullOrBlank() && f.acodec != "none" &&
                        (f.vcodec.isNullOrBlank() || f.vcodec == "none") &&
                        f.ext != "mhtml"
                }
                .sortedWith(
                    compareByDescending<VideoFormat> { it.ext == "m4a" }
                        .thenByDescending { it.abr }
                        .thenByDescending { it.tbr }
                )
                .firstOrNull()
            val bestProgressiveAudioUrl = bestProgressiveAudio?.url

            val bestHlsAudioUrl = formats
                .filter { f ->
                    isHlsUrl(f.url) &&
                        !f.acodec.isNullOrBlank() && f.acodec != "none" &&
                        (f.vcodec.isNullOrBlank() || f.vcodec == "none")
                }
                .maxByOrNull { it.tbr }
                ?.url

            // Kumpulkan opsi resolusi per tinggi piksel (muxed mp4, muxed HLS live, atau adaptive video+audio)
            val candidatesByHeight = formats
                .filter { f ->
                    val stream = f.url?.takeIf { it.isNotBlank() }
                    val hasVideo = !f.vcodec.isNullOrBlank() && f.vcodec != "none"
                    val hasAudio = !f.acodec.isNullOrBlank() && f.acodec != "none"
                    val hlsStream = isHlsUrl(stream)
                    stream != null &&
                        hasVideo &&
                        f.height >= 144 &&
                        f.ext != "mhtml" &&
                        (hasAudio || (hlsStream && !bestHlsAudioUrl.isNullOrBlank()) || (!hlsStream && !bestProgressiveAudioUrl.isNullOrBlank()) || hlsStream)
                }
                .groupBy { it.height }

            val qualityOptions = candidatesByHeight.entries
                .sortedByDescending { it.key }
                .mapNotNull { (height, list) ->
                    val bestForHeight = list.sortedWith(
                        compareByDescending<VideoFormat> { !it.acodec.isNullOrBlank() && it.acodec != "none" && !isHlsUrl(it.url) && it.ext == "mp4" }
                            .thenByDescending { !it.acodec.isNullOrBlank() && it.acodec != "none" && isHlsUrl(it.url) }
                            .thenByDescending { it.vcodec?.startsWith("avc") == true }
                            .thenByDescending { it.ext == "mp4" }
                            .thenByDescending { !(it.vcodec?.startsWith("av01") == true) }
                            .thenByDescending { it.tbr }
                    ).firstOrNull() ?: return@mapNotNull null

                    val isMuxed = !bestForHeight.acodec.isNullOrBlank() && bestForHeight.acodec != "none"
                    val resolvedVideoUrl = bestForHeight.url ?: return@mapNotNull null
                    val resolvedAudioUrl = when {
                        isMuxed -> null
                        isHlsUrl(resolvedVideoUrl) -> bestHlsAudioUrl
                        else -> bestProgressiveAudioUrl
                    }
                    StreamQualityOption(
                        label = "${height}p",
                        height = height,
                        videoUrl = resolvedVideoUrl,
                        audioUrl = resolvedAudioUrl
                    )
                }

            val fallbackUrl = info.url?.takeIf { it.isNotBlank() }
                ?: info.manifestUrl?.takeIf { it.isNotBlank() }
                ?: formats.lastOrNull {
                    !it.url.isNullOrBlank() &&
                        it.acodec != "none" &&
                        it.vcodec != "none"
                }?.url
                ?: formats.lastOrNull { !it.url.isNullOrBlank() && it.ext != "mhtml" }?.url

            val resolvedOptions = if (qualityOptions.isNotEmpty()) {
                qualityOptions
            } else if (!fallbackUrl.isNullOrBlank()) {
                val h = info.height.takeIf { it >= 144 } ?: 720
                listOf(StreamQualityOption(label = "${h}p", height = h, videoUrl = fallbackUrl, audioUrl = null))
            } else {
                emptyList()
            }

            if (resolvedOptions.isEmpty()) return@withContext null

            val activeQuality = resolvedOptions.firstOrNull { it.height <= preferredHeight }
                ?: resolvedOptions.last()

            val resolvedId = info.id?.takeIf { it.isNotBlank() } ?: fallbackId
            val resolvedChannelId = info.uploaderId?.takeIf { it.startsWith("UC") } ?: ""
            val durationSec = info.duration.toLong().coerceAtLeast(0L)
            val isLive = durationSec == 0L && (
                isHlsUrl(activeQuality.videoUrl) ||
                    isDashUrl(activeQuality.videoUrl) ||
                    !info.manifestUrl.isNullOrBlank()
                )
            val formattedDuration = if (isLive) {
                "LIVE"
            } else if (durationSec > 0) {
                val h = durationSec / 3600
                val m = (durationSec % 3600) / 60
                val s = durationSec % 60
                if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%d:%02d", m, s)
            } else {
                ""
            }

            val resolved = ResolvedYoutubeVideo(
                videoId = resolvedId,
                title = info.title?.takeIf { it.isNotBlank() } ?: "Video YouTube ($resolvedId)",
                channel = info.uploader?.takeIf { it.isNotBlank() } ?: "YouTube",
                channelId = resolvedChannelId,
                thumbnailUrl = info.thumbnail?.takeIf { it.isNotBlank() }
                    ?: if (resolvedId.isNotBlank()) "https://img.youtube.com/vi/$resolvedId/hqdefault.jpg" else "",
                durationText = formattedDuration,
                streamUrl = activeQuality.videoUrl,
                audioStreamUrl = activeQuality.audioUrl,
                activeQuality = activeQuality,
                qualityOptions = resolvedOptions,
                isLive = isLive
            )
            streamCache[cacheKey] = System.currentTimeMillis() to resolved
            resolved
        } catch (e: Throwable) {
            Log.e(TAG, "Gagal mengambil stream URL via yt-dlp: ${e.message}", e)
            null
        }
    }

    fun cacheResolvedVideo(videoUrl: String, preferredHeight: Int, resolved: ResolvedYoutubeVideo) {
        val targetUrl = cleanUrl(videoUrl)
        val fallbackId = extractVideoId(targetUrl) ?: ""
        val cacheKey = if (fallbackId.isNotBlank()) "$fallbackId:$preferredHeight" else "$targetUrl:$preferredHeight"
        streamCache[cacheKey] = System.currentTimeMillis() to resolved
    }

    /**
     * Hapus hasil resolve yang tersimpan. Dipakai saat pemutaran gagal agar tombol
     * "Coba Lagi" mengambil URL stream baru, bukan mengulang URL yang sudah kedaluwarsa/403.
     */
    fun invalidateStreamCache(videoUrl: String, preferredHeight: Int) {
        val targetUrl = cleanUrl(videoUrl)
        val fallbackId = extractVideoId(targetUrl) ?: ""
        val cacheKey = if (fallbackId.isNotBlank()) "$fallbackId:$preferredHeight" else "$targetUrl:$preferredHeight"
        streamCache.remove(cacheKey)
    }

    /**
     * Hapus semua cache stream. Dipakai saat pengguna menekan Coba Lagi agar video
     * lain yang ikut rusak (mis. URL googlevideo kedaluwarsa) juga di-resolve ulang.
     */
    fun invalidateAllStreamCache() {
        streamCache.clear()
    }

    /**
     * Memuat URL stream ke cache lebih awal di background agar perpindahan video berikutnya instan.
     */
    suspend fun prefetchPlayableVideo(
        context: Context,
        videoUrl: String,
        preferredHeight: Int = 720
    ) {
        try {
            resolvePlayableVideo(context, videoUrl, preferredHeight)
        } catch (_: Throwable) {
        }
    }

    private suspend fun resolveViaInnertubePlayerFast(
        videoId: String,
        preferredHeight: Int
    ): ResolvedYoutubeVideo? {
        var bestFallback: ResolvedYoutubeVideo? = null
        // Budget 6 detik: POST + probe dua client paralel di jaringan TV yang lambat
        // sering butuh >4.5s; kandidat yang sudah jadi tidak boleh hilang hanya
        // karena client satunya belum selesai. Bila timeout tetap terjadi,
        // bestFallback yang terkumpul tetap dipakai (baris return di bawah).
        val fastResult = withTimeoutOrNull(6000L) {
            coroutineScope {
                // ANDROID_VR dihapus dari kandidat: format adaptifnya kini hanya
                // signatureCipher (tanpa url) dan satu-satunya muxed-nya selalu 403,
                // sehingga dulu ia bisa "menang" sebagai fallback lalu gagal total di
                // player, tanpa pernah mencapai jalur yt-dlp.
                val clients = listOf(
                    Triple(
                        "ANDROID",
                        "20.16.40",
                        "com.google.android.youtube/20.16.40 (Linux; U; Android 14) gzip"
                    ),
                    Triple(
                        "IOS",
                        "20.16.3",
                        "com.google.ios.youtube/20.16.3 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
                    )
                )

                val resultChannel = Channel<ResolvedYoutubeVideo?>(clients.size)
                val jobs = clients.map { (clientName, clientVersion, userAgent) ->
                    launch(Dispatchers.IO) {
                        val res = fetchInnertubeSingleClient(
                            videoId = videoId,
                            preferredHeight = preferredHeight,
                            clientName = clientName,
                            clientVersion = clientVersion,
                            userAgent = userAgent
                        )
                        resultChannel.trySend(res)
                    }
                }

                repeat(clients.size) {
                    val candidate = resultChannel.receive()
                    if (candidate != null) {
                        val hasMultiHd = candidate.qualityOptions.size > 1 &&
                            candidate.qualityOptions.any { it.height >= 720 }
                        if (hasMultiHd) {
                            jobs.forEach { it.cancel() }
                            return@coroutineScope candidate
                        }
                        val currentBestSize = bestFallback?.qualityOptions?.size ?: 0
                        val currentBestHeight = bestFallback?.qualityOptions?.maxOfOrNull { it.height } ?: 0
                        val candHeight = candidate.qualityOptions.maxOfOrNull { it.height } ?: 0
                        if (bestFallback == null ||
                            candidate.qualityOptions.size > currentBestSize ||
                            (candidate.qualityOptions.size == currentBestSize && candHeight > currentBestHeight)
                        ) {
                            bestFallback = candidate
                        }
                    }
                }
                bestFallback
            }
        }
        return fastResult ?: bestFallback
    }

    private suspend fun fetchInnertubeSingleClient(
        videoId: String,
        preferredHeight: Int,
        clientName: String,
        clientVersion: String,
        userAgent: String
    ): ResolvedYoutubeVideo? {
        try {
            val payload = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", clientName)
                        put("clientVersion", clientVersion)
                        put("hl", "id")
                        put("gl", "ID")
                        if (clientName == "ANDROID") {
                            put("androidSdkVersion", 34)
                        } else if (clientName == "ANDROID_VR") {
                            put("androidSdkVersion", 32)
                        } else if (clientName == "IOS") {
                            put("deviceMake", "Apple")
                            put("deviceModel", "iPhone16,2")
                            put("osName", "iPhone")
                            put("osVersion", "18.3.2.22D82")
                        }
                    })
                })
                put("videoId", videoId)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
            }

            val conn = (URL("https://www.youtube.com/youtubei/v1/player?prettyPrint=false").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 2500
                readTimeout = 2500
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("User-Agent", userAgent)
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }

            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val root = JSONObject(body)

            val playability = root.optJSONObject("playabilityStatus")?.optString("status", "")
            if (playability != "OK") return null

            val videoDetails = root.optJSONObject("videoDetails")
            val streamingData = root.optJSONObject("streamingData") ?: return null
            val isLive = videoDetails?.optBoolean("isLiveContent", false) == true &&
                (videoDetails.optString("lengthSeconds", "0").toLongOrNull() ?: 0L) == 0L

            val hlsManifestUrl = streamingData.optString("hlsManifestUrl", "").takeIf { it.isNotBlank() }
            if (isLive && hlsManifestUrl != null) {
                val liveOpt = StreamQualityOption(label = "Auto", height = 720, videoUrl = hlsManifestUrl, audioUrl = null)
                return ResolvedYoutubeVideo(
                    videoId = videoId,
                    title = videoDetails?.optString("title", "").orEmpty().ifBlank { "Live YouTube ($videoId)" },
                    channel = videoDetails?.optString("author", "").orEmpty().ifBlank { "YouTube" },
                    channelId = videoDetails?.optString("channelId", "").orEmpty(),
                    thumbnailUrl = "https://img.youtube.com/vi/$videoId/hqdefault.jpg",
                    durationText = "LIVE",
                    streamUrl = hlsManifestUrl,
                    audioStreamUrl = null,
                    activeQuality = liveOpt,
                    qualityOptions = listOf(liveOpt),
                    isLive = true,
                    userAgent = userAgent
                )
            }

            val muxed = streamingData.optJSONArray("formats") ?: JSONArray()
            val adaptive = streamingData.optJSONArray("adaptiveFormats") ?: JSONArray()

            // Cari audio terbaik (MP4/AAC diutamakan)
            var bestAudioUrl: String? = null
            var bestAudioBitrate = -1L
            for (i in 0 until adaptive.length()) {
                val f = adaptive.optJSONObject(i) ?: continue
                val url = f.optString("url", "")
                val mime = f.optString("mimeType", "")
                if (url.isBlank() || !mime.startsWith("audio/")) continue
                val isM4a = mime.contains("mp4a", ignoreCase = true)
                val bitrate = f.optLong("bitrate", 0L) + if (isM4a) 1_000_000L else 0L
                if (bitrate > bestAudioBitrate) {
                    bestAudioBitrate = bitrate
                    bestAudioUrl = url
                }
            }

            val optionsByHeight = mutableMapOf<Int, Pair<Int, StreamQualityOption>>()

            fun considerFormat(f: JSONObject, isMuxed: Boolean) {
                val url = f.optString("url", "")
                val mime = f.optString("mimeType", "")
                if (url.isBlank() || !mime.startsWith("video/")) return
                val height = f.optInt("height", 0)
                if (height < 144) return
                if (!isMuxed && bestAudioUrl.isNullOrBlank()) return

                val isMp4 = mime.contains("video/mp4", ignoreCase = true)
                val isAvc = mime.contains("avc1", ignoreCase = true)
                val isAv1 = mime.contains("av01", ignoreCase = true)
                val score = (if (isMuxed && isMp4) 10000 else 0) +
                    (if (isAvc) 1000 else 0) +
                    (if (isMp4) 500 else 0) +
                    (if (!isAv1) 200 else 0)

                val existing = optionsByHeight[height]
                if (existing == null || score > existing.first) {
                    optionsByHeight[height] = score to StreamQualityOption(
                        label = "${height}p",
                        height = height,
                        videoUrl = url,
                        audioUrl = if (isMuxed) null else bestAudioUrl
                    )
                }
            }

            for (i in 0 until muxed.length()) {
                muxed.optJSONObject(i)?.let { considerFormat(it, isMuxed = true) }
            }
            for (i in 0 until adaptive.length()) {
                adaptive.optJSONObject(i)?.let { considerFormat(it, isMuxed = false) }
            }

            val qualityOptions = optionsByHeight.entries
                .sortedByDescending { it.key }
                .map { it.value.second }

            val finalOptions = buildList {
                if (hlsManifestUrl != null && (qualityOptions.isEmpty() || qualityOptions.maxOf { it.height } <= 360)) {
                    add(StreamQualityOption(label = "Auto (HD)", height = 720, videoUrl = hlsManifestUrl, audioUrl = null))
                }
                addAll(qualityOptions)
            }

            if (finalOptions.isEmpty()) return null

            var verifiedOptions = finalOptions
            var activeQuality = verifiedOptions.firstOrNull { it.height <= preferredHeight }
                ?: verifiedOptions.last()

            // Stream adaptif (video+audio terpisah) pada ANDROID/IOS kadang diblokir 403 oleh YouTube tanpa PO Token;
            // uji 1 byte dengan cepat dan jatuhkan ke stream muxed (360p itag 18) bila benar-benar diblokir.
            // Stream muxed pun kini bisa ikut 403, jadi ia wajib ikut diuji: bila semua
            // opsi terblokir, kandidat ini dibuang (return null) agar pemanggil lanjut
            // ke fallback yt-dlp alih-alih menyerahkan URL mati ke ExoPlayer.
            val activeAudioUrl = activeQuality.audioUrl
            // Probe video & audio dilakukan paralel: bila berurutan, dua probe
            // lambat bisa menghabiskan seluruh budget jalur cepat sebelum kandidat
            // sempat terbentuk, lalu aplikasi jatuh ke yt-dlp yang jauh lebih lama.
            val (videoAccessible, audioAccessible) = coroutineScope {
                val videoProbe = async(Dispatchers.IO) {
                    isStreamUrlAccessible(activeQuality.videoUrl, userAgent)
                }
                val audioProbe = async(Dispatchers.IO) {
                    activeAudioUrl?.let { isStreamUrlAccessible(it, userAgent) } ?: true
                }
                videoProbe.await() to audioProbe.await()
            }
            val activeStreamBlocked = !videoAccessible || !audioAccessible
            if (activeStreamBlocked) {
                val muxedOnly = verifiedOptions.filter { option ->
                    option.audioUrl == null &&
                        option.videoUrl != activeQuality.videoUrl &&
                        isStreamUrlAccessible(option.videoUrl, userAgent)
                }
                if (muxedOnly.isEmpty()) {
                    Log.w(TAG, "Stream $clientName diblokir dan tidak ada opsi muxed yang bisa diakses untuk $videoId")
                    return null
                }
                Log.w(TAG, "Stream $clientName diblokir, beralih ke muxed untuk $videoId")
                verifiedOptions = muxedOnly
                activeQuality = verifiedOptions.firstOrNull { it.height <= preferredHeight }
                    ?: verifiedOptions.last()
            }

            val durationSec = videoDetails?.optString("lengthSeconds", "0")?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            val formattedDuration = if (isLive) {
                "LIVE"
            } else if (durationSec > 0L) {
                val h = durationSec / 3600
                val m = (durationSec % 3600) / 60
                val s = durationSec % 60
                if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%d:%02d", m, s)
            } else {
                ""
            }

            return ResolvedYoutubeVideo(
                videoId = videoId,
                title = videoDetails?.optString("title", "").orEmpty().ifBlank { "Video YouTube ($videoId)" },
                channel = videoDetails?.optString("author", "").orEmpty().ifBlank { "YouTube" },
                channelId = videoDetails?.optString("channelId", "").orEmpty(),
                thumbnailUrl = "https://img.youtube.com/vi/$videoId/hqdefault.jpg",
                durationText = formattedDuration,
                streamUrl = activeQuality.videoUrl,
                audioStreamUrl = activeQuality.audioUrl,
                activeQuality = activeQuality,
                qualityOptions = verifiedOptions,
                isLive = isLive,
                userAgent = userAgent
            )
        } catch (e: Throwable) {
            Log.w(TAG, "Fast Innertube /player ($clientName) gagal untuk $videoId: ${e.message}")
            return null
        }
    }

    private fun isStreamUrlAccessible(url: String, userAgent: String): Boolean {
        if (!url.startsWith("http", ignoreCase = true)) return true
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 1000
                readTimeout = 1000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", userAgent)
                setRequestProperty("Referer", "https://www.youtube.com/")
                setRequestProperty("Origin", "https://www.youtube.com")
                setRequestProperty("Range", "bytes=0-0")
            }
            val code = conn.responseCode
            conn.disconnect()
            when {
                code in 200..399 -> true
                // Hanya status yang benar-benar menandakan URL ditolak/kedaluwarsa.
                code == 403 || code == 404 || code == 410 -> {
                    Log.w(TAG, "Stream URL ditolak (HTTP $code)")
                    false
                }
                // 429/5xx bisa transien; biarkan ExoPlayer yang mencoba dan memutuskan.
                else -> true
            }
        } catch (e: Throwable) {
            // Jangan anggap URL rusak hanya karena gangguan jaringan sesaat.
            Log.w(TAG, "Gagal memeriksa URL stream: ${e.message}")
            true
        }
    }

    /**
     * Mengambil URL stream video+audio siap putar untuk Media3 ExoPlayer.
     */
    suspend fun getPlayableStreamUrl(context: Context, videoUrl: String): String? {
        return resolvePlayableVideo(context, videoUrl)?.streamUrl
    }

    /**
     * Mengambil metadata video secara cepat TANPA menjalankan yt-dlp (yang butuh
     * startup Python + ekstraksi penuh dan sebelumnya membuat unduhan terasa lama
     * untuk memulai, karena ekstraksi yang sama diulang lagi di fase download).
     *
     * Urutan: (1) cache hasil resolve pemutaran bila masih segar, (2) satu request
     * Innertube `/youtubei/v1/player` per client (ANDROID lalu IOS) yang hanya
     * membaca `videoDetails` + `microformat`, tanpa memeriksa URL stream.
     * Mengembalikan null bila semua gagal; pemanggil boleh langsung lanjut ke
     * unduhan dengan metadata fallback.
     */
    suspend fun getFastVideoInfo(context: Context, videoUrl: String): FastVideoInfo? =
        withContext(Dispatchers.IO) {
            try {
                val videoId = extractVideoId(cleanUrl(videoUrl)) ?: return@withContext null

                val now = System.currentTimeMillis()
                val cached = streamCache.entries.firstOrNull { (key, _) ->
                    key.startsWith("$videoId:")
                }?.value
                if (cached != null && now - cached.first < STREAM_CACHE_TTL_MS) {
                    val resolved = cached.second
                    return@withContext FastVideoInfo(
                        id = resolved.videoId.ifBlank { videoId },
                        title = resolved.title,
                        uploader = resolved.channel,
                        thumbnailUrl = resolved.thumbnailUrl,
                        durationSeconds = parseDurationTextToSeconds(resolved.durationText)
                    )
                }

                fetchFastVideoInfoSingleClient(
                    videoId,
                    "ANDROID",
                    "20.16.40",
                    "com.google.android.youtube/20.16.40 (Linux; U; Android 14) gzip"
                )
                    ?: fetchFastVideoInfoSingleClient(
                        videoId,
                        "IOS",
                        "20.16.3",
                        "com.google.ios.youtube/20.16.3 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
                    )
            } catch (e: Throwable) {
                Log.w(TAG, "Fast video info gagal: ${e.message}")
                null
            }
        }

    private fun parseDurationTextToSeconds(durationText: String): Long {
        val parts = durationText.trim().split(":")
        if (parts.isEmpty() || parts.any { it.toLongOrNull() == null }) return 0L
        return parts.fold(0L) { acc, part -> acc * 60L + part.toLong() }
    }

    private fun fetchFastVideoInfoSingleClient(
        videoId: String,
        clientName: String,
        clientVersion: String,
        userAgent: String?
    ): FastVideoInfo? {
        // Tanpa Python/yt-dlp: satu POST Innertube, timeout kecil seperti jalur cepat pemutaran.
        return try {
            val payload = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", clientName)
                        put("clientVersion", clientVersion)
                        put("hl", "id")
                        put("gl", "ID")
                        if (clientName == "ANDROID") {
                            put("androidSdkVersion", 34)
                        } else if (clientName == "IOS") {
                            put("deviceMake", "Apple")
                            put("deviceModel", "iPhone16,2")
                            put("osName", "iPhone")
                            put("osVersion", "18.3.2.22D82")
                        }
                    })
                })
                put("videoId", videoId)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
            }

            val conn = (URL("https://www.youtube.com/youtubei/v1/player?prettyPrint=false").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 2500
                readTimeout = 2500
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                if (userAgent != null) setRequestProperty("User-Agent", userAgent)
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }
            if (conn.responseCode !in 200..299) return null
            val root = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })

            if (root.optJSONObject("playabilityStatus")?.optString("status", "") != "OK") return null
            val details = root.optJSONObject("videoDetails") ?: return null

            val thumbnails = details.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            val thumbnailUrl = if (thumbnails != null && thumbnails.length() > 0) {
                thumbnails.optJSONObject(thumbnails.length() - 1)?.optString("url", "").orEmpty()
            } else {
                ""
            }

            val keywords = details.optJSONArray("keywords")
            val tags = if (keywords != null) {
                List(keywords.length()) { keywords.optString(it) }.filter { it.isNotBlank() }
            } else {
                emptyList()
            }

            val category = root.optJSONObject("microformat")
                ?.optJSONObject("playerMicroformatRenderer")
                ?.optString("category", "")
                .orEmpty()

            FastVideoInfo(
                id = details.optString("videoId", videoId).ifBlank { videoId },
                title = details.optString("title", ""),
                uploader = details.optString("author", ""),
                thumbnailUrl = thumbnailUrl.ifBlank {
                    "https://img.youtube.com/vi/$videoId/hqdefault.jpg"
                },
                durationSeconds = details.optString("lengthSeconds", "0").toLongOrNull()
                    ?.coerceAtLeast(0L) ?: 0L,
                categories = if (category.isNotBlank()) listOf(category) else emptyList(),
                tags = tags
            )
        } catch (e: Throwable) {
            Log.w(TAG, "Fast video info ($clientName) gagal untuk $videoId: ${e.message}")
            null
        }
    }

    /**
     * Mengambil metadata video (Judul, Author, Thumbnail, Durasi) via yt-dlp tanpa mengunduh.
     */
    suspend fun getVideoInfo(context: Context, videoUrl: String): VideoInfo? = withContext(Dispatchers.IO) {
        try {
            init(context)
            val targetUrl = cleanUrl(videoUrl)
            val cookiesFile = getCookiesFile(context)

            fun fetch(args: String?): VideoInfo? {
                val request = YoutubeDLRequest(targetUrl).apply {
                    addOption("--js-runtimes", "quickjs")
                    if (!args.isNullOrBlank()) {
                        addOption("--extractor-args", args)
                    }
                    addOption("--no-playlist")
                    addOption("--no-check-certificates")
                    addOption("--socket-timeout", "60")
                    addOption("--no-mtime")
                    if (cookiesFile != null && cookiesFile.exists() && cookiesFile.length() > 0) {
                        addOption("--cookies", cookiesFile.absolutePath)
                    }
                }
                return YoutubeDL.getInstance().getInfo(request)
            }

            return@withContext try {
                // Client default dulu: client ios/android kini tidak lagi memberikan
                // format lengkap (lihat catatan konstanta extractor di atas).
                fetch(null)
            } catch (_: Throwable) {
                null
            } ?: try {
                fetch(YOUTUBE_DOWNLOAD_ARGS)
            } catch (_: Throwable) {
                null
            } ?: try {
                fetch(YOUTUBE_EXTRACTOR_ARGS)
            } catch (_: Throwable) {
                null
            } ?: fetch(null)
        } catch (e: Exception) {
            Log.e(TAG, "Gagal mengambil video info: ${e.message}", e)
            return@withContext null
        }
    }

    /**
     * Overload untuk kompatibilitas jika dipanggil tanpa context.
     */
    suspend fun getVideoInfo(videoUrl: String): VideoInfo? = withContext(Dispatchers.IO) {
        try {
            val targetUrl = cleanUrl(videoUrl)
            fun fetch(args: String?): VideoInfo? {
                val request = YoutubeDLRequest(targetUrl).apply {
                    addOption("--js-runtimes", "quickjs")
                    if (!args.isNullOrBlank()) {
                        addOption("--extractor-args", args)
                    }
                    addOption("--no-playlist")
                    addOption("--no-check-certificates")
                    addOption("--socket-timeout", "60")
                    addOption("--no-mtime")
                }
                return YoutubeDL.getInstance().getInfo(request)
            }
            return@withContext try {
                // Client default dulu: client ios/android kini tidak lagi memberikan
                // format lengkap (lihat catatan konstanta extractor di atas).
                fetch(null)
            } catch (_: Throwable) {
                null
            } ?: try {
                fetch(YOUTUBE_DOWNLOAD_ARGS)
            } catch (_: Throwable) {
                null
            } ?: try {
                fetch(YOUTUBE_EXTRACTOR_ARGS)
            } catch (_: Throwable) {
                null
            } ?: fetch(null)
        } catch (e: Exception) {
            Log.e(TAG, "Gagal mengambil video info: ${e.message}", e)
            return@withContext null
        }
    }

    /**
     * Mengeksekusi unduhan video via youtubedl-android dengan progress callback.
     */
    suspend fun downloadVideo(
        context: Context,
        videoUrl: String,
        formatSpec: String,
        destDirectory: File = StorageUtils.getDefaultDownloadDir(context),
        allowUpdateRetry: Boolean = true,
        onProgress: (progress: Float, etaInSeconds: Long, line: String) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            init(context)

            if (!destDirectory.exists()) {
                destDirectory.mkdirs()
            }

            val targetUrl = cleanUrl(videoUrl)
            val videoId = extractVideoId(targetUrl)
            // Template nama file unik berdasarkan judul dan id
            val outputTemplate = "${destDirectory.absolutePath}/%(title).80s-[%(id)s].%(ext)s"

            // Opsi client yang dicoba bertahap jika salah satu dibatasi oleh YouTube.
            // Client default (null) pertama: kombinasi ios/android kini hanya
            // menyisakan muxed 360p atau storyboard, sehingga unduhan HD mustahil.
            val extractorCandidates: List<String?> = listOf(
                null,
                YOUTUBE_DOWNLOAD_ARGS,
                "youtube:player_client=ios,web"
            )

            var targetFile: File? = null
            var lastException: Exception? = null

            for (args in extractorCandidates) {
                try {
                    val attemptStartedAt = System.currentTimeMillis()
                    val request = YoutubeDLRequest(targetUrl).apply {
                        addOption("-f", formatSpec)
                        addOption("-o", outputTemplate)
                        addOption("--no-playlist")
                        addOption("--no-mtime")
                        addOption("--no-check-certificates")
                        addOption("--js-runtimes", "quickjs")
                        if (!args.isNullOrBlank()) {
                            addOption("--extractor-args", args)
                        }
                        val cookiesFile = getCookiesFile(context)
                        if (cookiesFile != null && cookiesFile.exists() && cookiesFile.length() > 0) {
                            addOption("--cookies", cookiesFile.absolutePath)
                        }
                        if (!formatSpec.contains("bestaudio") || formatSpec.contains("bestvideo")) {
                            addOption("--merge-output-format", "mp4")
                        }
                        addOption("--socket-timeout", "60")
                        addOption("--retries", "5")
                    }

                    var lastRawProgress = 0f
                    var streamStage = 1 // 1: Video (0-50%), 2: Audio (50-90%), 3: Merge/Build (90-100%)
                    var hasSeenVideoDownload = false

                    val isSplitFormat = formatSpec.contains("+") || (!formatSpec.contains("bestaudio") && !formatSpec.contains("AUDIO_ONLY"))

                    val response = YoutubeDL.getInstance().execute(request) { rawProgress, etaInSeconds, lineOrNull ->
                        val line = lineOrNull ?: ""

                        // Deteksi fase berdasarkan output log yt-dlp
                        if (line.contains("[Merger]") || line.contains("Merging formats") || line.contains("Deleting original file")) {
                            streamStage = 3
                        } else if (line.contains("[download] Destination:") || line.contains("Destination:")) {
                            if (hasSeenVideoDownload) {
                                streamStage = 2
                            }
                        }

                        // Deteksi perpindahan ke stream audio kedua (misal rawProgress reset dari >75% ke <25%)
                        if (isSplitFormat && streamStage == 1 && lastRawProgress > 75f && rawProgress < 25f) {
                            streamStage = 2
                        }

                        if (rawProgress > 10f) {
                            hasSeenVideoDownload = true
                        }
                        lastRawProgress = rawProgress

                        val compositeProgress: Float = if (!isSplitFormat) {
                            rawProgress.coerceIn(0f, 100f)
                        } else {
                            when (streamStage) {
                                1 -> (rawProgress * 0.50f).coerceIn(0f, 50f)
                                2 -> (50f + (rawProgress * 0.40f)).coerceIn(50f, 90f)
                                else -> 95f
                            }
                        }

                        onProgress(compositeProgress, etaInSeconds, line)
                    }

                    Log.d(TAG, "Download selesai: ${response.out}")

                    // Jangan mengembalikan file lama dari unduhan sebelumnya.
                    val downloadedFiles = destDirectory.listFiles { file ->
                        file.isFile &&
                            (videoId == null || file.name.contains("[$videoId]")) &&
                            (file.extension.equals("mp4", true) ||
                                file.extension.equals("mkv", true) ||
                                file.extension.equals("m4a", true) ||
                                file.extension.equals("webm", true)) &&
                            // Some Android filesystems round timestamps down to whole
                            // seconds, so allow a small window before the attempt start.
                            file.lastModified() >= attemptStartedAt - 2_000L
                    }?.sortedByDescending { it.lastModified() }

                    val found = downloadedFiles?.firstOrNull()
                    if (found != null && found.exists()) {
                        targetFile = found
                        break
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Download coba extractor args '$args' gagal: ${e.message}")
                    lastException = e
                }
            }

            if (targetFile != null && targetFile.exists()) {
                Result.success(targetFile)
            } else if (allowUpdateRetry && updateYtDlp(context, force = true)) {
                // Semua kandidat client gagal — paling sering karena binary yt-dlp
                // beku (update runtime gagal dan throttle 24 jam menahannya). Paksa
                // update sekarang lalu ulangi unduhan sekali dari awal.
                Log.w(TAG, "Download gagal di semua client, memaksa update yt-dlp lalu mencoba ulang")
                return@withContext downloadVideo(
                    context = context,
                    videoUrl = videoUrl,
                    formatSpec = formatSpec,
                    destDirectory = destDirectory,
                    onProgress = onProgress,
                    allowUpdateRetry = false
                )
            } else {
                val finalErr = lastException ?: Exception("File hasil unduhan tidak ditemukan di ${destDirectory.absolutePath}")
                Result.failure(finalErr)
            }

        } catch (e: Exception) {
            Log.e(TAG, "General Download Error: ${e.message}", e)
            Result.failure(e)
        }
    }
}
