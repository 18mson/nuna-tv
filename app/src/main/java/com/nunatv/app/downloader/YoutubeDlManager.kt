package com.nunatv.app.downloader

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import com.nunatv.app.util.DebugLogStore
import com.nunatv.app.util.StorageUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

data class StreamQualityOption(
    val label: String,
    val height: Int,
    val videoUrl: String,
    val audioUrl: String? = null,
    val videoMime: String = "",
    val audioMime: String? = null
)

private data class EcoTarget(
    val videoKbps: Int,
    val audioKbps: Int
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
    // Opsi VP9/AV1 + audio per ketinggian untuk jalur Sedang Hemat hemat-kuota
    // (unduh stream efisien YouTube apa adanya, tanpa transcode).
    val vp9Options: List<StreamQualityOption> = emptyList(),
    val hevcOptions: List<StreamQualityOption> = emptyList(),
    val isLive: Boolean = false,
    val userAgent: String? = null
    ,val subtitleUrl: String? = null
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
    ,val subtitleUrl: String? = null
)

/**
 * Penolakan `/player` dari satu client. `reason` wajib disimpan: hanya
 * `LOGIN_REQUIRED` berisi "not a bot" yang bisa sembuh dengan visitorData segar.
 */
internal data class PlayerRefusal(
    val clientName: String,
    val status: String,
    val reason: String
) {
    fun isBotCheck(): Boolean =
        status == "LOGIN_REQUIRED" && reason.contains("not a bot", ignoreCase = true)
}

internal enum class ResolveFailureKind { BOT_CHECK, NOT_AVAILABLE, HTTP, NETWORK, NO_FORMAT }

internal fun classifyResolveFailure(message: String): ResolveFailureKind = when {
    message.contains("LOGIN_REQUIRED", true) || message.contains("not a bot", true) -> ResolveFailureKind.BOT_CHECK
    message.contains("UNPLAYABLE", true) || message.contains("not available", true) -> ResolveFailureKind.NOT_AVAILABLE
    Regex("HTTP\\s+\\d+").containsMatchIn(message) -> ResolveFailureKind.HTTP
    message.contains("timeout", true) || message.contains("network", true) -> ResolveFailureKind.NETWORK
    else -> ResolveFailureKind.NO_FORMAT
}

