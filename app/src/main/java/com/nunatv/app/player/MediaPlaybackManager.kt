package com.nunatv.app.player

import android.content.Context
import android.content.Intent
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import coil.imageLoader
import coil.request.ImageRequest
import com.nunatv.app.data.local.DownloadStatus
import com.nunatv.app.data.local.DownloadedVideoEntity
import com.nunatv.app.data.local.isShortVideo
import com.nunatv.app.data.preferences.AppPreferences
import com.nunatv.app.data.preferences.AudioBoostLevel
import com.nunatv.app.data.preferences.PlaybackPositionStore
import com.nunatv.app.data.repository.VideoRepository
import com.nunatv.app.data.repository.YoutubeSearchItem
import com.nunatv.app.data.repository.YoutubeSearchRepository
import com.nunatv.app.downloader.FastHttpClient
import com.nunatv.app.downloader.StreamQualityOption
import com.nunatv.app.downloader.YoutubeDlManager
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs

data class MediaPlaybackState(
    val currentVideo: DownloadedVideoEntity? = null,
    val playlist: List<DownloadedVideoEntity> = emptyList(),
    val isRemoteStream: Boolean = false,
    val isLiveStream: Boolean = false,
    val isShortStream: Boolean = false,
    val isLoadingStream: Boolean = false,
    val streamLoadStage: String? = null,
    val isBuffering: Boolean = false,
    val streamLoadError: String? = null,
    val isPlaying: Boolean = false,
    val currentPositionMs: Long = 0L,
    val bufferedPositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val activeAudioStreamUrl: String? = null,
    val activeStreamQuality: StreamQualityOption? = null,
    val streamQualityOptions: List<StreamQualityOption> = emptyList(),
    val activeChannelId: String = "",
    val audioBoostLevel: AudioBoostLevel = AudioBoostLevel.OFF,
    val isAutoplayEnabled: Boolean = true,
    val isMinimizedInApp: Boolean = false,
    val videoWidth: Int = 16,
    val videoHeight: Int = 9
)

@OptIn(UnstableApi::class)
object MediaPlaybackManager {

    private const val TAG = "MediaPlaybackManager"
    private val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var appContext: Context? = null
    private var exoPlayer: ExoPlayer? = null
    private var streamCache: SimpleCache? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var resolveJob: Job? = null
    private var relatedFetchJob: Job? = null
    private var prefetchJob: Job? = null
    private var qualityEnrichJob: Job? = null
    private var positionLoopJob: Job? = null

    private var preferredHeightForResolve: Int = 720
    private var resolutionLabelForResolve: String = "720p (HD)"
    private var isBackgroundAllowed: Boolean = false
    private var isAppForeground: Boolean = true
    private var completedLocalVideosProvider: () -> Map<String, DownloadedVideoEntity> = { emptyMap() }
    private var channelIdCache = mutableMapOf<String, String>()
    private var upNextQueue = listOf<DownloadedVideoEntity>()
    private var lastRetryAction: (() -> Unit)? = null
    private var activeStreamUserAgent: String? = null
    private var ytDlpRecoveryAttemptedVideoId: String? = null
    private var ytDlpRecoveryLastAttemptAtMs: Long = 0L

    private val _state = MutableStateFlow(MediaPlaybackState())
    val state: StateFlow<MediaPlaybackState> = _state.asStateFlow()

    // URL googlevideo hasil ekstraksi Innertube (client ANDROID/IOS) menolak request
    // tanpa Range maupun range terbuka ("bytes=N-") dengan HTTP 403; hanya range
    // terbatas yang diterima. Karena itu request stream TIDAK boleh mengandalkan
    // header Range default di DefaultHttpDataSource: Media3 menimpa header default
    // dengan range terbuka buatannya pada open berikutnya, dan respons awal yang
    // selalu dipotong 1MB membuat loader gagal di tengah pemutaran. Pengbatasan
    // range sekarang dilakukan per-open oleh BoundedRangeHttpDataSource.
    private val httpDataSourceFactory by lazy {
        DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setUserAgent("Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36")
    }

    fun configureEnvironment(
        context: Context,
        backgroundAllowed: Boolean,
        boostLevel: AudioBoostLevel,
        preferredHeight: Int,
        resolutionLabel: String,
        completedLocalProvider: () -> Map<String, DownloadedVideoEntity>
    ) {
        val appCtx = context.applicationContext
        appContext = appCtx
        isBackgroundAllowed = backgroundAllowed
        preferredHeightForResolve = preferredHeight
        resolutionLabelForResolve = resolutionLabel
        completedLocalVideosProvider = completedLocalProvider

        if (_state.value.audioBoostLevel != boostLevel) {
            _state.value = _state.value.copy(audioBoostLevel = boostLevel)
            applyAudioBoost(boostLevel)
        }

        if (_state.value.currentVideo != null) {
            syncBackgroundService(appCtx)
        }
    }

    fun setAppInForeground(inForeground: Boolean) {
        isAppForeground = inForeground
    }

    fun ensurePlayer(context: Context): ExoPlayer {
        val appCtx = context.applicationContext
        appContext = appCtx
        exoPlayer?.let { return it }

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                8_000,  // minBufferMs
                20_000, // maxBufferMs (hemat RAM & cepat)
                400,    // bufferForPlaybackMs (mulai putar instan di TV/Proyektor)
                1_000   // bufferForPlaybackAfterRebufferMs
            )
            .build()

        val dataSourceFactory = DefaultDataSource.Factory(appCtx, httpDataSourceFactory)
        val created = ExoPlayer.Builder(appCtx)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, true)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        created.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                setupLoudnessEnhancer(audioSessionId)
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                _state.update { it.copy(isPlaying = playing) }
                if (playing) {
                    startPositionLoop()
                } else {
                    saveCurrentPlaybackPosition()
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    _state.update {
                        it.copy(
                            videoWidth = videoSize.width,
                            videoHeight = videoSize.height,
                            isShortStream = it.isShortStream || videoSize.height > videoSize.width
                        )
                    }
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                val player = exoPlayer ?: return
                val safeBuffered = player.bufferedPosition.takeIf { it != C.TIME_UNSET && it >= 0L } ?: 0L
                if (playbackState == Player.STATE_BUFFERING) {
                    _state.update {
                        it.copy(
                            isBuffering = true,
                            bufferedPositionMs = safeBuffered
                        )
                    }
                } else if (playbackState == Player.STATE_READY) {
                    val safeDuration = player.duration.takeIf { it != C.TIME_UNSET && it >= 0L } ?: 0L
                    _state.update {
                        it.copy(
                            durationMs = safeDuration,
                            bufferedPositionMs = safeBuffered,
                            isBuffering = false,
                            isLoadingStream = false,
                            streamLoadStage = null,
                            isLiveStream = it.isLiveStream || player.isCurrentMediaItemLive,
                            streamLoadError = null
                        )
                    }
                    if (player.audioSessionId != C.AUDIO_SESSION_ID_UNSET && player.audioSessionId > 0) {
                        setupLoudnessEnhancer(player.audioSessionId)
                    }
                } else if (playbackState == Player.STATE_ENDED) {
                    _state.update { it.copy(isBuffering = false) }
                    val snapshot = _state.value
                    val ctx = appContext
                    val endedId = snapshot.currentVideo?.videoId
                    if (ctx != null && !endedId.isNullOrBlank()) {
                        PlaybackPositionStore.clearPosition(ctx, endedId)
                    }
                    val handleDirectlyInBackground = snapshot.isMinimizedInApp || !isAppForeground
                    if (handleDirectlyInBackground &&
                        !snapshot.isLiveStream &&
                        snapshot.isAutoplayEnabled &&
                        hasNextVideo()
                    ) {
                        skipNext()
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.e(TAG, "ExoPlayer error: ${error.message}", error)
                val snap = _state.value
                val httpCode = generateSequence<Throwable>(error) { it.cause }
                    .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                    .firstOrNull()?.responseCode
                Log.e(TAG, "Stream gagal: code=${error.errorCodeName}, http=$httpCode, cause=${error.cause?.javaClass?.simpleName}: ${error.cause?.message}, kualitas=${snap.activeStreamQuality?.label}, adaptive=${snap.activeAudioStreamUrl != null}, posisi=${exoPlayer?.currentPosition ?: 0L}/${snap.durationMs}ms")
                // URL googlevideo bisa kedaluwarsa/ditolak; buang cache agar Coba Lagi
                // tidak mengulang URL yang sama.
                snap.currentVideo?.originalUrl?.takeIf { it.isNotBlank() }?.let { failedUrl ->
                    YoutubeDlManager.invalidateStreamCache(failedUrl, preferredHeightForResolve)
                }
                val muxedFallback = if (
                    snap.activeStreamQuality?.audioUrl != null
                ) {
                    snap.streamQualityOptions.firstOrNull { it.audioUrl == null }
                } else {
                    null
                }
                if (muxedFallback != null) {
                    Log.w(TAG, "Stream adaptif gagal, otomatis beralih ke muxed ${muxedFallback.label}")
                    val resumePos = exoPlayer?.currentPosition?.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
                    _state.update { current ->
                        current.copy(
                            currentVideo = current.currentVideo?.copy(
                                localFilePath = muxedFallback.videoUrl,
                                resolution = muxedFallback.label
                            ) ?: current.currentVideo,
                            activeStreamQuality = muxedFallback,
                            activeAudioStreamUrl = null,
                            isLoadingStream = false,
                            isBuffering = true,
                            streamLoadError = null
                        )
                    }
                    prepareAndPlayStream(muxedFallback.videoUrl, null, seekMs = resumePos, userAgent = activeStreamUserAgent)
                    return
                }
                val failedVideo = snap.currentVideo
                // Recovery hanya sekali per video, kecuali sudah lewat jeda 2 menit:
                // URL googlevideo yang mati di tengah film panjang (kuota/token
                // kedaluwarsa) harus bisa di-resolve ulang dan diputar dari posisi
                // terakhir, tanpa loop resolve terus-menerus saat error beruntun.
                val recoveryCoolingDown = failedVideo != null &&
                    ytDlpRecoveryAttemptedVideoId == failedVideo.videoId &&
                    SystemClock.elapsedRealtime() - ytDlpRecoveryLastAttemptAtMs < 120_000L
                if (snap.isRemoteStream &&
                    failedVideo != null &&
                    !recoveryCoolingDown
                ) {
                    ytDlpRecoveryAttemptedVideoId = failedVideo.videoId
                    ytDlpRecoveryLastAttemptAtMs = SystemClock.elapsedRealtime()
                    val resumePos = exoPlayer?.currentPosition?.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
                    _state.update {
                        it.copy(
                            isLoadingStream = true,
                            streamLoadStage = "Memuat ulang stream…",
                            isBuffering = false,
                            streamLoadError = null
                        )
                    }
                    resolveJob?.cancel()
                    resolveJob = managerScope.launch {
                        val recovered = YoutubeDlManager.resolveViaYtDlpOnly(
                            context = appContext ?: return@launch,
                            videoUrl = failedVideo.originalUrl,
                            preferredHeight = preferredHeightForResolve
                        )
                        if (_state.value.currentVideo?.videoId != failedVideo.videoId) return@launch
                        if (recovered == null) {
                            _state.update {
                                it.copy(
                                    isLoadingStream = false,
                                    streamLoadStage = null,
                                    streamLoadError = "Gagal memutar stream. Ketuk Coba Lagi untuk mencoba ulang."
                                )
                            }
                            return@launch
                        }
                        activeStreamUserAgent = recovered.userAgent
                        _state.update { current ->
                            val updatedVideo = current.currentVideo?.copy(
                                localFilePath = recovered.streamUrl,
                                resolution = recovered.activeQuality.label
                            ) ?: return@update current
                            current.copy(
                                currentVideo = updatedVideo,
                                activeAudioStreamUrl = recovered.audioStreamUrl,
                                activeStreamQuality = recovered.activeQuality,
                                streamQualityOptions = recovered.qualityOptions,
                                isLiveStream = recovered.isLive,
                                isLoadingStream = false,
                                streamLoadStage = null,
                                streamLoadError = null
                            )
                        }
                        prepareAndPlayStream(
                            recovered.streamUrl,
                            recovered.audioStreamUrl,
                            seekMs = resumePos,
                            userAgent = recovered.userAgent
                        )
                    }
                    return
                }
                _state.update {
                    it.copy(
                        isPlaying = false,
                        isLoadingStream = false,
                        streamLoadStage = null,
                        streamLoadError = "Pemutaran terganggu (${error.errorCodeName}" +
                            (httpCode?.let { code -> ", HTTP $code" } ?: "") +
                            "). Ketuk Coba Lagi."
                    )
                }
            }
        })

        exoPlayer = created
        return created
    }

    private var lastPositionPersistAtMs: Long = 0L
    private var lastPositionPersistVideoId: String? = null

    private fun saveCurrentPlaybackPosition() {
        val ctx = appContext ?: return
        val player = exoPlayer ?: return
        val snapshot = _state.value
        val video = snapshot.currentVideo ?: return
        if (snapshot.isLiveStream || snapshot.isShortStream) return
        val pos = player.currentPosition.takeIf { it != C.TIME_UNSET && it >= 0L } ?: return
        val dur = player.duration.takeIf { it != C.TIME_UNSET && it >= 0L } ?: 0L
        PlaybackPositionStore.savePositionMs(ctx, video.videoId, pos, dur)
        lastPositionPersistVideoId = video.videoId
        lastPositionPersistAtMs = pos
    }

    private fun startPositionLoop() {
        positionLoopJob?.cancel()
        positionLoopJob = managerScope.launch {
            while (true) {
                val player = exoPlayer ?: break
                if (!player.isPlaying) break
                val safeDuration = player.duration.takeIf { it != C.TIME_UNSET && it >= 0L } ?: 0L
                val safePosition = player.currentPosition.takeIf { it != C.TIME_UNSET && it >= 0L } ?: 0L
                val safeBuffered = player.bufferedPosition.takeIf { it != C.TIME_UNSET && it >= 0L } ?: 0L
                _state.update {
                    it.copy(
                        currentPositionMs = safePosition,
                        bufferedPositionMs = safeBuffered,
                        durationMs = safeDuration,
                        isBuffering = player.playbackState == Player.STATE_BUFFERING
                    )
                }
                val snapshot = _state.value
                val currentId = snapshot.currentVideo?.videoId
                val ctx = appContext
                if (ctx != null &&
                    !currentId.isNullOrBlank() &&
                    !snapshot.isLiveStream &&
                    !snapshot.isShortStream &&
                    (currentId != lastPositionPersistVideoId || kotlin.math.abs(safePosition - lastPositionPersistAtMs) >= 5_000L)
                ) {
                    PlaybackPositionStore.savePositionMs(ctx, currentId, safePosition, safeDuration)
                    lastPositionPersistVideoId = currentId
                    lastPositionPersistAtMs = safePosition
                }
                delay(500)
            }
        }
    }

    private fun setupLoudnessEnhancer(sessionId: Int) {
        try {
            loudnessEnhancer?.release()
        } catch (_: Throwable) {
        }
        loudnessEnhancer = if (sessionId != C.AUDIO_SESSION_ID_UNSET && sessionId > 0) {
            try {
                LoudnessEnhancer(sessionId)
            } catch (_: Throwable) {
                null
            }
        } else {
            null
        }
        applyAudioBoost(_state.value.audioBoostLevel)
    }

    private fun applyAudioBoost(level: AudioBoostLevel) {
        val enhancer = loudnessEnhancer ?: return
        try {
            if (level.targetGainMb > 0) {
                enhancer.setTargetGain(level.targetGainMb)
                enhancer.enabled = true
            } else {
                enhancer.setTargetGain(0)
                enhancer.enabled = false
            }
        } catch (_: Throwable) {
        }
    }

    fun openLocalVideo(
        context: Context,
        video: DownloadedVideoEntity,
        allLocalVideos: List<DownloadedVideoEntity>,
        minimized: Boolean = false
    ) {
        val appCtx = context.applicationContext
        saveCurrentPlaybackPosition()
        resolveJob?.cancel()
        relatedFetchJob?.cancel()
        prefetchJob?.cancel()
        qualityEnrichJob?.cancel()
        activeStreamUserAgent = null
        val player = ensurePlayer(appCtx)

        val channelId = channelIdCache[video.videoId].orEmpty()
        val resumeMs = PlaybackPositionStore.getPositionMs(appCtx, video.videoId)
        lastRetryAction = { openLocalVideo(appCtx, video, allLocalVideos, minimized) }

        _state.update {
            it.copy(
                currentVideo = video,
                playlist = allLocalVideos.ifEmpty { listOf(video) },
                isRemoteStream = false,
                isLiveStream = false,
                isShortStream = false,
                isLoadingStream = false,
                streamLoadStage = null,
                isBuffering = false,
                streamLoadError = null,
                activeAudioStreamUrl = null,
                activeStreamQuality = null,
                streamQualityOptions = emptyList(),
                activeChannelId = channelId,
                isMinimizedInApp = minimized,
                currentPositionMs = resumeMs,
                bufferedPositionMs = 0L,
                durationMs = 0L
            )
        }

        val localFile = File(video.localFilePath)
        if (!localFile.exists()) {
            _state.update {
                it.copy(
                    isPlaying = false,
                    isLoadingStream = false,
                    streamLoadStage = null,
                    streamLoadError = "File video tidak ditemukan di penyimpanan."
                )
            }
            return
        }

        try {
            val mediaBuilder = MediaItem.Builder().setUri(Uri.fromFile(localFile))
            val subtitleFile = video.subtitlePath.takeIf { it.isNotBlank() }?.let(::File)
            if (subtitleFile?.exists() == true) {
                mediaBuilder.setSubtitleConfigurations(
                    listOf(
                        MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(subtitleFile))
                            .setMimeType(MimeTypes.TEXT_VTT)
                            .setLanguage("id")
                            .setLabel("Subtitle")
                            .build()
                    )
                )
            }
            player.setMediaItem(mediaBuilder.build())
            if (resumeMs > 0L) {
                player.seekTo(resumeMs)
            }
            player.prepare()
            player.playWhenReady = true
        } catch (t: Throwable) {
            // Kegagalan memutar file lokal harus menjadi layar error player,
            // bukan membuat aplikasi keluar saat kartu video diklik.
            Log.e(TAG, "Gagal menyiapkan video lokal ${localFile.path}: ${t.message}", t)
            _state.update {
                it.copy(
                    isPlaying = false,
                    isLoadingStream = false,
                    streamLoadStage = null,
                    streamLoadError = "Gagal memutar video (${t.javaClass.simpleName}). Ketuk Coba Lagi."
                )
            }
            return
        }
        syncBackgroundService(appCtx)
        preloadNotificationBitmap(appCtx, video.thumbnailUrl)
    }

    fun openYoutubeStream(
        context: Context,
        item: YoutubeSearchItem,
        currentList: List<YoutubeSearchItem>,
        minimized: Boolean = false
    ) {
        val appCtx = context.applicationContext
        val localMatch = completedLocalVideosProvider()[item.videoId]
        if (localMatch != null) {
            val localList = completedLocalVideosProvider().values.toList()
            recordYoutubeWatchedAsync(appCtx, item)
            openLocalVideo(appCtx, localMatch, localList, minimized = minimized)
            return
        }

        saveCurrentPlaybackPosition()
        resolveJob?.cancel()
        relatedFetchJob?.cancel()
        prefetchJob?.cancel()
        qualityEnrichJob?.cancel()
        activeStreamUserAgent = null
        val player = ensurePlayer(appCtx)
        player.pause()
        player.clearMediaItems()

        if (item.channelId.isNotBlank()) {
            channelIdCache[item.videoId] = item.channelId
        }
        currentList.forEach { listItem ->
            if (listItem.channelId.isNotBlank()) {
                channelIdCache[listItem.videoId] = listItem.channelId
            }
        }

        val initialEntity = item.toRemoteEntity(resolutionLabel = resolutionLabelForResolve)
        val tailFromList = currentList
            .filter { it.videoId != item.videoId }
            .map { it.toRemoteEntity(resolutionLabel = resolutionLabelForResolve) }
        val combinedPlaylist = listOf(initialEntity) + (upNextQueue + tailFromList)
            .distinctBy { it.videoId }
            .filter { it.videoId != initialEntity.videoId }

        lastRetryAction = { openYoutubeStream(appCtx, item, currentList, minimized) }

        _state.update {
            it.copy(
                currentVideo = initialEntity,
                playlist = combinedPlaylist,
                isRemoteStream = true,
                isLiveStream = item.durationText.equals("LIVE", ignoreCase = true),
                isShortStream = item.isShort,
                isLoadingStream = true,
                streamLoadStage = "Menghubungi YouTube…",
                isBuffering = false,
                streamLoadError = null,
                isPlaying = false,
                currentPositionMs = 0L,
                bufferedPositionMs = 0L,
                durationMs = 0L,
                activeAudioStreamUrl = null,
                activeStreamQuality = null,
                streamQualityOptions = emptyList(),
                activeChannelId = item.channelId.ifBlank { channelIdCache[item.videoId].orEmpty() },
                isMinimizedInApp = minimized
            )
        }
        syncBackgroundService(appCtx)
        preloadNotificationBitmap(appCtx, item.thumbnailUrl)

        // Ambil video terkait di background agar antrean Autoplay langsung siap
        relatedFetchJob = managerScope.launch {
            val hideShorts = try {
                AppPreferences(appCtx).hideShortsEnabled.first()
            } catch (_: Exception) {
                false
            }
            var related = YoutubeSearchRepository.fetchRelatedVideos(item.videoId)
            if (hideShorts) {
                related = related.filterNot { it.isShort }
            }
            if (related.isNotEmpty()) {
                related.forEach { rel ->
                    if (rel.channelId.isNotBlank()) {
                        channelIdCache[rel.videoId] = rel.channelId
                    }
                }
                val activeId = _state.value.currentVideo?.videoId
                if (activeId == item.videoId) {
                    val relatedEntities = related.map { it.toRemoteEntity(resolutionLabel = resolutionLabelForResolve) }
                    _state.update { cur ->
                        val active = cur.currentVideo ?: return@update cur
                        val mergedTail = (upNextQueue + relatedEntities + cur.playlist)
                            .distinctBy { it.videoId }
                            .filter { it.videoId != active.videoId }
                            .let { list ->
                                if (hideShorts) list.filterNot { it.isShortVideo } else list
                            }
                        cur.copy(playlist = listOf(active) + mergedTail)
                    }
                }
            }
        }

        // Resolve stream URL langsung di background tanpa menahan navigasi ke PlayerScreen
        resolveJob = managerScope.launch {
            val resolved = YoutubeDlManager.resolvePlayableVideo(
                context = appCtx,
                videoUrl = item.watchUrl,
                preferredHeight = preferredHeightForResolve,
                onStage = { stage ->
                    _state.update { cur ->
                        if (cur.currentVideo?.videoId == item.videoId) {
                            cur.copy(streamLoadStage = stage)
                        } else {
                            cur
                        }
                    }
                }
            )
            if (_state.value.currentVideo?.videoId != item.videoId) return@launch

            if (resolved == null) {
                val detail = YoutubeDlManager.lastResolveError?.takeIf { it.isNotBlank() }
                _state.update {
                    it.copy(
                        isLoadingStream = false,
                        streamLoadStage = null,
                        streamLoadError = if (detail != null) {
                            "Gagal memuat stream video ($detail). Periksa koneksi atau coba lagi."
                        } else {
                            "Gagal memuat stream video. Periksa koneksi atau coba lagi."
                        }
                    )
                }
                return@launch
            }

            val finalChannelId = item.channelId
                .ifBlank { resolved.channelId }
                .ifBlank { channelIdCache[item.videoId].orEmpty() }
            if (finalChannelId.isNotBlank()) {
                channelIdCache[item.videoId] = finalChannelId
            }

            val enrichedItem = item.copy(
                title = item.title.ifBlank { resolved.title },
                channel = item.channel.takeIf { it.isNotBlank() && it != "YouTube" } ?: resolved.channel,
                channelId = finalChannelId,
                durationText = item.durationText.ifBlank { resolved.durationText },
                thumbnailUrl = item.thumbnailUrl.ifBlank { resolved.thumbnailUrl }
            )
            recordYoutubeWatchedAsync(appCtx, enrichedItem)

            val updatedEntity = initialEntity.copy(
                title = enrichedItem.title,
                author = enrichedItem.channel,
                thumbnailUrl = enrichedItem.thumbnailUrl,
                localFilePath = resolved.streamUrl,
                resolution = resolved.activeQuality.label
            )

            _state.update { cur ->
                val tail = cur.playlist.filter { it.videoId != updatedEntity.videoId }
                cur.copy(
                    currentVideo = updatedEntity,
                    playlist = listOf(updatedEntity) + tail,
                    isLiveStream = resolved.isLive || item.durationText.equals("LIVE", ignoreCase = true),
                    isLoadingStream = false,
                    streamLoadStage = null,
                    streamLoadError = null,
                    activeAudioStreamUrl = resolved.audioStreamUrl,
                    activeStreamQuality = resolved.activeQuality,
                    streamQualityOptions = resolved.qualityOptions,
                    activeChannelId = finalChannelId
                )
            }

            activeStreamUserAgent = resolved.userAgent
            val resumeMs = if (resolved.isLive || item.isShort) {
                0L
            } else {
                PlaybackPositionStore.getPositionMs(appCtx, item.videoId)
            }
            prepareAndPlayStream(resolved.streamUrl, resolved.audioStreamUrl, seekMs = resumeMs, userAgent = resolved.userAgent)
            syncBackgroundService(appCtx)
            prefetchNextInBackground(appCtx)

            if (!resolved.isLive && resolved.qualityOptions.size < 4) {
                qualityEnrichJob = managerScope.launch {
                    // Tunda beberapa detik: resolve yt-dlp kedua di CPU TV akan
                    // merebut sumber daya dari buffering awal pemutaran.
                    delay(5_000L)
                    val full = YoutubeDlManager.resolveViaYtDlpOnly(
                        context = appCtx,
                        videoUrl = item.watchUrl,
                        preferredHeight = preferredHeightForResolve
                    ) ?: return@launch
                    if (_state.value.currentVideo?.videoId == item.videoId && full.qualityOptions.size > _state.value.streamQualityOptions.size) {
                        YoutubeDlManager.cacheResolvedVideo(item.watchUrl, preferredHeightForResolve, full)
                        _state.update { cur ->
                            if (cur.currentVideo?.videoId == item.videoId) {
                                cur.copy(streamQualityOptions = full.qualityOptions)
                            } else {
                                cur
                            }
                        }
                    }
                }
            }
        }
    }

    fun switchToPlaylistVideo(context: Context, targetVideo: DownloadedVideoEntity) {
        val appCtx = context.applicationContext
        upNextQueue = upNextQueue.filterNot { it.videoId == targetVideo.videoId }
        val localMatch = completedLocalVideosProvider()[targetVideo.videoId]
        val currentSnapshot = _state.value

        if (!currentSnapshot.isRemoteStream) {
            recordLocalPlayAsync(appCtx, targetVideo)
            openLocalVideo(appCtx, targetVideo, currentSnapshot.playlist, minimized = currentSnapshot.isMinimizedInApp)
            return
        }

        if (localMatch != null) {
            recordLocalPlayAsync(appCtx, localMatch)
            openLocalVideo(appCtx, localMatch, completedLocalVideosProvider().values.toList(), minimized = currentSnapshot.isMinimizedInApp)
            return
        }

        val item = YoutubeSearchItem(
            videoId = targetVideo.videoId,
            title = targetVideo.title,
            channel = targetVideo.author.ifBlank { "YouTube" },
            durationText = "",
            viewCountText = "",
            thumbnailUrl = targetVideo.thumbnailUrl,
            channelId = channelIdCache[targetVideo.videoId].orEmpty()
        )
        val remaining = currentSnapshot.playlist
            .filter { it.videoId != targetVideo.videoId }
            .map {
                YoutubeSearchItem(
                    videoId = it.videoId,
                    title = it.title,
                    channel = it.author.ifBlank { "YouTube" },
                    durationText = "",
                    viewCountText = "",
                    thumbnailUrl = it.thumbnailUrl,
                    channelId = channelIdCache[it.videoId].orEmpty()
                )
            }
        openYoutubeStream(appCtx, item, remaining, minimized = currentSnapshot.isMinimizedInApp)
    }

    fun retryLoadStream() {
        // Paksa resolve ulang; cache bisa berisi URL yang sudah kedaluwarsa atau 403.
        YoutubeDlManager.invalidateAllStreamCache()
        ytDlpRecoveryAttemptedVideoId = null
        lastRetryAction?.invoke()
    }

    fun selectStreamQuality(option: StreamQualityOption) {
        val cur = _state.value
        val playing = cur.currentVideo ?: return
        val player = exoPlayer ?: return
        val resumePosMs = player.currentPosition.coerceAtLeast(0L)

        _state.update {
            it.copy(
                activeAudioStreamUrl = option.audioUrl,
                activeStreamQuality = option,
                currentVideo = playing.copy(
                    localFilePath = option.videoUrl,
                    resolution = option.label
                )
            )
        }
        prepareAndPlayStream(option.videoUrl, option.audioUrl, seekMs = resumePosMs, userAgent = activeStreamUserAgent)
    }

    private fun buildHttpFactory(userAgent: String?): DefaultHttpDataSource.Factory {
        return if (userAgent.isNullOrBlank()) {
            httpDataSourceFactory
        } else {
            DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true)
                .setUserAgent(userAgent)
        }
    }

    private fun getOrCreateStreamCache(): SimpleCache? {
        streamCache?.let { return it }
        val ctx = appContext ?: return null
        return try {
            val cacheDir = File(ctx.cacheDir, "stream_cache")
            val evictor = LeastRecentlyUsedCacheEvictor(128L * 1024L * 1024L) // 128 MB LRU
            SimpleCache(cacheDir, evictor, StandaloneDatabaseProvider(ctx)).also {
                streamCache = it
            }
        } catch (t: Throwable) {
            Log.w(TAG, "SimpleCache tidak tersedia, lanjut tanpa disk cache: ${t.message}")
            null
        }
    }

    private fun createStreamMediaSource(
        streamUrl: String,
        userAgent: String?,
        cacheKey: String? = null
    ): MediaSource {
        val uri = Uri.parse(streamUrl)
        val lower = streamUrl.lowercase()
        val itemBuilder = MediaItem.Builder().setUri(uri)
        if (!cacheKey.isNullOrBlank()) {
            itemBuilder.setCustomCacheKey(cacheKey)
        }
        val item = itemBuilder.build()
        val factory = buildHttpFactory(userAgent)
        return when {
            lower.contains(".m3u8") || lower.contains("manifest/hls") -> {
                HlsMediaSource.Factory(factory).createMediaSource(item)
            }
            lower.contains(".mpd") || lower.contains("manifest/dash") -> {
                DashMediaSource.Factory(factory).createMediaSource(item)
            }
            else -> {
                // Gunakan OkHttp HTTP/1.1 IPv4-pinned (pool bersama dengan resolver) +
                // bounded range 1 MB per open agar bebas HTTP 403 open-range.
                val effectiveUa = userAgent?.takeIf { it.isNotBlank() }
                    ?: "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36"
                val upstreamFactory = DataSource.Factory {
                    OkHttpBoundedRangeDataSource(effectiveUa)
                }
                val cache = if (!cacheKey.isNullOrBlank()) getOrCreateStreamCache() else null
                val finalFactory = if (cache != null) {
                    CacheDataSource.Factory()
                        .setCache(cache)
                        .setUpstreamDataSourceFactory(upstreamFactory)
                        .setCacheKeyFactory { spec -> spec.key ?: spec.uri.toString() }
                        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                } else {
                    upstreamFactory
                }
                ProgressiveMediaSource.Factory(finalFactory).createMediaSource(item)
            }
        }
    }

    private fun prepareAndPlayStream(videoUrl: String, audioUrl: String?, seekMs: Long, userAgent: String? = null) {
        val player = exoPlayer ?: return
        try {
            val snap = _state.value
            val vidId = snap.currentVideo?.videoId?.takeIf { it.isNotBlank() }
            val qualityHeight = snap.activeStreamQuality?.height ?: 0
            val isCacheable = !snap.isLiveStream && vidId != null
            val videoCacheKey = if (isCacheable) "v_${vidId}_${qualityHeight}" else null
            val audioCacheKey = if (isCacheable) "a_${vidId}" else null

            if (!audioUrl.isNullOrBlank() && videoUrl.startsWith("http")) {
                val videoSource = createStreamMediaSource(videoUrl, userAgent, cacheKey = videoCacheKey)
                val audioSource = createStreamMediaSource(audioUrl, userAgent, cacheKey = audioCacheKey)
                player.setMediaSource(MergingMediaSource(videoSource, audioSource))
            } else if (videoUrl.startsWith("http")) {
                player.setMediaSource(createStreamMediaSource(videoUrl, userAgent, cacheKey = videoCacheKey))
            } else {
                player.setMediaItem(MediaItem.fromUri(Uri.parse(videoUrl)))
            }
            player.prepare()
            if (seekMs > 0L && !_state.value.isLiveStream) {
                player.seekTo(seekMs)
            }
            player.playWhenReady = true
        } catch (t: Throwable) {
            Log.e(TAG, "Gagal menyiapkan MediaSource untuk $videoUrl: ${t.message}", t)
            _state.update {
                it.copy(
                    isPlaying = false,
                    isLoadingStream = false,
                    streamLoadStage = null,
                    streamLoadError = "Format siaran gagal dimuat (${t.javaClass.simpleName}). Ketuk Coba Lagi."
                )
            }
        }
    }

    private fun prefetchNextInBackground(context: Context) {
        prefetchJob?.cancel()
        val next = getNextVideo() ?: return
        if (completedLocalVideosProvider().containsKey(next.videoId)) return
        if (next.originalUrl.isBlank()) return
        prefetchJob = managerScope.launch(Dispatchers.IO) {
            YoutubeDlManager.prefetchPlayableVideo(
                context = context,
                videoUrl = next.originalUrl,
                preferredHeight = preferredHeightForResolve
            )
        }
    }

    fun enqueueNext(item: YoutubeSearchItem) {
        if (item.channelId.isNotBlank()) {
            channelIdCache[item.videoId] = item.channelId
        }
        val entity = item.toRemoteEntity(resolutionLabel = resolutionLabelForResolve)
        upNextQueue = upNextQueue.filterNot { it.videoId == entity.videoId } + entity

        _state.update { cur ->
            val current = cur.currentVideo ?: return@update cur
            if (!cur.isRemoteStream) return@update cur
            val tail = (upNextQueue + cur.playlist)
                .distinctBy { it.videoId }
                .filter { it.videoId != current.videoId }
            cur.copy(playlist = listOf(current) + tail)
        }
    }

    fun togglePlayPause() {
        val player = exoPlayer ?: return
        if (player.isPlaying) player.pause() else player.play()
    }

    fun pausePlayback() {
        exoPlayer?.pause()
    }

    fun resumePlayback() {
        exoPlayer?.play()
    }

    fun seekTo(positionMs: Long) {
        val player = exoPlayer ?: return
        if (_state.value.isLiveStream && !player.isCurrentMediaItemSeekable) return
        val rawDuration = player.duration
        val maxMs = if (rawDuration != C.TIME_UNSET && rawDuration > 0L) rawDuration else 0L
        val clamped = if (maxMs > 0L) positionMs.coerceIn(0L, maxMs) else positionMs.coerceAtLeast(0L)
        player.seekTo(clamped)
        _state.update { it.copy(currentPositionMs = clamped) }
    }

    fun seekBy(deltaMs: Long) {
        val player = exoPlayer ?: return
        seekTo(player.currentPosition + deltaMs)
    }

    fun hasNextVideo(): Boolean {
        val s = _state.value
        return s.playlist.size > 1
    }

    fun getNextVideo(): DownloadedVideoEntity? {
        val s = _state.value
        val cur = s.currentVideo ?: return null
        if (s.playlist.size <= 1) return null
        val idx = s.playlist.indexOfFirst { it.videoId == cur.videoId }
        return if (idx >= 0) s.playlist[(idx + 1) % s.playlist.size] else s.playlist.firstOrNull { it.videoId != cur.videoId }
    }

    fun getPrevVideo(): DownloadedVideoEntity? {
        val s = _state.value
        val cur = s.currentVideo ?: return null
        if (s.playlist.size <= 1) return null
        val idx = s.playlist.indexOfFirst { it.videoId == cur.videoId }
        return if (idx >= 0) s.playlist[(idx - 1 + s.playlist.size) % s.playlist.size] else s.playlist.lastOrNull { it.videoId != cur.videoId }
    }

    fun skipNext() {
        val ctx = appContext ?: return
        val next = getNextVideo() ?: return
        switchToPlaylistVideo(ctx, next)
    }

    fun skipPrevious() {
        val ctx = appContext ?: return
        val prev = getPrevVideo() ?: return
        switchToPlaylistVideo(ctx, prev)
    }

    fun setAudioBoostLevel(level: AudioBoostLevel) {
        _state.update { it.copy(audioBoostLevel = level) }
        applyAudioBoost(level)
    }

    fun setAutoplayEnabled(enabled: Boolean) {
        _state.update { it.copy(isAutoplayEnabled = enabled) }
    }

    fun setMinimized(minimized: Boolean) {
        _state.update { it.copy(isMinimizedInApp = minimized) }
    }

    fun rememberChannelIds(items: List<YoutubeSearchItem>) {
        items.forEach {
            if (it.channelId.isNotBlank()) {
                channelIdCache[it.videoId] = it.channelId
            }
        }
    }

    fun getChannelIdForVideo(videoId: String): String = channelIdCache[videoId].orEmpty()

    fun stopAndClear(context: Context) {
        val appCtx = context.applicationContext
        saveCurrentPlaybackPosition()
        resolveJob?.cancel()
        relatedFetchJob?.cancel()
        prefetchJob?.cancel()
        qualityEnrichJob?.cancel()
        positionLoopJob?.cancel()
        activeStreamUserAgent = null
        lastRetryAction = null

        exoPlayer?.let { player ->
            player.stop()
            player.clearMediaItems()
        }
        _state.update { cur ->
            MediaPlaybackState(
                audioBoostLevel = cur.audioBoostLevel,
                isAutoplayEnabled = cur.isAutoplayEnabled
            )
        }
        try {
            appCtx.stopService(Intent(appCtx, MediaPlaybackService::class.java))
        } catch (_: Throwable) {
        }
    }

    fun onAppStoppedWhileNotInPip(context: Context) {
        val snapshot = _state.value
        if (snapshot.currentVideo == null) return
        if (isBackgroundAllowed) {
            syncBackgroundService(context.applicationContext)
        } else {
            pausePlayback()
        }
    }

    fun onPipClosed(context: Context) {
        val snapshot = _state.value
        if (snapshot.currentVideo == null) return
        if (isBackgroundAllowed) {
            syncBackgroundService(context.applicationContext)
        } else {
            stopAndClear(context)
        }
    }

    private fun syncBackgroundService(context: Context) {
        if (_state.value.currentVideo == null) return
        val intent = Intent(context, MediaPlaybackService::class.java)
        try {
            if (isBackgroundAllowed) {
                ContextCompat.startForegroundService(context, intent)
            } else {
                context.stopService(intent)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Gagal menyinkronkan MediaPlaybackService: ${e.message}")
        }
    }

    private fun preloadNotificationBitmap(context: Context, url: String) {
        if (url.isBlank()) return
        try {
            val req = ImageRequest.Builder(context)
                .data(url)
                .allowHardware(false)
                .build()
            context.imageLoader.enqueue(req)
        } catch (t: Throwable) {
            Log.w(TAG, "Preload thumbnail notifikasi gagal (diabaikan): ${t.message}")
        }
    }

    private fun recordYoutubeWatchedAsync(context: Context, item: YoutubeSearchItem) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                AppPreferences(context).recordWatchedItem(item)
            } catch (_: Throwable) {
            }
        }
    }

    private fun recordLocalPlayAsync(context: Context, video: DownloadedVideoEntity) {
        if (video.id <= 0L) return
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val repo = VideoRepository(com.nunatv.app.data.local.NunaDatabase.getInstance(context).videoDao())
                repo.recordPlay(video.id)
            } catch (_: Throwable) {
            }
        }
    }
}