private val VISITOR_DATA_REGEX = Regex(""""VISITOR_DATA"\s*:\s*"([^"]+)"""")

/**
 * visitorData asli dari halaman YouTube panjangnya ~450 karakter. Nilai lama
 * yang tersimpan dari versi sebelumnya bisa berupa potongan pendek (`CgszSV9o…`)
 * yang ditolak sebagai bot check oleh client device, jadi tolak panjang tidak wajar.
 */
internal fun isValidVisitorData(value: String?): Boolean {
    val trimmed = value?.trim().orEmpty()
    if (trimmed.length < 100 || trimmed.length > 2000) return false
    return trimmed.none { it.isWhitespace() || it.code < 0x20 }
}

/** Cookie `__Secure-YEC` didahulukan, sama seperti ym-port, sisanya dari ytcfg di HTML. */
internal fun extractVisitorData(html: String, setCookieHeaders: List<String>): String? {
    for (header in setCookieHeaders) {
        val value = header.removePrefix("__Secure-YEC=").substringBefore(";").trim()
        if (header.startsWith("__Secure-YEC=") && isValidVisitorData(value)) return value
    }
    return VISITOR_DATA_REGEX.find(html)?.groupValues?.getOrNull(1)
        ?.trim()
        ?.takeIf(::isValidVisitorData)
}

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
    // Lantai bitrate video Sedang Hemat adaptif agar hasil tetap bisa ditonton.
    private const val MIN_ECO_VIDEO_KBPS = 128

    private fun supportsHardwareDecoder(vararg mimeTypes: String): Boolean = try {
        MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.any { info ->
            !info.isEncoder && info.supportedTypes.any { type ->
                mimeTypes.any { it.equals(type, ignoreCase = true) }
            } &&
                (android.os.Build.VERSION.SDK_INT < 29 || info.isHardwareAccelerated)
        }
    } catch (_: Exception) { false }

    /**
     * Memvalidasi decoder yang diiklankan perangkat dengan konfigurasi nyata
     * pada ukuran stream. Ini menangkap firmware yang mendaftarkan VP9/HEVC
     * tetapi tidak dapat mengonfigurasi decoder untuk resolusi tersebut.
     */
    private fun canConfigureHardwareDecoder(height: Int, vararg mimeTypes: String): Boolean {
        if (height <= 0 || !supportsHardwareDecoder(*mimeTypes)) return false
        val width = (height * 16 / 9).coerceAtLeast(256)
        return try {
            val codecInfo = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.firstOrNull { info ->
                !info.isEncoder &&
                    (android.os.Build.VERSION.SDK_INT < 29 || info.isHardwareAccelerated) &&
                    info.supportedTypes.any { type -> mimeTypes.any { it.equals(type, true) } }
            } ?: return false
            val mime = codecInfo.supportedTypes.first { type -> mimeTypes.any { it.equals(type, true) } }
            val format = MediaFormat.createVideoFormat(mime, width, height)
            val codec = MediaCodec.createByCodecName(codecInfo.name)
            try {
                codec.configure(format, null, null, 0)
                true
            } finally {
                codec.release()
            }
        } catch (e: Exception) {
            DebugLogStore.d(TAG, "Decoder ${mimeTypes.joinToString()} tidak bisa dikonfigurasi ${height}p: ${e.message}")
            false
        }
    }

    private val streamCache = ConcurrentHashMap<String, Pair<Long, ResolvedYoutubeVideo>>()

    @Volatile
    private var cachedVisitorData: String = ""

    @Volatile
    private var visitorDataFetchedAtMs: Long = 0L

    // Dipegang selama fetch jaringan berlangsung agar play dan download yang
    // datang bersamaan tidak menembak halaman yang sama dua kali.
    private val visitorLock = Any()
    private var visitorLoadedFromPrefs = false

    // Sama seperti ym-port: visitorData disimpan di disk dan hanya di-refresh
    // tiap 24 jam, jadi cold start tidak bergantung pada fetch homepage.
    private const val VISITOR_DATA_TTL_MS = 24L * 60L * 1000L
    private const val VISITOR_PREFS = "youtube_visitor_prefs"
    private const val VISITOR_DATA_KEY = "visitor_data_v2"
    private const val VISITOR_FETCHED_AT_KEY = "visitor_fetched_at_ms_v2"
    private const val VISITOR_DATA_VERSION = 2
    private const val VISITOR_VERSION_KEY = "visitor_data_version"
    private const val MUSIC_CHROME_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"

    @Volatile
    var lastResolveError: String? = null
        private set

    private fun loadPersistedVisitorDataLocked(context: Context?) {
        if (visitorLoadedFromPrefs || context == null) return
        visitorLoadedFromPrefs = true
        val prefs = context.applicationContext.getSharedPreferences(VISITOR_PREFS, Context.MODE_PRIVATE)
        val version = prefs.getInt(VISITOR_VERSION_KEY, 0)
        val stored = prefs.getString(VISITOR_DATA_KEY, "").orEmpty()
        if (version == VISITOR_DATA_VERSION && isValidVisitorData(stored)) {
            cachedVisitorData = stored
            visitorDataFetchedAtMs = prefs.getLong(VISITOR_FETCHED_AT_KEY, 0L)
        } else if (stored.isNotBlank() || version != VISITOR_DATA_VERSION) {
            // Buang visitorData lama yang mungkin terpotong/basi dari versi sebelumnya.
            prefs.edit()
                .remove(VISITOR_DATA_KEY)
                .remove(VISITOR_FETCHED_AT_KEY)
                .remove("visitor_data")
                .remove("visitor_fetched_at_ms")
                .putInt(VISITOR_VERSION_KEY, VISITOR_DATA_VERSION)
                .apply()
        }
    }

    fun clearVisitorData(context: Context?) {
        synchronized(visitorLock) {
            cachedVisitorData = ""
            visitorDataFetchedAtMs = 0L
            context?.applicationContext
                ?.getSharedPreferences(VISITOR_PREFS, Context.MODE_PRIVATE)
                ?.edit()
                ?.remove(VISITOR_DATA_KEY)
                ?.remove(VISITOR_FETCHED_AT_KEY)
                ?.apply()
        }
    }

    private fun persistVisitorData(context: Context?, value: String, fetchedAtMs: Long) {
        val trimmed = value.trim()
        if (!isValidVisitorData(trimmed) || context == null) return
        context.applicationContext
            .getSharedPreferences(VISITOR_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(VISITOR_DATA_KEY, trimmed)
            .putLong(VISITOR_FETCHED_AT_KEY, fetchedAtMs)
            .putInt(VISITOR_VERSION_KEY, VISITOR_DATA_VERSION)
            .apply()
    }

    private fun fetchVisitorDataFromPage(url: String, cookieHeader: String): String? {
        val req = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", MUSIC_CHROME_UA)
            .header("Cookie", cookieHeader)
            .header("Accept-Language", "en-US,en;q=0.9")
            .build()
        return FastHttpClient.visitorClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val html = resp.body?.string().orEmpty()
            // Halaman stub pendek tanpa konteks innertube adalah jawaban bot check.
            if (html.length < 100_000 && !html.contains("INNERTUBE_CONTEXT_GL")) {
                Log.w(TAG, "Halaman $url terlalu pendek (${html.length} byte), visitorData ditolak")
                return null
            }
            extractVisitorData(html, resp.headers.values("Set-Cookie"))
                ?.also { Log.d(TAG, "visitorData dari $url (${it.length} karakter)") }
        }
    }

    private fun fetchVisitorDataFromNetwork(): String? {
        // Jalur cepat memakai client device yang tidak mendukung cookie sesi,
        // jadi request /player selalu anonim. visitorData juga harus anonim
        // (cookie consent saja, tanpa cookies akun) agar cocok dengan request itu.
        val requestCookie = "SOCS=CAISAiAD"
        // Homepage www.youtube.com adalah sumber visitorData yang dipakai yt-dlp;
        // music.youtube.com hanya fallback bila halaman utama gagal.
        val primary = try {
            fetchVisitorDataFromPage("https://www.youtube.com/", requestCookie)
        } catch (e: Throwable) {
            Log.w(TAG, "Gagal mengambil visitorData dari www.youtube.com: ${e.message}")
            null
        }
        if (!primary.isNullOrBlank()) return primary
        return try {
            fetchVisitorDataFromPage("https://music.youtube.com/", requestCookie)
        } catch (e: Throwable) {
            Log.w(TAG, "Gagal mengambil visitorData dari music.youtube.com: ${e.message}")
            null
        }
    }

    /**
     * Blocking: hanya boleh dipanggil dari dispatcher IO. Mengembalikan null
     * hanya bila belum pernah ada visitorData yang valid sama sekali.
     */
    private fun getVisitorData(context: Context?, forceRefresh: Boolean = false): String? {
        synchronized(visitorLock) {
            loadPersistedVisitorDataLocked(context)
            val now = System.currentTimeMillis()
            if (!forceRefresh && isValidVisitorData(cachedVisitorData) &&
                now - visitorDataFetchedAtMs < VISITOR_DATA_TTL_MS
            ) {
                return cachedVisitorData
            }
            val fetched = try {
                fetchVisitorDataFromNetwork()
            } catch (e: Throwable) {
                Log.w(TAG, "Gagal mengambil visitorData: ${e.message}")
                null
            }
            if (isValidVisitorData(fetched)) {
                val fetchedAt = System.currentTimeMillis()
                cachedVisitorData = fetched!!
                visitorDataFetchedAtMs = fetchedAt
                persistVisitorData(context, fetched, fetchedAt)
            }
            return cachedVisitorData.takeIf { isValidVisitorData(it) }
        }
    }

    /** Menghangatkan cache visitorData saat aplikasi start, sebelum play pertama. */
    suspend fun warmUpVisitorData(context: Context): String? = withContext(Dispatchers.IO) {
        getVisitorData(context.applicationContext, forceRefresh = false)
    }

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
            val cookieString = collectCookieHeader(
                { host -> runCatching { cookieManager.getCookie(host) }.getOrNull() },
                "www.youtube.com"
            )
            if (cookieString.isBlank()) return null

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
    suspend fun init(context: Context) { isInitialized = true }

    private const val YTDLP_UPDATE_PREFS = "youtube_dl_prefs"
    private const val YTDLP_LAST_UPDATE_CHECK_KEY = "yt_dlp_last_update_check_ms"
    private const val YTDLP_UPDATE_INTERVAL_MS = 24L * 60L * 60L * 1000L

    /**
     * Memperbarui binary yt-dlp ke versi stabil terbaru dari repository resmi.
     * Dibatasi maksimal sekali per 24 jam: sebelumnya update binary ini berjalan
     * setiap aplikasi dibuka dan bersaing dengan Python saat unduhan pertama dimulai.
     */
    suspend fun updateYtDlp(context: Context, force: Boolean = false): Boolean = true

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
            // lanjut ke percobaan kedua dengan strategi berbeda agar pemutaran tidak
            // langsung berakhir error.
            if (fallbackId.isNotBlank()) {
                onStage?.invoke("Menghubungi YouTube (jalur cepat)…")
                DebugLogStore.d(TAG, "Mulai resolve jalur cepat $fallbackId (pref=${preferredHeight}p)")
                val fastStartedAt = System.currentTimeMillis()
                val fastResolved = try {
                    resolveViaInnertubePlayerFast(fallbackId, preferredHeight, context)
                } catch (e: Throwable) {
                    DebugLogStore.e(TAG, "Jalur cepat Innertube exception untuk $fallbackId", e)
                    null
                }
                val fastElapsed = System.currentTimeMillis() - fastStartedAt
                DebugLogStore.d(TAG, "Jalur cepat $fallbackId selesai ${fastElapsed}ms -> ${fastResolved?.activeQuality?.label ?: "NULL ($lastResolveError)"}")
                if (fastResolved != null) {
                    streamCache[cacheKey] = System.currentTimeMillis() to fastResolved
                    return@withContext fastResolved
                }
                val errSnapshot = lastResolveError.orEmpty()
                val loginCookiePresent = hasYoutubeSession()
                val botCheckSnapshot = errSnapshot.contains("LOGIN_REQUIRED", ignoreCase = true) ||
                    errSnapshot.contains("not a bot", ignoreCase = true)
                val http400Snapshot = Regex("HTTP\\s+400").containsMatchIn(errSnapshot)
                if (!loginCookiePresent && botCheckSnapshot) {
                    clearVisitorData(context)
                    lastResolveError = "YouTube meminta verifikasi (bot check) di jaringan ini. Coba ganti jaringan (data seluler) atau login lewat Pengaturan › Akun YouTube."
                    DebugLogStore.w(TAG, "Melewati percobaan ulang karena bot check tanpa cookies login (visitorData di-reset)")
                    return@withContext null
                }
                if (!loginCookiePresent && http400Snapshot) {
                    clearVisitorData(context)
                    lastResolveError = "Permintaan ditolak YouTube (HTTP 400). Coba lagi atau ganti jaringan."
                    DebugLogStore.w(TAG, "Melewati percobaan ulang karena HTTP 400 tanpa cookies login (visitorData di-reset)")
                    return@withContext null
                }
                if (loginCookiePresent && (botCheckSnapshot || http400Snapshot)) {
                    // Login sudah ada tetapi visitor masih ditolak. Bersihkan
                    // visitorData lama lalu coba sekali lagi dengan halaman baru;
                    // jangan menyerah di percobaan identik.
                    DebugLogStore.d(TAG, "Bot check/HTTP 400 dengan sesi login $fallbackId: refresh visitorData")
                    clearVisitorData(context)
                }
                onStage?.invoke("Mencoba ulang jalur stream…")
            }

            val secondAttempt = if (fallbackId.isNotBlank()) {
                try {
                    resolveViaInnertubePlayerFast(fallbackId, preferredHeight, context)
                } catch (e: Throwable) {
                    DebugLogStore.e(TAG, "Percobaan kedua Innertube exception untuk $fallbackId", e)
                    null
                }
            } else {
                resolveViaYtDlpOnly(context, targetUrl, preferredHeight)
            }
            if (secondAttempt != null) {
                streamCache[cacheKey] = System.currentTimeMillis() to secondAttempt
                DebugLogStore.d(TAG, "Percobaan kedua $fallbackId berhasil ${secondAttempt.activeQuality.label}")
                return@withContext secondAttempt
            }
            DebugLogStore.d(TAG, "Resolve $fallbackId total ${System.currentTimeMillis() - resolveStartedAt}ms -> NULL ($lastResolveError)")
            if (hasYoutubeSession() && (
                    lastResolveError.orEmpty().contains("LOGIN_REQUIRED", ignoreCase = true) ||
                        lastResolveError.orEmpty().contains("not a bot", ignoreCase = true)
                    )
            ) {
                lastResolveError = "Sesi YouTube ditolak (${lastResolveError}). Coba Logout lalu Login ulang di Pengaturan › Akun YouTube."
            }
            null
        } catch (e: Throwable) {
            lastResolveError = "${e.javaClass.simpleName}: ${e.message?.take(80)}"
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
        val videoId = extractVideoId(cleanUrl(videoUrl)) ?: return@withContext null
        resolveViaInnertubePlayerFast(videoId, preferredHeight, context)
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

    private data class InnertubeClientSpec(
        val clientName: String,
        val clientId: String,
        val clientVersion: String,
        val userAgent: String,
        val deviceMake: String,
        val deviceModel: String,
        val osName: String,
        val osVersion: String,
        val androidSdkVersion: Int? = null
    )

    // Sama persis dengan client yt-dlp terbaru. Hanya client device (tanpa dukungan
    // cookie) yang mengembalikan URL stream langsung tanpa PO token/cipher:
    // VISIONOS dan IOS_PRODUCER memberi URL adaptif polos yang stabil untuk seluruh
    // range (probe 206 sampai akhir file). Client web/tv sengaja tidak dipakai:
    // tanpa signatureTimestamp mereka menjawab "The page needs to be reloaded" dan
    // formatnya hanya SABR/cipher tanpa `url` langsung.
    //
    // ANDROID_VR (Quest 3 1.65.10) hanya fallback terakhir: URL-nya terverifikasi
    // memberi 403 untuk range setelah ~4 MB pertama, jadi tidak boleh ikut race
    // dengan client utama dan menang cepat lalu gagal di tengah pemutaran.
    private val FAST_INNERTUBE_CLIENTS = listOf(
        InnertubeClientSpec(
            clientName = "VISIONOS",
            clientId = "101",
            clientVersion = "1.02",
            userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15",
            deviceMake = "Apple",
            deviceModel = "RealityDevice17,1",
            osName = "visionOS",
            osVersion = "26.5.23O471"
        ),
        // Fallback untuk konten Made for Kids & AAC/MP4 langsung tanpa PO token.
        InnertubeClientSpec(
            clientName = "IOS_PRODUCER",
            clientId = "92",
            clientVersion = "0.147.945",
            userAgent = "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            deviceMake = "Apple",
            deviceModel = "iPhone16,2",
            osName = "iPhone",
            osVersion = "18.3.2.22D82"
        ),
        InnertubeClientSpec(
            clientName = "ANDROID_VR",
            clientId = "28",
            clientVersion = "1.65.10",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            deviceMake = "Oculus",
            deviceModel = "Quest 3",
            osName = "Android",
            osVersion = "12L",
            androidSdkVersion = 32
        )
    )

    private val PRIMARY_FAST_CLIENT_NAMES = listOf("VISIONOS", "IOS_PRODUCER")
    private val FALLBACK_FAST_CLIENT_NAMES = listOf("ANDROID_VR")

    /**
     * Hanya client web/tv family yang mendukung cookie sesi (`SUPPORTS_COOKIES`
     * di yt-dlp). Client device seperti VISIONOS/IOS_PRODUCER/ANDROID_VR menolak
     * `Cookie`/`Authorization: SAPISIDHASH` dengan HTTP 400 walau sesi valid,
     * sehingga cookie akun TIDAK boleh dilampirkan ke mereka.
     */
    private val COOKIE_CAPABLE_CLIENT_NAMES = setOf(
        "WEB", "WEB_REMIX", "MWEB", "WEB_CREATOR", "WEB_EMBEDDED_PLAYER",
        "TVHTML5", "TVHTML5_SIMPLY"
    )

    internal fun clientSupportsCookies(clientName: String): Boolean =
        clientName in COOKIE_CAPABLE_CLIENT_NAMES

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private const val DOWNLOAD_CHUNK_BYTES = 4L * 1024L * 1024L

    private suspend fun resolveViaInnertubePlayerFast(
        videoId: String,
        preferredHeight: Int,
        context: Context?,
        clientNames: List<String>? = null
    ): ResolvedYoutubeVideo? {
        val clientErrors = java.util.Collections.synchronizedList(mutableListOf<String>())
        val refusals = java.util.Collections.synchronizedList(mutableListOf<PlayerRefusal>())
        val loginSession = hasYoutubeSession()

        // Jalur cepat memakai client device (VISIONOS/IOS_PRODUCER) yang tidak
        // mendukung cookie sesi, jadi visitorData harus anonim dan stabil dari
        // homepage www.youtube.com. Refresh paksa hanya terjadi saat bot check
        // atau HTTP 400.
        val visitorData = getVisitorData(context, forceRefresh = false)
        if (!isValidVisitorData(visitorData)) {
            lastResolveError = "tidak bisa mengambil visitor ID YouTube"
            Log.w(TAG, "Jalur cepat dilewati untuk $videoId: visitorData kosong/tidak valid")
            return null
        }

        val firstRound = runFastRound(videoId, preferredHeight, visitorData!!, clientErrors, refusals, clientNames)
        if (firstRound != null) {
            lastResolveError = null
            return firstRound
        }

        // Bot check dan HTTP 400 sama-sama tanda visitorData yang di-flag atau
        // basi. Coba sekali dengan visitorData segar dari homepage.
        val needsFreshVisitor = refusals.any { it.isBotCheck() } ||
            clientErrors.any { classifyResolveFailure(it) == ResolveFailureKind.HTTP }
        if (needsFreshVisitor) {
            val freshVisitorData = getVisitorData(context, forceRefresh = true)
            if (isValidVisitorData(freshVisitorData) && freshVisitorData != visitorData) {
                Log.w(TAG, "Player menolak $videoId (bot check/HTTP 400), mencoba ulang dengan visitorData segar")
                clientErrors.clear()
                refusals.clear()
                val secondRound = runFastRound(
                    videoId,
                    preferredHeight,
                    freshVisitorData!!,
                    clientErrors,
                    refusals,
                    clientNames
                )
                if (secondRound != null) {
                    lastResolveError = null
                    return secondRound
                }
            }
        }

        lastResolveError = if (clientErrors.isNotEmpty()) {
            clientErrors.take(6).joinToString("; ")
        } else {
            "timeout jalur cepat"
        }
        val failureKinds = clientErrors
            .map { classifyResolveFailure(it).name }
            .distinct()
            .joinToString(",")
        DebugLogStore.d(
            TAG,
            "Resolve gagal video=$videoId client=${clientNames?.joinToString(",") ?: "anonymous-all"} " +
                "kategori=${failureKinds.ifBlank { "NO_FORMAT" }} session=$loginSession " +
                "visitor=${visitorData.take(8)}… (len=${visitorData.length}) error=$lastResolveError"
        )
        Log.w(TAG, "Semua client jalur cepat gagal untuk $videoId: $lastResolveError")
        return null
    }

    private suspend fun runFastRound(
        videoId: String,
        preferredHeight: Int,
        visitorData: String,
        clientErrors: MutableList<String>,
        refusals: MutableList<PlayerRefusal>,
        clientNames: List<String>? = null
    ): ResolvedYoutubeVideo? {
        val permitted = clientNames?.toSet()
        val primary = FAST_INNERTUBE_CLIENTS.filter {
            it.clientName in PRIMARY_FAST_CLIENT_NAMES && (permitted == null || it.clientName in permitted)
        }
        val fallback = FAST_INNERTUBE_CLIENTS.filter {
            it.clientName in FALLBACK_FAST_CLIENT_NAMES && (permitted == null || it.clientName in permitted)
        }
        primary.takeIf { it.isNotEmpty() }?.let { specs ->
            val result = runFastClientBatch(videoId, preferredHeight, visitorData, specs, clientErrors, refusals)
            if (result != null) return result
        }
        return fallback.takeIf { it.isNotEmpty() }?.let { specs ->
            runFastClientBatch(videoId, preferredHeight, visitorData, specs, clientErrors, refusals)
        }
    }

    private suspend fun runFastClientBatch(
        videoId: String,
        preferredHeight: Int,
        visitorData: String,
        specs: List<InnertubeClientSpec>,
        clientErrors: MutableList<String>,
        refusals: MutableList<PlayerRefusal>
    ): ResolvedYoutubeVideo? {
        val preferredName = specs.first().clientName
        var bestFallback: ResolvedYoutubeVideo? = null
        val fastResult = withTimeoutOrNull(12000L) {
            coroutineScope {
                val resultChannel = Channel<Pair<String, ResolvedYoutubeVideo?>>(specs.size)
                val jobs = specs.map { spec ->
                    launch(Dispatchers.IO) {
                        val res = fetchInnertubeSingleClient(
                            videoId = videoId,
                            preferredHeight = preferredHeight,
                            spec = spec,
                            visitorData = visitorData,
                            onError = { err -> clientErrors.add("${spec.clientName}: $err") },
                            onRefusal = { refusal -> refusals.add(refusal) }
                        )
                        resultChannel.trySend(spec.clientName to res)
                    }
                }

                repeat(specs.size) {
                    val (clientName, candidate) = resultChannel.receive()
                    if (candidate != null) {
                        // Client utama (VISIONOS) selalu menang walau datang belakangan;
                        // client fallback hanya disimpan sebagai cadangan sambil menunggu.
                        if (clientName == preferredName) {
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

    /**
     * Cookies gabungan dari semua host YouTube yang relevan. Sebelumnya
     * `getCookie("https://www.youtube.com") ?: getCookie("https://m.youtube.com")`
     * berhenti pada string kosong pertama sehingga cookie dari
     * `music.youtube.com` (login lewat YouTube Music) tidak pernah terbaca.
     */
    internal fun collectCookieHeader(getCookie: (String) -> String?, rawHost: String): String {
        val hosts = listOf(
            "https://$rawHost",
            "https://www.youtube.com",
            "https://m.youtube.com",
            "https://music.youtube.com"
        ).distinct()
        val pairs = LinkedHashMap<String, String>()
        for (host in hosts) {
            val raw = getCookie(host)?.takeIf { it.isNotBlank() } ?: continue
            for (part in raw.split(';')) {
                val trimmed = part.trim()
                val idx = trimmed.indexOf('=')
                if (idx <= 0) continue
                val name = trimmed.substring(0, idx).trim()
                val value = trimmed.substring(idx + 1).trim()
                if (name.isEmpty()) continue
                // Host pertama menang agar nilai spesifik (mis. SAPISID 3P) tidak tertimpa.
                pairs.putIfAbsent(name, value)
            }
        }
        return pairs.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    /** True bila header cookie memuat sesi login Google lengkap (LOGIN_INFO + SAPISID). */
    internal fun hasLoginCookie(cookieHeader: String): Boolean {
        if (cookieHeader.isBlank()) return false
        val pairs = cookieHeader.split(';')
            .mapNotNull { part ->
                val idx = part.indexOf('=')
                if (idx <= 0) null
                else part.substring(0, idx).trim() to part.substring(idx + 1).trim()
            }
            .toMap()
        val loginInfo = pairs["LOGIN_INFO"].orEmpty()
        if (loginInfo.isBlank() || loginInfo.equals("deleted", ignoreCase = true)) return false
        return listOf("SAPISID", "__Secure-3PAPISID", "__Secure-1PAPISID").any { name ->
            pairs[name].orEmpty().isNotBlank()
        }
    }

    fun getYoutubeCookieString(): String? {
        return try {
            val cookieManager = android.webkit.CookieManager.getInstance()
            collectCookieHeader({ host -> cookieManager.getCookie(host) }, "www.youtube.com")
                .takeIf { it.isNotBlank() }
        } catch (_: Throwable) {
            null
        }
    }

    fun hasYoutubeSession(): Boolean = hasLoginCookie(getYoutubeCookieString().orEmpty())

    private fun cookieValue(cookieHeader: String, name: String): String? =
        cookieHeader.split(';')
            .asSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("$name=") }
            ?.substringAfter('=')
            ?.trim()
            ?.takeIf { it.isNotBlank() }

    /**
     * Header `Authorization` format yt-dlp: maksimal tiga skema (`SAPISIDHASH`,
     * `SAPISID1PHASH`, `SAPISID3PHASH`) dipisah spasi, masing-masing
     * `<ts>_<sha1("<ts> <sid> <origin>")>`. `origin` WAJIB sama dengan header
     * `Origin` request.
     */
    internal fun buildSapisidAuthHeader(cookieHeader: String, origin: String): String? {
        return try {
            val sapisid = cookieValue(cookieHeader, "SAPISID")
                ?: cookieValue(cookieHeader, "__Secure-3PAPISID")
            val oneParty = cookieValue(cookieHeader, "__Secure-1PAPISID")
            val threeParty = cookieValue(cookieHeader, "__Secure-3PAPISID")
            if (sapisid == null && oneParty == null && threeParty == null) return null
            val timestamp = System.currentTimeMillis() / 1000L
            fun schemeHash(scheme: String, sid: String): String {
                val digest = java.security.MessageDigest.getInstance("SHA-1")
                    .digest("$timestamp $sid $origin".toByteArray(Charsets.UTF_8))
                    .joinToString("") { "%02x".format(it) }
                return "$scheme ${timestamp}_$digest"
            }
            val parts = buildList {
                if (sapisid != null) add(schemeHash("SAPISIDHASH", sapisid))
                if (oneParty != null) add(schemeHash("SAPISID1PHASH", oneParty))
                if (threeParty != null) add(schemeHash("SAPISID3PHASH", threeParty))
            }
            parts.takeIf { it.isNotEmpty() }?.joinToString(" ")
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun fetchInnertubeSingleClient(
        videoId: String,
        preferredHeight: Int,
        spec: InnertubeClientSpec,
        visitorData: String,
        onError: ((String) -> Unit)? = null,
        onRefusal: ((PlayerRefusal) -> Unit)? = null
    ): ResolvedYoutubeVideo? {
        val clientName = spec.clientName
        val userAgent = spec.userAgent
        try {
            // hl/gl dipaksa en/US seperti ym-port: teks reason penolakan dicocokkan
            // sebagai bahasa Inggris saat membedakan bot check dari batas umur.
            val payload = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", spec.clientName)
                        put("clientVersion", spec.clientVersion)
                        put("hl", "en")
                        put("gl", "US")
                        put("deviceMake", spec.deviceMake)
                        put("deviceModel", spec.deviceModel)
                        put("userAgent", spec.userAgent)
                        put("osName", spec.osName)
                        put("osVersion", spec.osVersion)
                        spec.androidSdkVersion?.let { put("androidSdkVersion", it) }
                        put("visitorData", visitorData)
                    })
                })
                put("videoId", videoId)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
            }

            val endpoint = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
            val origin = "https://www.youtube.com"
            val reqBuilder = Request.Builder()
                .url(endpoint)
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .header("Content-Type", "application/json")
                .header("User-Agent", userAgent)
                .header("X-YouTube-Client-Name", spec.clientId)
                .header("X-YouTube-Client-Version", spec.clientVersion)
                .header("X-Goog-Visitor-Id", visitorData)
                .header("Origin", origin)
            // Client device (VISIONOS/IOS_PRODUCER/ANDROID_VR) tidak mendukung
            // cookie sesi; melampirkan Cookie/SAPISIDHASH ke mereka dijawab HTTP 400.
            if (clientSupportsCookies(spec.clientName)) {
                val cookieHeader = getYoutubeCookieString()
                if (!cookieHeader.isNullOrBlank()) {
                    reqBuilder.header("Cookie", cookieHeader)
                    buildSapisidAuthHeader(cookieHeader, origin)?.let { auth ->
                        reqBuilder.header("Authorization", auth)
                        reqBuilder.header("X-Origin", origin)
                        reqBuilder.header("X-Goog-AuthUser", "0")
                    }
                }
            }

            val body = FastHttpClient.fastApiClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val code = resp.code
                    onError?.invoke("HTTP $code")
                    return null
                }
                resp.body?.string() ?: run {
                    onError?.invoke("empty body")
                    return null
                }
            }
            val root = JSONObject(body)

            val playabilityObj = root.optJSONObject("playabilityStatus")
            val playability = playabilityObj?.optString("status", "").orEmpty()
            if (playability != "OK") {
                val reason = playabilityObj?.optString("reason", "").orEmpty()
                val status = playability.ifBlank { "UNPLAYABLE" }
                onRefusal?.invoke(PlayerRefusal(clientName, status, reason))
                onError?.invoke(if (reason.isNotBlank()) "$status: $reason" else status)
                return null
            }

            val videoDetails = root.optJSONObject("videoDetails")
            val streamingData = root.optJSONObject("streamingData") ?: return null
            val subtitleUrl = root.optJSONObject("captions")
                ?.optJSONObject("playerCaptionsTracklistRenderer")
                ?.optJSONArray("captionTracks")
                ?.optJSONObject(0)
                ?.optString("baseUrl", "")
                ?.takeIf { it.isNotBlank() }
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
                    ,subtitleUrl = subtitleUrl
                )
            }

            val muxed = streamingData.optJSONArray("formats") ?: JSONArray()
            val adaptive = streamingData.optJSONArray("adaptiveFormats") ?: JSONArray()

            // Cari audio terbaik (MP4/AAC diutamakan) + audio Opus terbaik
            // untuk pasangan VP9/WebM jalur Sedang Hemat.
            var bestAudioUrl: String? = null
            var bestAudioMime: String? = null
            var bestAudioBitrate = -1L
            var bestOpusUrl: String? = null
            var bestOpusMime: String? = null
            var bestOpusBitrate = -1L
            for (i in 0 until adaptive.length()) {
                val f = adaptive.optJSONObject(i) ?: continue
                val url = f.optString("url", "")
                val mime = f.optString("mimeType", "")
                if (url.isBlank() || !mime.startsWith("audio/")) continue
                val isM4a = mime.contains("mp4a", ignoreCase = true)
                val rawBitrate = f.optLong("bitrate", 0L)
                val bitrate = rawBitrate + if (isM4a) 1_000_000L else 0L
                if (bitrate > bestAudioBitrate) {
                    bestAudioBitrate = bitrate
                    bestAudioUrl = url
                    bestAudioMime = mime
                }
                if (mime.contains("opus", ignoreCase = true) && rawBitrate > bestOpusBitrate) {
                    bestOpusBitrate = rawBitrate
                    bestOpusUrl = url
                    bestOpusMime = mime
                }
            }

            val optionsByHeight = mutableMapOf<Int, Pair<Int, StreamQualityOption>>()
            val vp9ByHeight = mutableMapOf<Int, Pair<Long, StreamQualityOption>>()
            val hevcByHeight = mutableMapOf<Int, Pair<Long, StreamQualityOption>>()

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
                        audioUrl = if (isMuxed) null else bestAudioUrl,
                        videoMime = mime,
                        audioMime = if (isMuxed) null else bestAudioMime
                    )
                }

                // Jalur Sedang Hemat: simpan opsi VP9/AV1 bitrate tertinggi per
                // ketinggian. Audio dipasangkan Opus bila ada, selain itu AAC
                // terbaik — mux WebM akan menolaknya di perangkat yang tidak
                // mendukung dan pemanggil jatuh ke jalur transcode.
                // WebM VP9 harus dipasangkan dengan Opus. AAC/MP4a boleh untuk
                // jalur MP4 H.264, tetapi membuat muxer WebM menolak format.
                val vp9AudioUrl = bestOpusUrl
                // Jalur ini khusus VP9. AV1 memerlukan decoder terpisah dan
                // tidak boleh dipilih hanya karena perangkat mendukung VP9.
                val isEfficientCodec = mime.contains("vp9", ignoreCase = true)
                if (!isMuxed && isEfficientCodec && vp9AudioUrl != null) {
                    val vp9Bitrate = f.optLong("bitrate", 0L)
                    val existingVp9 = vp9ByHeight[height]
                    if (existingVp9 == null || vp9Bitrate > existingVp9.first) {
                        vp9ByHeight[height] = vp9Bitrate to StreamQualityOption(
                            label = "${height}p",
                            height = height,
                            videoUrl = url,
                            audioUrl = vp9AudioUrl,
                            videoMime = mime,
                            audioMime = bestOpusMime
                        )
                    }
                }

                val hevcAudioUrl = bestAudioUrl
                if (!isMuxed && (mime.contains("hvc1", true) || mime.contains("hev1", true))) {
                    if (hevcAudioUrl != null) {
                        val bitrate = f.optLong("bitrate", 0L)
                        val existingHevc = hevcByHeight[height]
                        if (existingHevc == null || bitrate > existingHevc.first) {
                            hevcByHeight[height] = bitrate to StreamQualityOption(
                                label = "${height}p",
                                height = height,
                                videoUrl = url,
                                audioUrl = hevcAudioUrl,
                                videoMime = mime,
                                audioMime = bestAudioMime
                            )
                        }
                    }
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
            val vp9Options = vp9ByHeight.entries
                .sortedByDescending { it.key }
                .map { it.value.second }
            val hevcOptions = hevcByHeight.entries
                .sortedByDescending { it.key }
                .map { it.value.second }
            DebugLogStore.d(
                TAG,
                "Format adaptif (${clientName}): video=" +
                    optionsByHeight.values.joinToString(",") { "${it.second.height}p:${it.second.videoMime}" } +
                " vp9/av1=" + vp9Options.joinToString(",") { "${it.height}p:${it.videoMime.substringBefore(';')}" } +
                    " audio=" + bestAudioMime + " opus=" + bestOpusMime
            )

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

            // Stream adaptif (video+audio terpisah) kadang diblokir 403 oleh YouTube tanpa PO Token;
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
                vp9Options = vp9Options,
                hevcOptions = hevcOptions,
                isLive = isLive,
                userAgent = userAgent
                ,subtitleUrl = subtitleUrl
            )
        } catch (e: Throwable) {
            onError?.invoke(e.javaClass.simpleName)
            Log.w(TAG, "Fast Innertube /player ($clientName) gagal untuk $videoId: ${e.message}")
            return null
        }
    }

    private fun isStreamUrlAccessible(url: String, userAgent: String): Boolean {
        if (!url.startsWith("http", ignoreCase = true)) return true
        return try {
            val req = Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", userAgent)
                .header("Referer", "https://www.youtube.com/")
                .header("Origin", "https://www.youtube.com")
                .header("Range", "bytes=0-0")
                .build()
            FastHttpClient.probeClient.newCall(req).execute().use { resp ->
                val code = resp.code
                when {
                    code in 200..399 -> true
                    code == 403 || code == 404 || code == 410 -> {
                        Log.w(TAG, "Stream URL ditolak (HTTP $code)")
                        false
                    }
                    else -> true
                }
            }
        } catch (e: Throwable) {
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
     * Innertube `/youtubei/v1/player` per client (VISIONOS, IOS_PRODUCER, ANDROID_VR)
     * yang hanya membaca `videoDetails` + `microformat`, tanpa memeriksa URL stream.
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
                        durationSeconds = parseDurationTextToSeconds(resolved.durationText),
                        subtitleUrl = resolved.subtitleUrl
                    )
                }

                var visitorData = getVisitorData(context, forceRefresh = false)
                if (!isValidVisitorData(visitorData)) {
                    Log.w(TAG, "Fast video info dilewati untuk $videoId: visitorData kosong/tidak valid")
                    return@withContext null
                }
                var info = FAST_INNERTUBE_CLIENTS.firstNotNullOfOrNull { spec ->
                    fetchFastVideoInfoSingleClient(videoId, spec, visitorData!!)
                }
                if (info == null) {
                    val freshVisitorData = getVisitorData(context, forceRefresh = true)
                    if (isValidVisitorData(freshVisitorData) && freshVisitorData != visitorData) {
                        visitorData = freshVisitorData
                        info = FAST_INNERTUBE_CLIENTS.firstNotNullOfOrNull { spec ->
                            fetchFastVideoInfoSingleClient(videoId, spec, visitorData!!)
                        }
                    }
                }
                info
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
        spec: InnertubeClientSpec,
        visitorData: String
    ): FastVideoInfo? {
        val clientName = spec.clientName
        val userAgent = spec.userAgent
        return try {
            val payload = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", spec.clientName)
                        put("clientVersion", spec.clientVersion)
                        put("hl", "en")
                        put("gl", "US")
                        put("deviceMake", spec.deviceMake)
                        put("deviceModel", spec.deviceModel)
                        put("userAgent", spec.userAgent)
                        put("osName", spec.osName)
                        put("osVersion", spec.osVersion)
                        spec.androidSdkVersion?.let { put("androidSdkVersion", it) }
                        put("visitorData", visitorData)
                    })
                })
                put("videoId", videoId)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
            }

            val endpoint = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
            val origin = "https://www.youtube.com"
            val reqBuilder = Request.Builder()
                .url(endpoint)
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .header("Content-Type", "application/json")
                .header("User-Agent", userAgent)
                .header("X-YouTube-Client-Name", spec.clientId)
                .header("X-YouTube-Client-Version", spec.clientVersion)
                .header("X-Goog-Visitor-Id", visitorData)
                .header("Origin", origin)
            // Client device (VISIONOS/IOS_PRODUCER/ANDROID_VR) tidak mendukung
            // cookie sesi; melampirkan Cookie/SAPISIDHASH ke mereka dijawab HTTP 400.
            if (clientSupportsCookies(spec.clientName)) {
                val cookieHeader = getYoutubeCookieString()
                if (!cookieHeader.isNullOrBlank()) {
                    reqBuilder.header("Cookie", cookieHeader)
                    buildSapisidAuthHeader(cookieHeader, origin)?.let { auth ->
                        reqBuilder.header("Authorization", auth)
                        reqBuilder.header("X-Origin", origin)
                        reqBuilder.header("X-Goog-AuthUser", "0")
                    }
                }
            }

            val body = FastHttpClient.client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                resp.body?.string() ?: return null
            }
            val root = JSONObject(body)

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
            val subtitleUrl = root.optJSONObject("captions")
                ?.optJSONObject("playerCaptionsTracklistRenderer")
                ?.optJSONArray("captionTracks")?.optJSONObject(0)
                ?.optString("baseUrl", "")?.takeIf { it.isNotBlank() }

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
                tags = tags,
                subtitleUrl = subtitleUrl
            )
        } catch (e: Throwable) {
            Log.w(TAG, "Fast video info ($clientName) gagal untuk $videoId: ${e.message}")
            null
        }
    }

    /**
     * Jalur cepat unduhan langsung via HTTP/1.1 IPv4-pinned (OkHttp) tanpa Python/yt-dlp.
     * - Untuk audio-only: mengunduh stream audio terbaik (M4A) langsung ke file.
     * - Untuk video: mengunduh stream video dan audio secara paralel per chunk 4 MB,
     *   lalu menggabungkannya secara native dengan Android MediaExtractor + MediaMuxer
     *   (tanpa subprocess FFmpeg).
     * Mengembalikan null bila URL tidak tersedia, format tidak cocok untuk MediaMuxer,
     * atau terjadi HTTP 403/error agar pemanggil fallback dengan mulus ke yt-dlp.
     */
    suspend fun downloadVideoFast(
        context: Context,
        videoUrl: String,
        title: String,
        preferredHeight: Int,
        isAudioOnly: Boolean,
        destDirectory: File,
        // Transcode "Sedang Hemat": bila transcodeHeight > 0, file hasil unduh/mux
        // di-encode ulang ke tinggi & bitrate ini sebelum disimpan final.
        targetVideoBitrateKbps: Int = 0,
        targetAudioBitrateKbps: Int = 0,
        transcodeHeight: Int = 0,
        onProgress: (progress: Float, etaInSeconds: Long, stage: String) -> Unit
    ): File? = withContext(Dispatchers.IO) {
        val targetUrl = cleanUrl(videoUrl)
        val videoId = extractVideoId(targetUrl) ?: return@withContext null
        if (!destDirectory.exists()) destDirectory.mkdirs()

        val safeTitle = sanitizeFileTitle(title.ifBlank { videoId })
        val tempVideo = File(destDirectory, "$safeTitle-[$videoId].vtmp.mp4.part")
        val tempAudio = File(destDirectory, "$safeTitle-[$videoId].atmp.m4a.part")

        try {
            val resolveHeight = if (isAudioOnly) 360 else preferredHeight.coerceAtLeast(240)
            val cacheKey = "$videoId:$resolveHeight"
            val now = System.currentTimeMillis()
            val resolved = streamCache[cacheKey]?.takeIf { now - it.first < STREAM_CACHE_TTL_MS }?.second
                ?: streamCache.entries.firstOrNull { (k, v) ->
                    k.startsWith("$videoId:") && now - v.first < STREAM_CACHE_TTL_MS
                }?.value?.second
                ?: resolveViaInnertubePlayerFast(videoId, resolveHeight, context)?.also {
                    streamCache[cacheKey] = System.currentTimeMillis() to it
                }
                ?: return@withContext null

            if (resolved.isLive) return@withContext null
            val userAgent = resolved.userAgent ?: FAST_INNERTUBE_CLIENTS.first().userAgent

            // VP9 hardware adalah pilihan hemat tanpa transcode. WebM dipakai
            // karena pasangan VP9 + Opus tidak dapat dimasukkan ke MP4 oleh
            // MediaMuxer Android. Hanya aktif jika decoder hardware terdeteksi.
            if (!isAudioOnly && targetVideoBitrateKbps > 0 &&
                !canConfigureHardwareDecoder(preferredHeight, "video/hevc") &&
                canConfigureHardwareDecoder(preferredHeight, "video/x-vnd.on2.vp9", "video/vp9")) {
                val vp9Done = tryDownloadVp9Direct(
                    resolved = resolved,
                    userAgent = userAgent,
                    destDirectory = destDirectory,
                    safeTitle = safeTitle,
                    videoId = videoId,
                    tempVideo = tempVideo,
                    tempAudio = tempAudio,
                    targetHeight = preferredHeight,
                    onProgress = onProgress
                )
                if (vp9Done != null) return@withContext vp9Done
            }

            if (isAudioOnly) {
                val audioUrl = resolved.audioStreamUrl?.takeIf {
                    it.startsWith("http") && !it.contains(".m3u8", true) && !it.contains(".mpd", true)
                } ?: return@withContext null
                val outFile = File(destDirectory, "$safeTitle-[$videoId].m4a")
                val ok = downloadBoundedToFile(audioUrl, userAgent, tempAudio) { pct ->
                    onProgress(pct.coerceIn(0f, 99f), 0L, "Audio (${pct.toInt()}%)")
                }
                if (!ok) {
                    tempAudio.delete()
                    return@withContext null
                }
                if (outFile.exists()) outFile.delete()
                return@withContext if (tempAudio.renameTo(outFile)) outFile else null
            }

            // Pilih opsi yang paling sesuai dengan preferredHeight (jangan terima 360p jika user minta >=720p)
            val hevcOpt = if (targetVideoBitrateKbps > 0 &&
                canConfigureHardwareDecoder(preferredHeight, "video/hevc")) {
                resolved.hevcOptions
                    .filter { it.height <= preferredHeight }
                    .maxByOrNull { it.height }
            } else null
            val h264Opt = resolved.qualityOptions
                .filter { it.height <= preferredHeight }
                .filter { it.videoMime.contains("avc1", ignoreCase = true) || it.audioUrl == null }
                .maxByOrNull { it.height }
            val selectedOpt = hevcOpt ?: h264Opt
                ?: resolved.activeQuality
            val useDirectHevc = hevcOpt != null
            if (hevcOpt != null) {
                DebugLogStore.d(TAG, "Sedang Hemat: memakai HEVC ${hevcOpt.height}p langsung karena decoder hardware tersedia")
            }
            if (preferredHeight >= 720 && selectedOpt.height < 480) {
                Log.d(TAG, "Fast download dilewati: hanya tersedia ${selectedOpt.height}p untuk target ${preferredHeight}p")
                return@withContext null
            }
            val vUrl = selectedOpt.videoUrl
            val aUrl = selectedOpt.audioUrl
            if (!useDirectHevc && !selectedOpt.videoMime.contains("avc1", true) && aUrl != null) {
                DebugLogStore.d(TAG, "Tidak ada stream H.264 yang kompatibel untuk fallback MP4")
                return@withContext null
            }
            if (!vUrl.startsWith("http") || vUrl.contains(".m3u8", true) || vUrl.contains(".mpd", true)) {
                return@withContext null
            }
            if (aUrl != null && (!aUrl.startsWith("http") || aUrl.contains(".m3u8", true) || aUrl.contains(".mpd", true))) {
                return@withContext null
            }

            val outFile = File(destDirectory, "$safeTitle-[$videoId].mp4")

            // Bitrate efektif Sedang Hemat dihitung dari ukuran stream Rendah
            // video ini sendiri (bukan konstanta preset), agar ukuran hasil
            // transcode benar-benar setara Rendah untuk durasi apa pun.
            val ecoTarget = if (transcodeHeight > 0 && targetVideoBitrateKbps > 0) {
                estimateEcoBitrates(resolved, userAgent, targetVideoBitrateKbps, targetAudioBitrateKbps)
            } else {
                EcoTarget(targetVideoBitrateKbps, targetAudioBitrateKbps)
            }

            if (aUrl.isNullOrBlank()) {
                // Stream muxed tunggal — download langsung tanpa muxing
                val ecoCap = if (transcodeHeight > 0 && targetVideoBitrateKbps > 0) 90f else 99f
                val ok = downloadBoundedToFile(vUrl, userAgent, tempVideo) { pct ->
                    onProgress(pct.coerceIn(0f, ecoCap), 0L, "Video (${pct.toInt()}%)")
                }
                if (!ok) {
                    tempVideo.delete()
                    return@withContext null
                }
                val finished = finalizeMp4Download(
                    context, tempVideo, outFile,
                    if (useDirectHevc) 0 else ecoTarget.videoKbps,
                    if (useDirectHevc) 0 else ecoTarget.audioKbps,
                    if (useDirectHevc) 0 else transcodeHeight,
                    userAgent, onProgress
                )
                if (finished != null) onProgress(100f, 0L, "Selesai")
                return@withContext finished
            }

            // Split adaptive: download video & audio secara paralel
            val videoPct = AtomicLong(0L)
            val audioPct = AtomicLong(0L)
            fun emitCombined() {
                val combined = (videoPct.get() * 0.65f + audioPct.get() * 0.25f).coerceIn(0f, 90f)
                onProgress(combined, 0L, "Mengunduh (${combined.toInt()}%)")
            }

            val (videoOk, audioOk) = coroutineScope {
                val vJob = async(Dispatchers.IO) {
                    downloadBoundedToFile(vUrl, userAgent, tempVideo) { pct ->
                        videoPct.set(pct.toLong())
                        emitCombined()
                    }
                }
                val aJob = async(Dispatchers.IO) {
                    downloadBoundedToFile(aUrl, userAgent, tempAudio) { pct ->
                        audioPct.set(pct.toLong())
                        emitCombined()
                    }
                }
                vJob.await() to aJob.await()
            }

            if (!videoOk || !audioOk) {
                tempVideo.delete()
                tempAudio.delete()
                return@withContext null
            }

            val needsEco = !useDirectHevc && transcodeHeight > 0 && targetVideoBitrateKbps > 0
            onProgress(90f, 0L, "Menggabungkan...")
            val tempMuxed = File(destDirectory, "$safeTitle-[$videoId].mux.mp4.part")
            // Muxing dipetakan ke rentang 90→95 (preset biasa) atau 90→92
            // (Sedang Hemat, dilanjutkan transcode 92–99) berdasarkan byte
            // yang sudah disalin, agar kartu unduhan tidak terlihat stuck.
            val muxEndPct = if (needsEco) 92f else 95f
            val muxOk = muxDownloadedStreams(tempVideo, tempAudio, tempMuxed) { fraction ->
                val muxPct = 90f + fraction.coerceIn(0f, 1f) * (muxEndPct - 90f)
                onProgress(muxPct, 0L, "Menggabungkan... (${muxPct.toInt()}%)")
            }
            tempVideo.delete()
            tempAudio.delete()

            if (!muxOk || !tempMuxed.exists() || tempMuxed.length() == 0L) {
                tempMuxed.delete()
                return@withContext null
            }
            val finished = finalizeMp4Download(
                context, tempMuxed, outFile,
                if (useDirectHevc) 0 else ecoTarget.videoKbps,
                if (useDirectHevc) 0 else ecoTarget.audioKbps,
                if (useDirectHevc) 0 else transcodeHeight,
                userAgent, onProgress
            ) ?: return@withContext null
            onProgress(100f, 0L, "Selesai")
            finished
        } catch (e: kotlinx.coroutines.CancellationException) {
            tempVideo.delete()
            tempAudio.delete()
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "Fast direct download gagal untuk $videoId: ${e.message}")
            tempVideo.delete()
            tempAudio.delete()
            null
        }
    }

    /** Mengambil estimasi ukuran gabungan video dan audio tanpa mengunduh isi stream. */
    suspend fun estimateDownloadSize(
        context: Context,
        videoUrl: String,
        preferredHeight: Int
    ): Long? = withContext(Dispatchers.IO) {
        val videoId = extractVideoId(cleanUrl(videoUrl)) ?: return@withContext null
        val resolved = resolveViaInnertubePlayerFast(
            videoId = videoId,
            preferredHeight = preferredHeight.coerceAtLeast(240),
            context = context
        ) ?: return@withContext null
        val option = resolved.qualityOptions
            .filter { it.height <= preferredHeight }
            .maxByOrNull { it.height }
            ?: resolved.qualityOptions.minByOrNull { it.height }
            ?: return@withContext null
        val agent = resolved.userAgent ?: FAST_INNERTUBE_CLIENTS.first().userAgent
        val videoBytes = probeContentLength(option.videoUrl, agent) ?: return@withContext null
        val audioBytes = option.audioUrl?.let { probeContentLength(it, agent) } ?: 0L
        (videoBytes + audioBytes).takeIf { it > 0L }
    }

    /**
     * Percobaan jalur Sedang Hemat tanpa transcode: unduh stream VP9/AV1 + audio
     * ≤[targetHeight] apa adanya dan mux menjadi WebM. Mengembalikan file
     * final, atau null bila codec efisien tidak tersedia/gagal di perangkat — pemanggil
     * lalu memakai jalur unduh AVC + transcode seperti biasa.
     */
    private suspend fun tryDownloadVp9Direct(
        resolved: ResolvedYoutubeVideo,
        userAgent: String,
        destDirectory: File,
        safeTitle: String,
        videoId: String,
        tempVideo: File,
        tempAudio: File,
        targetHeight: Int,
        onProgress: (progress: Float, etaInSeconds: Long, stage: String) -> Unit
    ): File? {
        val vp9Opt = resolved.vp9Options
            .filter { it.height <= targetHeight && it.height >= 360 }
            .sortedWith(compareByDescending<StreamQualityOption> { it.height }.thenBy {
                if (it.videoMime.contains("vp9", true)) 0 else 1
            })
            .firstOrNull()
        DebugLogStore.d(
            TAG,
            "Opsi codec efisien Sedang Hemat: tersedia=${resolved.vp9Options.map { "${it.height}p/${it.videoMime}" }} dipilih=${vp9Opt?.videoMime}"
        )
        if (vp9Opt == null) return null
        val vUrl = vp9Opt.videoUrl
        val aUrl = vp9Opt.audioUrl ?: return null
        if (!vUrl.startsWith("http") || vUrl.contains(".m3u8", true) || vUrl.contains(".mpd", true)) return null
        if (!aUrl.startsWith("http") || aUrl.contains(".m3u8", true) || aUrl.contains(".mpd", true)) return null

        val outFile = File(destDirectory, "$safeTitle-[$videoId].webm")
        val tempMuxed = File(destDirectory, "$safeTitle-[$videoId].mux.webm.part")
        try {
            val videoPct = AtomicLong(0L)
            val audioPct = AtomicLong(0L)
            fun emitCombined() {
                val combined = (videoPct.get() * 0.65f + audioPct.get() * 0.25f).coerceIn(0f, 90f)
                onProgress(combined, 0L, "Mengunduh (${combined.toInt()}%)")
            }
            val (videoOk, audioOk) = coroutineScope {
                val vJob = async(Dispatchers.IO) {
                    downloadBoundedToFile(vUrl, userAgent, tempVideo) { pct ->
                        videoPct.set(pct.toLong())
                        emitCombined()
                    }
                }
                val aJob = async(Dispatchers.IO) {
                    downloadBoundedToFile(aUrl, userAgent, tempAudio) { pct ->
                        audioPct.set(pct.toLong())
                        emitCombined()
                    }
                }
                vJob.await() to aJob.await()
            }
            if (!videoOk || !audioOk) {
                DebugLogStore.d(TAG, "Download VP9 langsung gagal, lanjut ke H.264 tanpa transcode")
                tempVideo.delete()
                tempAudio.delete()
                return null
            }

            onProgress(90f, 0L, "Menggabungkan...")
            val muxOk = muxDownloadedStreams(
                videoFile = tempVideo,
                audioFile = tempAudio,
                outputFile = tempMuxed,
                muxFormat = MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM,
                videoMimeChecker = { mime ->
                    mime.contains("vp9", ignoreCase = true) ||
                        mime.contains("av01", ignoreCase = true) ||
                        mime.contains("vp8", ignoreCase = true)
                },
                audioMimeChecker = { mime ->
                    mime.contains("opus", ignoreCase = true) ||
                        mime.contains("vorbis", ignoreCase = true) ||
                        mime.contains("mp4a", ignoreCase = true)
                }
            ) { fraction ->
                val muxPct = 90f + fraction.coerceIn(0f, 1f) * 5f
                onProgress(muxPct, 0L, "Menggabungkan... (${muxPct.toInt()}%)")
            }
            tempVideo.delete()
            tempAudio.delete()
            if (!muxOk || !tempMuxed.exists() || tempMuxed.length() == 0L) {
                tempMuxed.delete()
                DebugLogStore.d(TAG, "Mux WebM VP9 gagal di perangkat ini, lanjut ke H.264 tanpa transcode")
                return null
            }

            if (outFile.exists()) outFile.delete()
            val moved = tempMuxed.renameTo(outFile) || try {
                tempMuxed.copyTo(outFile, overwrite = true)
                true
            } catch (_: Exception) {
                false
            }
            tempMuxed.delete()
            if (!moved || !outFile.exists() || outFile.length() == 0L) return null

            onProgress(100f, 0L, "Selesai")
            DebugLogStore.d(TAG, "Sedang Hemat jalur VP9 langsung selesai: ${outFile.name} (${outFile.length()} b)")
            return outFile
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Jalur VP9 langsung gagal: ${e.message}", e)
            DebugLogStore.d(TAG, "Jalur VP9 langsung gagal (${e.message}), lanjut ke H.264 tanpa transcode")
            tempVideo.delete()
            tempAudio.delete()
            tempMuxed.delete()
            return null
        }
    }

    /**
     * Menaksir bitrate Sedang Hemat per-video dari ukuran stream Rendah-nya
     * sendiri: total byte stream ≤240p (probe Content-Range) dibagi durasi.
     * Audio dipatok proporsional (20% total, 32–64 kbps); video sisanya dengan
     * lantai [MIN_ECO_VIDEO_KBPS] agar hasil tidak hancur untuk sumber yang
     * bitrate Rendahnya sangat rendah. Kegagalan probe apa pun → fallback
     * ke konstanta preset.
     */
    private suspend fun estimateEcoBitrates(
        resolved: ResolvedYoutubeVideo,
        userAgent: String,
        fallbackVideoKbps: Int,
        fallbackAudioKbps: Int
    ): EcoTarget {
        val fallback = EcoTarget(fallbackVideoKbps, fallbackAudioKbps)
        try {
            val lowOpt = resolved.qualityOptions.firstOrNull { it.height <= 240 }
                ?: resolved.qualityOptions.firstOrNull { it.height <= 360 }
                ?: return fallback
            val durationSec = parseDurationTextToSeconds(resolved.durationText).takeIf { it > 0L } ?: return fallback
            val videoBytes = probeContentLength(lowOpt.videoUrl, userAgent) ?: return fallback
            coroutineContext.ensureActive()
            val audioBytes = lowOpt.audioUrl?.let { probeContentLength(it, userAgent) } ?: 0L
            val totalBytes = videoBytes + audioBytes
            if (totalBytes <= 0L) return fallback
            val totalKbps = ((totalBytes * 8L) / durationSec / 1000L).toInt()
            if (totalKbps <= 0) return fallback
            val audioKbps = (totalKbps * 0.2f).toInt().coerceIn(32, 64)
            val videoKbps = (totalKbps - audioKbps).coerceAtLeast(MIN_ECO_VIDEO_KBPS)
            DebugLogStore.d(
                TAG,
                "Target Sedang Hemat adaptif: video ${videoKbps}k + audio ${audioKbps}k " +
                    "(estimasi Rendah ${totalBytes}b / ${durationSec}s ≈ ${totalKbps}kbps)"
            )
            return EcoTarget(videoKbps, audioKbps)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return fallback
        }
    }

    /** Total ukuran stream via request Range 0-0 (Content-Range), null bila gagal. */
    private fun probeContentLength(url: String, userAgent: String): Long? {
        if (!url.startsWith("http")) return null
        val req = Request.Builder().url(url).get()
            .header("User-Agent", userAgent)
            .header("Referer", "https://www.youtube.com/")
            .header("Origin", "https://www.youtube.com")
            .header("Range", "bytes=0-0")
            .build()
        return try {
            FastHttpClient.client.newCall(req).execute().use { resp ->
                val totalFromRange = resp.header("Content-Range")
                    ?.substringAfterLast('/')
                    ?.trim()
                    ?.toLongOrNull()
                totalFromRange ?: resp.header("Content-Length")?.toLongOrNull()
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Menyelesaikan file MP4 sumber (hasil muxing/download) menjadi file final:
     * bila preset meminta transcode (Sedang Hemat), file di-encode ulang ke
     * tinggi/bitrate target lewat [EcoTranscoder]. Bila encoder gagal di
     * perangkat ini, file sumber 480p tetap disimpan. Tidak ada pengunduhan
     * ulang dengan preset Rendah.
     */
    private suspend fun finalizeMp4Download(
        context: Context,
        sourceFile: File,
        outFile: File,
        targetVideoBitrateKbps: Int,
        targetAudioBitrateKbps: Int,
        transcodeHeight: Int,
        userAgent: String,
        onProgress: (progress: Float, etaInSeconds: Long, stage: String) -> Unit
    ): File? {
        if (transcodeHeight > 0 && targetVideoBitrateKbps > 0) {
            onProgress(92f, 0L, "Memampatkan ke ${transcodeHeight}p (ukuran setara Rendah)...")
            // EcoTranscoder dapat mencoba HEVC lalu H.264, atau mengulang
            // encode dengan bitrate koreksi. Percobaan baru mengirim progress
            // dari 0 lagi, tetapi progress UI tidak boleh mundur dari angka
            // yang sudah dilihat pengguna.
            var highestProgress = 92f
            val ok = try {
                EcoTranscoder.transcode(
                    context = context,
                    input = sourceFile,
                    output = outFile,
                    targetHeight = transcodeHeight,
                    videoBitrateKbps = targetVideoBitrateKbps,
                    audioBitrateKbps = targetAudioBitrateKbps
                ) { pct ->
                    highestProgress = maxOf(highestProgress, 92f + pct * 7f)
                    onProgress(
                        highestProgress, 0L,
                        "Memampatkan ke ${transcodeHeight}p... (${(((highestProgress - 92f) / 7f) * 100f).toInt().coerceIn(0, 100)}%)"
                    )
                }
            } catch (e: CancellationException) {
                // Output transcode yang parsial memakai nama file final (.mp4,
                // bukan .part) sehingga tidak akan terhapus oleh
                // cleanupPartialFiles — buang sekarang agar tidak tertinggal yatim.
                if (outFile.exists()) outFile.delete()
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Transcode Sedang Hemat gagal: ${e.message}", e)
                false
            }
            if (ok && outFile.exists() && outFile.length() > 0L) {
                sourceFile.delete()
                return outFile
            }
            // Pertahankan file sumber agar unduhan tidak gagal total. Jangan
            // unduh ulang format Rendah: itu membuat mode Sedang Hemat terasa
            // gagal dan mengganti hasil pengguna secara diam-diam.
            Log.w(TAG, "Transcode Sedang Hemat gagal untuk ${sourceFile.name}, menyimpan file sumber apa adanya.")
            DebugLogStore.d(TAG, "Transcode Sedang Hemat gagal, fallback ke file sumber ${sourceFile.name}")
            if (outFile.exists()) outFile.delete()
        }
        if (outFile.exists()) outFile.delete()
        val moved = sourceFile.renameTo(outFile) || try {
            sourceFile.copyTo(outFile, overwrite = true)
            true
        } catch (_: Exception) {
            false
        }
        sourceFile.delete()
        return if (moved && outFile.exists() && outFile.length() > 0L) outFile else null
    }

    private suspend fun downloadLowFallback(
        option: StreamQualityOption?,
        userAgent: String,
        outFile: File
    ): Boolean {
        option ?: return false
        val videoUrl = option.videoUrl
        if (!videoUrl.startsWith("http") || videoUrl.contains(".m3u8", true) || videoUrl.contains(".mpd", true)) {
            return false
        }
        val videoTemp = File(outFile.parentFile, "${outFile.name}.low-video.part")
        val audioTemp = File(outFile.parentFile, "${outFile.name}.low-audio.part")
        return try {
            val videoOk = downloadBoundedToFile(videoUrl, userAgent, videoTemp) {}
            if (!videoOk) return false
            val audioUrl = option.audioUrl
            if (audioUrl.isNullOrBlank()) {
                videoTemp.renameTo(outFile)
            } else {
                val audioOk = downloadBoundedToFile(audioUrl, userAgent, audioTemp) {}
                if (!audioOk) return false
                val muxed = muxDownloadedStreams(videoTemp, audioTemp, outFile) { }
                muxed
            }
        } finally {
            // Pertahankan .part yang belum selesai agar percobaan berikutnya
            // dapat melanjutkan dari byte terakhir. File temporary dibersihkan
            // setelah output final berhasil dibuat.
            if (outFile.exists() && outFile.length() > 0L) {
                videoTemp.delete()
                audioTemp.delete()
            }
        }
    }

    private fun sanitizeFileTitle(raw: String): String {
        val cleaned = raw.replace(Regex("""[\\/:*?"<>|\r\n\t]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        return cleaned.take(80).ifBlank { "video" }
    }

    /**
     * Mengunduh URL googlevideo menggunakan range terbatas per chunk (4 MB) via
     * FastHttpClient (HTTP/1.1 + IPv4-first) agar bebas 403 open-range.
     */
    private suspend fun downloadBoundedToFile(
        url: String,
        userAgent: String,
        dest: File,
        onPercent: (Float) -> Unit
    ): Boolean {
        val reqFirst = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", userAgent)
            .header("Referer", "https://www.youtube.com/")
            .header("Origin", "https://www.youtube.com")
            .header("Range", "bytes=0-${DOWNLOAD_CHUNK_BYTES - 1}")
            .build()

        var totalBytes = -1L
        var downloaded = dest.length().coerceAtLeast(0L)
        var lastReportAt = 0L

        FileOutputStream(dest, downloaded > 0L).use { out ->
            val firstEnd = downloaded + DOWNLOAD_CHUNK_BYTES - 1
            val firstRequest = reqFirst.newBuilder()
                .header("Range", "bytes=$downloaded-$firstEnd")
                .build()
            FastHttpClient.client.newCall(firstRequest).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 206) {
                    Log.w(TAG, "Fast download chunk awal HTTP ${resp.code}")
                    return false
                }
                val contentRange = resp.header("Content-Range")
                if (!contentRange.isNullOrBlank() && contentRange.contains("/")) {
                    totalBytes = contentRange.substringAfter("/").trim().toLongOrNull() ?: -1L
                }
                if (totalBytes <= 0L) {
                    val cl = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    if (resp.code == 200 && cl > 0L) totalBytes = if (downloaded > 0L) downloaded + cl else cl
                }
                if (downloaded > 0L && resp.code == 200) return false
                val body = resp.body ?: return false
                val buffer = ByteArray(64 * 1024)
                body.byteStream().use { input ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        out.write(buffer, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (totalBytes > 0L && now - lastReportAt > 150L) {
                            lastReportAt = now
                            onPercent((downloaded * 100f / totalBytes).coerceIn(0f, 100f))
                        }
                    }
                }
            }

            while (totalBytes > 0L && downloaded < totalBytes) {
                coroutineContext.ensureActive()
                val end = minOf(downloaded + DOWNLOAD_CHUNK_BYTES - 1, totalBytes - 1)
                val req = Request.Builder()
                    .url(url)
                    .get()
                    .header("User-Agent", userAgent)
                    .header("Referer", "https://www.youtube.com/")
                    .header("Origin", "https://www.youtube.com")
                    .header("Range", "bytes=$downloaded-$end")
                    .build()
                var retries = 0
                var chunkDone = false
                while (!chunkDone && retries < 3) {
                    coroutineContext.ensureActive()
                    try {
                        val before = downloaded
                        FastHttpClient.client.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful && resp.code != 206) {
                                Log.w(TAG, "Fast download chunk HTTP ${resp.code} pada offset $downloaded")
                                return false
                            }
                            val body = resp.body ?: return false
                            val buffer = ByteArray(64 * 1024)
                            body.byteStream().use { input ->
                                while (true) {
                                    coroutineContext.ensureActive()
                                    val read = input.read(buffer)
                                    if (read == -1) break
                                    out.write(buffer, 0, read)
                                    downloaded += read
                                    val now = System.currentTimeMillis()
                                    if (now - lastReportAt > 150L) {
                                        lastReportAt = now
                                        onPercent((downloaded * 100f / totalBytes).coerceIn(0f, 100f))
                                    }
                                }
                            }
                        }
                        if (downloaded > before) {
                            chunkDone = true
                        } else {
                            retries++
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        retries++
                        if (retries >= 3) {
                            Log.w(TAG, "Fast download chunk gagal setelah 3 percobaan: ${e.message}")
                            return false
                        }
                    }
                }
                if (!chunkDone) return false
            }
            out.flush()
        }
        onPercent(100f)
        return downloaded > 0L
    }

    /**
     * Menggabungkan file video+audio hasil unduhan secara native tanpa
     * subprocess FFmpeg. Default MP4 (AVC/HEVC + AAC); untuk jalur VP9
     * langsung memakai muxer WebM dengan checker VP9/Opus.
     */
    private fun muxDownloadedStreams(
        videoFile: File,
        audioFile: File,
        outputFile: File,
        muxFormat: Int = MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
        videoMimeChecker: (String) -> Boolean = { mime ->
            mime.contains("avc", ignoreCase = true) ||
                mime.contains("mp4v", ignoreCase = true) ||
                mime.contains("hevc", ignoreCase = true)
        },
        audioMimeChecker: (String) -> Boolean = { it.contains("mp4a", ignoreCase = true) },
        onProgress: (fraction: Float) -> Unit = {}
    ): Boolean {
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        return try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            audioExtractor.setDataSource(audioFile.absolutePath)

            var videoTrackIndex = -1
            var videoFormat: MediaFormat? = null
            for (i in 0 until videoExtractor.trackCount) {
                val fmt = videoExtractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) {
                    if (!videoMimeChecker(mime)) {
                        Log.d(TAG, "Codec video $mime tidak didukung muxer format $muxFormat")
                        return false
                    }
                    videoTrackIndex = i
                    videoFormat = fmt
                    break
                }
            }

            var audioTrackIndex = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until audioExtractor.trackCount) {
                val fmt = audioExtractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    if (!audioMimeChecker(mime)) {
                        Log.d(TAG, "Codec audio $mime tidak didukung muxer format $muxFormat")
                        return false
                    }
                    audioTrackIndex = i
                    audioFormat = fmt
                    break
                }
            }

            if (videoTrackIndex < 0 || videoFormat == null || audioTrackIndex < 0 || audioFormat == null) {
                return false
            }

            muxer = MediaMuxer(outputFile.absolutePath, muxFormat)
            val muxVideoTrack = muxer.addTrack(videoFormat)
            val muxAudioTrack = muxer.addTrack(audioFormat)
            muxer.start()

            val buffer = ByteBuffer.allocate(2 * 1024 * 1024)
            val bufferInfo = MediaCodec.BufferInfo()

            // Progres muxing berdasarkan byte yang sudah disalin; hanya
            // dilaporkan saat persen bulat berubah agar tidak membanjiri
            // update DB Room/notifikasi dari loop penyalinan sample.
            val totalBytes = videoFile.length() + audioFile.length()
            var copiedBytes = 0L
            var lastReportedPct = -1
            fun reportMuxProgress() {
                if (totalBytes <= 0L) return
                val fraction = (copiedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                val pctInt = (fraction * 100f).toInt()
                if (pctInt != lastReportedPct) {
                    lastReportedPct = pctInt
                    onProgress(fraction)
                }
            }

            videoExtractor.selectTrack(videoTrackIndex)
            while (true) {
                bufferInfo.offset = 0
                bufferInfo.size = videoExtractor.readSampleData(buffer, 0)
                if (bufferInfo.size < 0) break
                val sampleSize = bufferInfo.size
                bufferInfo.presentationTimeUs = videoExtractor.sampleTime
                bufferInfo.flags = videoExtractor.sampleFlags
                muxer.writeSampleData(muxVideoTrack, buffer, bufferInfo)
                copiedBytes += sampleSize.toLong()
                reportMuxProgress()
                videoExtractor.advance()
            }

            audioExtractor.selectTrack(audioTrackIndex)
            while (true) {
                bufferInfo.offset = 0
                bufferInfo.size = audioExtractor.readSampleData(buffer, 0)
                if (bufferInfo.size < 0) break
                val sampleSize = bufferInfo.size
                bufferInfo.presentationTimeUs = audioExtractor.sampleTime
                bufferInfo.flags = audioExtractor.sampleFlags
                muxer.writeSampleData(muxAudioTrack, buffer, bufferInfo)
                copiedBytes += sampleSize.toLong()
                reportMuxProgress()
                audioExtractor.advance()
            }

            onProgress(1f)
            true
        } catch (e: Throwable) {
            Log.w(TAG, "MediaMuxer gagal: ${e.message}")
            false
        } finally {
            try {
                muxer?.stop()
            } catch (_: Throwable) {
            }
            try {
                muxer?.release()
            } catch (_: Throwable) {
            }
            try {
                videoExtractor.release()
            } catch (_: Throwable) {
            }
            try {
                audioExtractor.release()
            } catch (_: Throwable) {
            }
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
    ): Result<File> = Result.failure(Exception("yt-dlp tidak dibundel; gunakan downloadVideoFast."))
}