/**
 * OkHttp-backed HttpDataSource sharing FastHttpClient's IPv4-pinned HTTP/1.1
 * connection pool with YoutubeDlManager's InnerTube resolver (same pattern as
 * ym-port), while keeping googlevideo range requests bounded to 1 MB chunks.
 */
@OptIn(UnstableApi::class)
private class OkHttpBoundedRangeDataSource(
    private val defaultUserAgent: String
) : HttpDataSource {

    private val requestProperties = mutableMapOf<String, String>()
    private val transferListeners = mutableListOf<TransferListener>()
    private var response: Response? = null
    private var responseStream: InputStream? = null
    private var currentUri: Uri? = null
    private var currentDataSpec: DataSpec? = null
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        currentDataSpec = dataSpec
        currentUri = dataSpec.uri
        val url = dataSpec.uri.toString()
        val length = if (dataSpec.length == C.LENGTH_UNSET.toLong()) CHUNK_BYTES else dataSpec.length
        val start = dataSpec.position
        val end = start + length - 1

        val reqBuilder = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", defaultUserAgent)
            .header("Referer", "https://www.youtube.com/")
            .header("Origin", "https://www.youtube.com")
            .header("Range", "bytes=$start-$end")

        for ((k, v) in requestProperties) {
            reqBuilder.header(k, v)
        }

        val resp = try {
            FastHttpClient.client.newCall(reqBuilder.build()).execute()
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                dataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        }

        response = resp
        val code = resp.code
        if (!resp.isSuccessful && code != 206) {
            val headers = resp.headers.toMultimap()
            val bodyBytes = try {
                resp.body?.bytes() ?: ByteArray(0)
            } catch (_: Throwable) {
                ByteArray(0)
            }
            resp.close()
            response = null
            throw HttpDataSource.InvalidResponseCodeException(
                code,
                resp.message,
                null,
                headers,
                dataSpec,
                bodyBytes
            )
        }

        val body = resp.body ?: throw HttpDataSource.HttpDataSourceException(
            "Empty response body",
            dataSpec,
            HttpDataSource.HttpDataSourceException.TYPE_OPEN
        )
        responseStream = body.byteStream()
        opened = true
        transferListeners.forEach { it.onTransferStart(this, dataSpec, /* isNetwork = */ true) }

        val contentLength = body.contentLength()
        return if (contentLength >= 0L) contentLength else C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val stream = responseStream ?: return C.RESULT_END_OF_INPUT
        val read = try {
            stream.read(buffer, offset, length)
        } catch (e: IOException) {
            val spec = currentDataSpec ?: return C.RESULT_END_OF_INPUT
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                spec,
                HttpDataSource.HttpDataSourceException.TYPE_READ
            )
        }
        if (read == -1) return C.RESULT_END_OF_INPUT
        val spec = currentDataSpec
        if (spec != null && read > 0) {
            transferListeners.forEach { it.onBytesTransferred(this, spec, /* isNetwork = */ true, read) }
        }
        return read
    }

    override fun close() {
        try {
            responseStream?.close()
        } catch (_: Throwable) {
        }
        responseStream = null
        try {
            response?.close()
        } catch (_: Throwable) {
        }
        response = null
        val spec = currentDataSpec
        if (opened && spec != null) {
            opened = false
            transferListeners.forEach { it.onTransferEnd(this, spec, /* isNetwork = */ true) }
        }
        currentDataSpec = null
    }

    override fun addTransferListener(transferListener: TransferListener) {
        transferListeners.add(transferListener)
    }

    override fun getUri(): Uri? = response?.request?.url?.toString()?.let(Uri::parse) ?: currentUri

    override fun getResponseHeaders(): Map<String, List<String>> =
        response?.headers?.toMultimap() ?: emptyMap()

    override fun getResponseCode(): Int = response?.code ?: -1

    override fun setRequestProperty(key: String, value: String) {
        requestProperties[key] = value
    }

    override fun clearRequestProperty(key: String) {
        requestProperties.remove(key)
    }

    override fun clearAllRequestProperties() {
        requestProperties.clear()
    }

    companion object {
        private const val CHUNK_BYTES = 1024L * 1024L
    }
}

fun YoutubeSearchItem.toRemoteEntity(
    streamUrl: String = "",
    resolutionLabel: String = "1080p"
): DownloadedVideoEntity {
    val stableId = -abs(videoId.hashCode().toLong()).let { if (it == 0L) -1L else it }
    return DownloadedVideoEntity(
        id = stableId,
        videoId = videoId,
        originalUrl = watchUrl,
        title = title,
        author = channel,
        thumbnailUrl = thumbnailUrl,
        localFilePath = streamUrl,
        resolution = resolutionLabel,
        status = DownloadStatus.COMPLETED
    )
}
