package com.nunatv.app.ui.screens.player

import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.ViewGroup
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.widget.Toast
import com.nunatv.app.R
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.graphics.toArgb
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.nunatv.app.data.local.DownloadedVideoEntity
import com.nunatv.app.data.local.isShortVideo
import com.nunatv.app.data.local.NunaDatabase
import com.nunatv.app.data.local.SubscribedChannelEntity
import com.nunatv.app.data.preferences.AudioBoostLevel
import com.nunatv.app.data.preferences.ProjectorVideoMode
import com.nunatv.app.downloader.StreamQualityOption
import com.nunatv.app.player.MediaPlaybackManager
import com.nunatv.app.player.MediaPlaybackState
import com.nunatv.app.ui.components.FocusStyle
import com.nunatv.app.ui.components.dpadFocusable
import com.nunatv.app.util.DeviceUtils
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class, ExperimentalLayoutApi::class)
@Composable
fun PlayerScreen(
    playbackState: MediaPlaybackState,
    onVideoChange: (DownloadedVideoEntity) -> Unit,
    onBack: () -> Unit,
    onMinimizeToMiniPlayer: () -> Unit,
    modifier: Modifier = Modifier,
    downloadResolutionLabel: String = "1080p",
    isInPictureInPictureMode: Boolean = false,
    pipEnabled: Boolean = false,
    backgroundPlaybackEnabled: Boolean = false,
    hideShortsEnabled: Boolean = false,
    projectorVideoMode: ProjectorVideoMode = ProjectorVideoMode.NORMAL,
    onProjectorVideoModeChange: ((ProjectorVideoMode) -> Unit)? = null,
    onEnterPip: (() -> Unit)? = null,
    onRetryStream: () -> Unit = {},
    onSignInYoutube: (() -> Unit)? = null,
    onAudioBoostChange: ((AudioBoostLevel) -> Unit)? = null,
    onSelectStreamQuality: ((StreamQualityOption) -> Unit)? = null,
    onOpenChannel: ((channelId: String, channelName: String, videoId: String) -> Unit)? = null,
    onTriggerDownload: (() -> Unit)? = null
) {
    val currentVideo = playbackState.currentVideo ?: return
    val allVideos = playbackState.playlist
    val isRemoteStream = playbackState.isRemoteStream
    val isLiveStream = playbackState.isLiveStream
    val isShortStream = playbackState.isShortStream
    val isLoadingStream = playbackState.isLoadingStream
    val streamLoadStage = playbackState.streamLoadStage
    val isBuffering = playbackState.isBuffering
    val bufferedPositionMs = playbackState.bufferedPositionMs
    val streamLoadError = playbackState.streamLoadError
    val audioBoostLevel = playbackState.audioBoostLevel
    val streamQualityOptions = playbackState.streamQualityOptions
    val activeStreamQuality = playbackState.activeStreamQuality
    val activeChannelId = playbackState.activeChannelId
    val isAutoplayEnabled = playbackState.isAutoplayEnabled

    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val isTv = remember { DeviceUtils.isTvDevice(context) }
    val configuration = LocalConfiguration.current
    val isPortrait = configuration.orientation == Configuration.ORIENTATION_PORTRAIT
    val isMobileSplitView = !isTv && !isInPictureInPictureMode && !isShortStream && isPortrait

    val channelDao = remember(context) { NunaDatabase.getInstance(context).channelDao() }
    val subscriptions by channelDao.getAllSubscriptions().collectAsState(initial = emptyList<SubscribedChannelEntity>())

    // Playlist rekomendasi video selain video yang sedang diputar (Filter out Shorts jika dinonaktifkan di pengaturan)
    val recommendations = remember(currentVideo, allVideos, hideShortsEnabled) {
        allVideos.filter { it.id != currentVideo.id && (!hideShortsEnabled || !it.isShortVideo) }
    }
    val candidateVideos = remember(allVideos, hideShortsEnabled) {
        if (hideShortsEnabled) allVideos.filterNot { it.isShortVideo } else allVideos
    }
    val currentIndex = remember(currentVideo.id, candidateVideos) {
        candidateVideos.indexOfFirst { it.id == currentVideo.id }
    }
    val nextVideo = remember(currentIndex, candidateVideos, recommendations) {
        if (currentIndex >= 0 && candidateVideos.size > 1) {
            candidateVideos[(currentIndex + 1) % candidateVideos.size]
        } else {
            recommendations.firstOrNull()
        }
    }
    val prevVideo = remember(currentIndex, candidateVideos, recommendations) {
        if (currentIndex >= 0 && candidateVideos.size > 1) {
            candidateVideos[(currentIndex - 1 + candidateVideos.size) % candidateVideos.size]
        } else {
            recommendations.lastOrNull()
        }
    }

    // State Video Player berasal dari MediaPlaybackManager
    val isPlaying = playbackState.isPlaying
    val currentPositionMs = playbackState.currentPositionMs
    val durationMs = playbackState.durationMs
    var isSeeking by remember { mutableStateOf(false) }
    var seekPositionMs by remember { mutableLongStateOf(0L) }

    // State Kontrol & Autoplay
    var showControls by remember { mutableStateOf(!isRemoteStream) }
    var showRecommendations by remember { mutableStateOf(false) }
    var showTopMenu by remember { mutableStateOf(false) }
    var showMobileQualityMenu by remember { mutableStateOf(false) }
    var showAutoplayCountdown by remember { mutableStateOf(false) }
    var autoplayDismissedForCurrentVideo by remember(currentVideo.id, currentVideo.localFilePath) {
        mutableStateOf(false)
    }
    var countdownSeconds by remember { mutableIntStateOf(5) }
    var interactionTick by remember { mutableIntStateOf(0) }
    var longPressHint by remember { mutableStateOf<String?>(null) }

    var longPressJob by remember { mutableStateOf<Job?>(null) }
    var longPressTriggered by remember { mutableStateOf(false) }

    // State Double-Tap Seek (±10 detik ala YouTube mobile)
    var doubleTapSeekSide by remember { mutableStateOf<String?>(null) }
    var doubleTapJob by remember { mutableStateOf<Job?>(null) }

    val playerFocusRequester = remember { FocusRequester() }
    val autoplayFocusRequester = remember { FocusRequester() }
    val firstRecFocusRequester = remember { FocusRequester() }
    val topMenuChannelFocusRequester = remember { FocusRequester() }
    val topMenuQualityFocusRequester = remember { FocusRequester() }
    val retryFocusRequester = remember { FocusRequester() }

    val isOverlayActive = !isInPictureInPictureMode &&
        (showAutoplayCountdown || showRecommendations || showTopMenu)

    // Saat error stream muncul, pindahkan fokus D-Pad langsung ke tombol Coba Lagi
    // agar pengguna TV bisa konfirmasi dengan OK tanpa navigasi manual.
    LaunchedEffect(streamLoadError) {
        if (streamLoadError != null) {
            delay(80)
            try {
                retryFocusRequester.requestFocus()
            } catch (_: Exception) {
            }
        }
    }

    // Kembalikan fokus ke Video setiap kali popup/menu selesai atau ditutup
    LaunchedEffect(isOverlayActive, currentVideo.localFilePath) {
        if (!isOverlayActive && streamLoadError == null && !isLoadingStream) {
            delay(60)
            try {
                playerFocusRequester.requestFocus()
            } catch (_: Exception) {
            }
        }
    }

    // Tutup overlay sementara saat masuk mode PiP agar jendela PiP bersih
    LaunchedEffect(isInPictureInPictureMode) {
        if (isInPictureInPictureMode) {
            showControls = false
            showTopMenu = false
            showRecommendations = false
            showAutoplayCountdown = false
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            longPressJob?.cancel()
            if (!isTv) {
                (context as? Activity)?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
        }
    }

    // Pastikan video Short selalu full screen vertical (portrait)
    LaunchedEffect(isShortStream) {
        if (isShortStream && !isTv) {
            (context as? Activity)?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    val exoPlayer = remember { MediaPlaybackManager.ensurePlayer(context) }

    // Munculkan Popup Autoplay 5 Detik Sebelum Video Selesai (saat Player terbuka dan bukan Live/PiP)
    LaunchedEffect(
        currentPositionMs,
        durationMs,
        isPlaying,
        isSeeking,
        isLiveStream,
        isAutoplayEnabled,
        isLoadingStream,
        streamLoadError,
        isInPictureInPictureMode,
        recommendations,
        autoplayDismissedForCurrentVideo
    ) {
        if (isPlaying &&
            !isSeeking &&
            !isLiveStream &&
            !isLoadingStream &&
            streamLoadError == null &&
            !isInPictureInPictureMode &&
            isAutoplayEnabled &&
            recommendations.isNotEmpty() &&
            durationMs > 6000L
        ) {
            val remainingMs = durationMs - currentPositionMs
            if (remainingMs in 1L..5500L && !showAutoplayCountdown && !autoplayDismissedForCurrentVideo) {
                showControls = false
                showAutoplayCountdown = true
            }
        }
    }

    // Auto-hide Controls setelah 4 detik tidak ada interaksi
    LaunchedEffect(showControls, isPlaying, showRecommendations, isLoadingStream, interactionTick) {
        if (showControls && isPlaying && !showRecommendations && !isLoadingStream) {
            delay(4000)
            showControls = false
        }
    }

    // Hitung Mundur Autoplay (5 Detik)
    LaunchedEffect(showAutoplayCountdown, nextVideo, isInPictureInPictureMode) {
        if (showAutoplayCountdown && nextVideo != null && !isInPictureInPictureMode) {
            countdownSeconds = 5
            while (countdownSeconds > 0 && showAutoplayCountdown && !isInPictureInPictureMode) {
                delay(1000)
                countdownSeconds--
            }
            if (showAutoplayCountdown && !isInPictureInPictureMode) {
                showAutoplayCountdown = false
                onVideoChange(nextVideo)
            }
        }
    }

    val shouldMinimizeOnBack = !isTv && (pipEnabled || backgroundPlaybackEnabled)

    fun handleBackNavigation() {
        when {
            showMobileQualityMenu -> showMobileQualityMenu = false
            showTopMenu -> showTopMenu = false
            showRecommendations -> showRecommendations = false
            showAutoplayCountdown -> {
                autoplayDismissedForCurrentVideo = true
                showAutoplayCountdown = false
            }
            !isTv && !isPortrait -> {
                // Di ponsel, jika sedang fullscreen landscape, kembali ke portrait dulu
                (context as? Activity)?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            shouldMinimizeOnBack -> {
                // Jika mode PIP atau suara latar belakang aktif, perkecil video ke mini player seperti tombol (v)
                onMinimizeToMiniPlayer()
            }
            else -> onBack()
        }
    }

    // Tangani Tombol Back fisik / remote
    BackHandler {
        handleBackNavigation()
    }

    val playerHeightDp = remember(configuration.screenWidthDp) {
        (configuration.screenWidthDp * 9f / 16f).dp
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(if (isMobileSplitView) MaterialTheme.colorScheme.background else Color.Black)
    ) {
        Box(
            modifier = (if (isMobileSplitView) {
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .aspectRatio(16f / 9f)
                    .align(Alignment.TopCenter)
            } else {
                Modifier.fillMaxSize()
            })
                .background(Color.Black)
                .pointerInput(isShortStream, nextVideo?.id, prevVideo?.id, isInPictureInPictureMode) {
                if (isInPictureInPictureMode) return@pointerInput
                var totalDragY = 0f
                var handledDrag = false
                detectVerticalDragGestures(
                    onDragStart = {
                        totalDragY = 0f
                        handledDrag = false
                    },
                    onVerticalDrag = { _, dragAmount ->
                        totalDragY += dragAmount
                        if (!handledDrag && isShortStream) {
                            if (totalDragY < -90f && nextVideo != null) {
                                handledDrag = true
                                onVideoChange(nextVideo)
                            } else if (totalDragY > 90f && prevVideo != null) {
                                handledDrag = true
                                onVideoChange(prevVideo)
                            }
                        } else if (!handledDrag && !isShortStream) {
                            if (!isMobileSplitView && (totalDragY > 60f || totalDragY < -60f)) {
                                handledDrag = true
                                showRecommendations = true
                                showControls = false
                            }
                        }
                    }
                )
            }
            .onPreviewKeyEvent { keyEvent ->
                val code = keyEvent.nativeKeyEvent.keyCode
                val action = keyEvent.nativeKeyEvent.action

                // Tangani Escape (di Emulator) agar langsung berfungsi sebagai tombol Back
                if (code == KeyEvent.KEYCODE_ESCAPE) {
                    if (action == KeyEvent.ACTION_UP) {
                        handleBackNavigation()
                    }
                    return@onPreviewKeyEvent true
                }

                // Biarkan sistem menangani Back & Volume
                if (code == KeyEvent.KEYCODE_BACK ||
                    code == KeyEvent.KEYCODE_VOLUME_UP ||
                    code == KeyEvent.KEYCODE_VOLUME_DOWN ||
                    code == KeyEvent.KEYCODE_VOLUME_MUTE
                ) {
                    return@onPreviewKeyEvent false
                }

                // Jika popup (Download / Autoplay / Rekomendasi) sedang tampil,
                // biarkan fokus D-Pad sepenuhnya berada di dalam popup tersebut!
                // Hal yang sama berlaku saat loading / error stream: tombol
                // Coba Lagi, Kembali, dan back di bar atas overlay error harus
                // menerima OK/DPAD. Tanpa guard ini, onPreviewKeyEvent di Box
                // luar akan menelan DPAD_CENTER (toggle play/pause) sebelum
                // tombol terfokus sempat menerimanya, sehingga remote TV tidak
                // bisa konfirmasi Coba Lagi sama sekali.
                if (isOverlayActive || isLoadingStream || streamLoadError != null) {
                    return@onPreviewKeyEvent false
                }

                // --- MODE PEMUTARAN VIDEO ---
                // 1. OK / Enter / Media Play-Pause / Spasi -> Pause atau Mulai Video
                if (code == KeyEvent.KEYCODE_DPAD_CENTER ||
                    code == KeyEvent.KEYCODE_ENTER ||
                    code == KeyEvent.KEYCODE_NUMPAD_ENTER ||
                    code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
                    code == KeyEvent.KEYCODE_MEDIA_PLAY ||
                    code == KeyEvent.KEYCODE_MEDIA_PAUSE ||
                    code == KeyEvent.KEYCODE_HEADSETHOOK ||
                    code == KeyEvent.KEYCODE_SPACE
                ) {
                    if (action == KeyEvent.ACTION_DOWN && keyEvent.nativeKeyEvent.repeatCount == 0) {
                        MediaPlaybackManager.togglePlayPause()
                        showControls = true
                        interactionTick++
                    }
                    return@onPreviewKeyEvent true
                }

                // 2. Panah Bawah -> Munculkan menu Rekomendasi (ringkas di bawah) & pindahkan fokus ke menu
                if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (action == KeyEvent.ACTION_DOWN && keyEvent.nativeKeyEvent.repeatCount == 0) {
                        if (recommendations.isNotEmpty()) {
                            showControls = false
                            showRecommendations = true
                        } else {
                            showControls = true
                            interactionTick++
                        }
                    }
                    return@onPreviewKeyEvent true
                }

                // 3. Panah Atas -> Munculkan Menu Atas (Channel Utama & Ganti Resolusi untuk stream online)
                if (code == KeyEvent.KEYCODE_DPAD_UP) {
                    if (action == KeyEvent.ACTION_DOWN && keyEvent.nativeKeyEvent.repeatCount == 0) {
                        showControls = false
                        showTopMenu = true
                    }
                    return@onPreviewKeyEvent true
                }

                // 4. Panah Kiri / Kanan:
                //    - Tekan singkat (< 1.5 detik) -> Skip -10s / +10s
                //    - Tahan lama (>= 1.5 detik):
                //      * Panah Kanan -> Video Berikutnya
                //      * Panah Kiri (TV/Projector): posisi > 10 detik -> reset ke 00:00, <= 10 detik -> Video Sebelumnya
                //      * Panah Kiri (Non-TV) -> Video Sebelumnya
                if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    val isRight = code == KeyEvent.KEYCODE_DPAD_RIGHT
                    if (action == KeyEvent.ACTION_DOWN) {
                        if (keyEvent.nativeKeyEvent.repeatCount == 0) {
                            longPressJob?.cancel()
                            longPressTriggered = false
                            longPressJob = coroutineScope.launch {
                                delay(350)
                                longPressHint = if (isRight) {
                                    if (nextVideo != null) "Tahan untuk Video Berikutnya >>" else null
                                } else if (isTv && exoPlayer.currentPosition > 10_000L) {
                                    "<< Tahan untuk Ulang dari Awal"
                                } else {
                                    if (prevVideo != null) "<< Tahan untuk Video Sebelumnya" else null
                                }
                                delay(1150) // Total 1.5 detik ditahan
                                longPressHint = null
                                if (isRight) {
                                    if (nextVideo != null) {
                                        longPressTriggered = true
                                        onVideoChange(nextVideo)
                                    }
                                } else if (isTv) {
                                    longPressTriggered = true
                                    if (exoPlayer.currentPosition > 10_000L || prevVideo == null) {
                                        MediaPlaybackManager.seekTo(0L)
                                        showControls = true
                                        interactionTick++
                                    } else {
                                        onVideoChange(prevVideo)
                                    }
                                } else if (prevVideo != null) {
                                    longPressTriggered = true
                                    onVideoChange(prevVideo)
                                }
                            }
                        }
                        return@onPreviewKeyEvent true
                    } else if (action == KeyEvent.ACTION_UP) {
                        longPressJob?.cancel()
                        longPressJob = null
                        longPressHint = null
                        if (!longPressTriggered) {
                            val offset = if (isRight) 10000L else -10000L
                            MediaPlaybackManager.seekBy(offset)
                            showControls = true
                            interactionTick++
                        }
                        longPressTriggered = false
                        return@onPreviewKeyEvent true
                    }
                }

                false
            }
    ) {
        // 1. AndroidView Media3 PlayerView
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .focusProperties { canFocus = !isOverlayActive && !isLoadingStream && streamLoadError == null }
                .focusRequester(playerFocusRequester)
                .focusable()
                .pointerInput(isInPictureInPictureMode, isLoadingStream, streamLoadError) {
                    detectTapGestures(
                        onTap = {
                            if (showTopMenu) {
                                showTopMenu = false
                                return@detectTapGestures
                            }
                            if (!isInPictureInPictureMode && !isLoadingStream && streamLoadError == null) {
                                showControls = !showControls
                                interactionTick++
                            }
                        },
                        onDoubleTap = { offset ->
                            if (isInPictureInPictureMode || isLoadingStream || streamLoadError != null) return@detectTapGestures
                            val width = size.width
                            val seekDelta = 10000L
                            if (offset.x < width * 0.42f) {
                                // Double tap sisi kiri = mundur 10 detik
                                val newPos = (exoPlayer.currentPosition - seekDelta).coerceAtLeast(0L)
                                MediaPlaybackManager.seekTo(newPos)
                                doubleTapSeekSide = "left"
                                doubleTapJob?.cancel()
                                doubleTapJob = coroutineScope.launch {
                                    delay(700)
                                    doubleTapSeekSide = null
                                }
                            } else if (offset.x > width * 0.58f) {
                                // Double tap sisi kanan = maju 10 detik
                                val dur = exoPlayer.duration.coerceAtLeast(0L)
                                val maxLimit = if (dur > 0L) dur else Long.MAX_VALUE
                                val newPos = (exoPlayer.currentPosition + seekDelta).coerceAtMost(maxLimit)
                                MediaPlaybackManager.seekTo(newPos)
                                doubleTapSeekSide = "right"
                                doubleTapJob?.cancel()
                                doubleTapJob = coroutineScope.launch {
                                    delay(700)
                                    doubleTapSeekSide = null
                                }
                            } else {
                                // Double tap di tengah = toggle play/pause
                                MediaPlaybackManager.togglePlayPause()
                            }
                        }
                    )
                },
            factory = { ctx ->
                (LayoutInflater.from(ctx).inflate(R.layout.player_view_texture, null, false) as PlayerView).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    player = exoPlayer
                    useController = false // Gunakan UI Overlay Compose Kustom yang responsif
                }
            },
            update = { view ->
                if (view.player !== exoPlayer) {
                    view.player = exoPlayer
                }
                val surfaceView = view.videoSurfaceView
                if (surfaceView != null) {
                    if (projectorVideoMode == ProjectorVideoMode.NORMAL) {
                        surfaceView.setLayerPaint(null)
                    } else {
                        // Kontras TIDAK boleh di-anchor di hitam (offset positif murni):
                        // pada proyektor + cahaya lampu titik hitam sudah terangkat
                        // menjadi abu-abu oleh cahaya ruangan, dan offset positif
                        // hanya menaikkannya lebih jauh sehingga garis hitam dan
                        // bentuk wajah makin pudar. Karena itu kontras di-anchor di
                        // pivot tengah (out = contrast*x + offset dengan
                        // offset = shift - (contrast-1)*pivot) dan shift kecil hanya
                        // menaikkan midtone (kulit/wajah), sementara hitam dikembalikan
                        // ke titiknya. Contoh Proyektor: hitam 0->0, 60->54,
                        // wajah 128->151, 180->224 (highlight terang terpotong halus
                        // di 255), dengan separasi tonal diperbesar 1.42x.
                        val (shift, contrast, saturation, pivot) = when (projectorVideoMode) {
                            ProjectorVideoMode.NORMAL -> floatArrayOf(0f, 1f, 1f, 0.5f)
                            ProjectorVideoMode.BRIGHT -> floatArrayOf(14f, 1.12f, 1.15f, 0.50f)
                            ProjectorVideoMode.PROJECTOR -> floatArrayOf(18f, 1.42f, 1.35f, 0.46f)
                        }
                        val brightnessOffset = shift - (contrast - 1f) * pivot * 255f
                        val colorMatrix = ColorMatrix().apply {
                            setSaturation(saturation)
                            val contrastMatrix = ColorMatrix(floatArrayOf(
                                contrast, 0f, 0f, 0f, brightnessOffset,
                                0f, contrast, 0f, 0f, brightnessOffset,
                                0f, 0f, contrast, 0f, brightnessOffset,
                                0f, 0f, 0f, 1f, 0f
                            ))
                            postConcat(contrastMatrix)
                        }
                        val paint = Paint().apply {
                            colorFilter = ColorMatrixColorFilter(colorMatrix)
                        }
                        surfaceView.setLayerPaint(paint)
                    }
                    surfaceView.invalidate()
                }
                val isPortrait = context.resources.configuration.orientation ==
                    android.content.res.Configuration.ORIENTATION_PORTRAIT
                view.resizeMode = if (isShortStream && isPortrait) {
                    AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                } else {
                    AspectRatioFrameLayout.RESIZE_MODE_FIT
                }
            }
        )

        // 1a. Double-Tap Seek Feedback Overlay (Kiri = -10s, Kanan = +10s ala YouTube resmi)
        AnimatedVisibility(
            visible = doubleTapSeekSide != null,
            enter = fadeIn(tween(120)) + scaleIn(tween(120), initialScale = 0.8f),
            exit = fadeOut(tween(220)) + scaleOut(tween(220), targetScale = 0.9f),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (doubleTapSeekSide == "left") {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = 48.dp)
                            .size(100.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.65f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Default.Replay10, contentDescription = null, tint = Color.White, modifier = Modifier.size(38.dp))
                            Spacer(modifier = Modifier.height(4.dp))
                            Text("-10 detik", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                } else if (doubleTapSeekSide == "right") {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 48.dp)
                            .size(100.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.65f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Default.Forward10, contentDescription = null, tint = Color.White, modifier = Modifier.size(38.dp))
                            Spacer(modifier = Modifier.height(4.dp))
                            Text("+10 detik", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // 1b. Loading Stream atau Error Overlay langsung di dalam Player (Instant Open UX)
        if ((isLoadingStream || streamLoadError != null) && !isInPictureInPictureMode) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
            ) {
                if (currentVideo.thumbnailUrl.isNotBlank()) {
                    AsyncImage(
                        model = currentVideo.thumbnailUrl,
                        contentDescription = currentVideo.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.72f))
                )

                // Bar Atas agar pengguna tetap bisa kembali atau perkecil selama loading
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .size(48.dp)
                            .dpadFocusable(onClick = onBack)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Kembali",
                            tint = Color.White
                        )
                    }
                    if (!isTv) {
                        IconButton(
                            onClick = onMinimizeToMiniPlayer,
                            modifier = Modifier
                                .size(44.dp)
                                .dpadFocusable(onClick = onMinimizeToMiniPlayer)
                        ) {
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowDown,
                                contentDescription = "Perkecil ke Mini Player",
                                tint = Color.White
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = currentVideo.title,
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }

                // Status Tengah: Spinner Loading atau Tombol Coba Lagi
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (isLoadingStream) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.primary,
                            strokeWidth = 3.5.dp,
                            modifier = Modifier.size(46.dp)
                        )
                        Text(
                            text = "Menyiapkan video...",
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (!streamLoadStage.isNullOrBlank()) {
                            Text(
                                text = streamLoadStage,
                                color = Color.LightGray,
                                fontSize = 12.sp,
                                textAlign = TextAlign.Center
                            )
                        }
                        Text(
                            text = currentVideo.title,
                            color = Color.LightGray,
                            fontSize = 13.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center
                        )
                    } else if (streamLoadError != null) {
                        Text(
                            text = "Gagal memutar video",
                            color = Color.White,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = streamLoadError,
                            color = Color.LightGray,
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(
                                onClick = onRetryStream,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                ),
                                shape = RoundedCornerShape(50),
                                modifier = Modifier
                                    .focusRequester(retryFocusRequester)
                                    .dpadFocusable(
                                        shape = RoundedCornerShape(50),
                                        style = FocusStyle.CTA,
                                        onClick = onRetryStream
                                    )
                            ) {
                                Text(
                                    text = "Coba Lagi",
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            OutlinedButton(
                                onClick = onBack,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.dpadFocusable(
                                    shape = RoundedCornerShape(8.dp),
                                    onClick = onBack
                                )
                            ) {
                                Text(
                                    text = "Kembali",
                                    color = Color.White
                                )
                            }
                        }
                        val showSignIn = onSignInYoutube != null && (
                            streamLoadError.contains("login", ignoreCase = true) ||
                                streamLoadError.contains("verifikasi", ignoreCase = true) ||
                                streamLoadError.contains("sesi", ignoreCase = true)
                            )
                        if (showSignIn) {
                            OutlinedButton(
                                onClick = onSignInYoutube,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.dpadFocusable(
                                    shape = RoundedCornerShape(8.dp),
                                    onClick = onSignInYoutube
                                )
                            ) {
                                Text(
                                    text = "Login YouTube",
                                    color = Color.White
                                )
                            }
                        }
                    }
                }
            }
        }

        // 1b. Indikator Buffering di tengah layar saat stream sedang buffering di tengah pemutaran
        if (isBuffering && !isLoadingStream && streamLoadError == null && !isInPictureInPictureMode) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(50))
                    .padding(14.dp),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    color = MaterialTheme.colorScheme.primary,
                    strokeWidth = 3.5.dp,
                    modifier = Modifier.size(40.dp)
                )
            }
        }

        // 2. Custom Player Controls Overlay (Responsif Portrait Mobile & Landscape/TV)
        AnimatedVisibility(
            visible = !isInPictureInPictureMode &&
                !isLoadingStream &&
                streamLoadError == null &&
                (showControls || !isPlaying) &&
                !showRecommendations,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .focusProperties { canFocus = !isTv }
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.68f),
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.78f)
                            )
                        )
                    )
            ) {
                val isCompact = maxWidth < 600.dp
                val hasTrackSwitch = allVideos.size > 1 && recommendations.isNotEmpty()
                // Di portrait split area player pendek, perkecil tombol tengah agar
                // tidak bertabrakan dengan bar atas/bawah. TV selalu false di sini.
                val sideBtnSize = if (isMobileSplitView) 40.dp else if (isCompact) 44.dp else 52.dp
                val sideIconSize = if (isMobileSplitView) 24.dp else if (isCompact) 26.dp else 34.dp
                val playBtnSize = if (isMobileSplitView) 52.dp else if (isCompact) 58.dp else 70.dp
                val centerGap = if (isMobileSplitView) 12.dp else if (isCompact) 14.dp else 24.dp

                if (isTv) {
                    // TV Top Bar: glassmorphic white pills matching reference design
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopCenter)
                            .padding(horizontal = 32.dp, vertical = 24.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Left Pill: • Nuna TV • Sedang Diputar
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = Color.White.copy(alpha = 0.94f),
                            shadowElevation = 6.dp
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .background(MaterialTheme.colorScheme.primary, CircleShape)
                                )
                                Text(
                                    text = "Nuna TV",
                                    color = Color(0xFF111827),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp
                                )
                                Text(
                                    text = "•",
                                    color = Color(0xFF6B7280),
                                    fontSize = 13.sp
                                )
                                Text(
                                    text = if (isPlaying) "Sedang Diputar" else "Dijeda",
                                    color = Color(0xFF374151),
                                    fontSize = 13.sp
                                )
                            }
                        }

                        // Right Pills: Settings circle + Quality badge pill
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                onClick = {
                                    showControls = false
                                    showTopMenu = true
                                },
                                shape = CircleShape,
                                color = Color.White.copy(alpha = 0.94f),
                                shadowElevation = 4.dp,
                                modifier = Modifier
                                    .size(38.dp)
                                    .dpadFocusable(
                                        shape = CircleShape,
                                        onClick = {
                                            showControls = false
                                            showTopMenu = true
                                        }
                                    )
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Settings,
                                        contentDescription = "Pengaturan",
                                        tint = Color(0xFF111827),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = Color.White.copy(alpha = 0.94f),
                                shadowElevation = 4.dp
                            ) {
                                Text(
                                    text = currentVideo.resolution.ifBlank { "HD" },
                                    color = Color(0xFF111827),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }

                    // TV Bottom Overlay: Title + Subtitle/Timestamp + Sleek Progress Bar + Transport + Hints
                    val tvMaxRange = durationMs.toFloat().coerceAtLeast(1f)
                    val tvSliderPos = (if (isSeeking) seekPositionMs else currentPositionMs).toFloat().coerceIn(0f, tvMaxRange)
                    val tvProgress = (tvSliderPos / tvMaxRange).coerceIn(0f, 1f)
                    val tvBuffered = (bufferedPositionMs.toFloat() / tvMaxRange).coerceIn(0f, 1f)

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.BottomCenter)
                            .padding(start = 32.dp, end = 32.dp, bottom = 22.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = currentVideo.title,
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 26.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val tvSubtitle = buildString {
                                    if (isLiveStream) append("LIVE • ")
                                    if (currentVideo.author.isNotBlank()) {
                                        append(currentVideo.author)
                                        append(" • ")
                                    }
                                    append(currentVideo.resolution.ifBlank { "HD" })
                                    append(" • ")
                                    append(currentVideo.category)
                                }
                                Text(
                                    text = tvSubtitle,
                                    color = Color.White.copy(alpha = 0.85f),
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = "${formatTimeMs(if (isSeeking) seekPositionMs else currentPositionMs)} / ${formatTimeMs(durationMs)}",
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }

                        // Sleek 6dp rounded progress bar (no tall vertical line thumb)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(Color.White.copy(alpha = 0.25f))
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(tvBuffered)
                                    .fillMaxHeight()
                                    .background(Color.White.copy(alpha = 0.42f))
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(tvProgress)
                                    .fillMaxHeight()
                                    .background(MaterialTheme.colorScheme.primary)
                            )
                        }

                        AnimatedVisibility(
                            visible = !showTopMenu,
                            enter = fadeIn(tween(180)) + expandVertically(),
                            exit = fadeOut(tween(140)) + shrinkVertically()
                        ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        // Centered Transport Buttons below progress bar
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (hasTrackSwitch && prevVideo != null) {
                                Surface(
                                    onClick = { onVideoChange(prevVideo) },
                                    shape = CircleShape,
                                    color = Color.White.copy(alpha = 0.94f),
                                    modifier = Modifier
                                        .size(44.dp)
                                        .dpadFocusable(shape = CircleShape, onClick = { onVideoChange(prevVideo) })
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Default.SkipPrevious,
                                            contentDescription = "Sebelumnya",
                                            tint = Color(0xFF111827),
                                            modifier = Modifier.size(22.dp)
                                        )
                                    }
                                }
                            }
                            Surface(
                                onClick = {
                                    MediaPlaybackManager.seekBy(-10000L)
                                    interactionTick++
                                },
                                shape = CircleShape,
                                color = Color.White.copy(alpha = 0.94f),
                                modifier = Modifier
                                    .size(44.dp)
                                    .dpadFocusable(shape = CircleShape, onClick = {
                                        MediaPlaybackManager.seekBy(-10000L)
                                        interactionTick++
                                    })
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Replay10,
                                        contentDescription = "Mundur 10 Detik",
                                        tint = Color(0xFF111827),
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                            Surface(
                                onClick = {
                                    MediaPlaybackManager.togglePlayPause()
                                    interactionTick++
                                },
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .size(62.dp)
                                    .dpadFocusable(shape = CircleShape, onClick = {
                                        MediaPlaybackManager.togglePlayPause()
                                        interactionTick++
                                    })
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                        contentDescription = if (isPlaying) "Pause" else "Play",
                                        tint = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.size(34.dp)
                                    )
                                }
                            }
                            Surface(
                                onClick = {
                                    MediaPlaybackManager.seekBy(10000L)
                                    interactionTick++
                                },
                                shape = CircleShape,
                                color = Color.White.copy(alpha = 0.94f),
                                modifier = Modifier
                                    .size(44.dp)
                                    .dpadFocusable(shape = CircleShape, onClick = {
                                        MediaPlaybackManager.seekBy(10000L)
                                        interactionTick++
                                    })
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Forward10,
                                        contentDescription = "Maju 10 Detik",
                                        tint = Color(0xFF111827),
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                            if (hasTrackSwitch && nextVideo != null) {
                                Surface(
                                    onClick = { onVideoChange(nextVideo) },
                                    shape = CircleShape,
                                    color = Color.White.copy(alpha = 0.94f),
                                    modifier = Modifier
                                        .size(44.dp)
                                        .dpadFocusable(shape = CircleShape, onClick = { onVideoChange(nextVideo) })
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Default.SkipNext,
                                            contentDescription = "Berikutnya",
                                            tint = Color(0xFF111827),
                                            modifier = Modifier.size(22.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // Subtle hint line below transport buttons
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "⌃ Tekan Atas untuk setting   •   ⌄ Tekan Bawah untuk rekomendasi",
                                color = Color.White.copy(alpha = 0.72f),
                                fontSize = 12.sp
                            )
                        }
                        }
                        }
                    }
                } else {
                // Top Bar: Baris 1 selalu Back + Judul + Perkecil/Popup (Mobile); Pills reflow ke Baris 2 di layar sempit
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(
                            horizontal = if (isCompact) 12.dp else 16.dp,
                            vertical = if (isCompact) 8.dp else 14.dp
                        ),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = { handleBackNavigation() },
                            modifier = Modifier
                                .size(48.dp)
                                .dpadFocusable(onClick = { handleBackNavigation() })
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Kembali",
                                tint = Color.White
                            )
                        }

                        Spacer(modifier = Modifier.width(6.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = currentVideo.title,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = if (isCompact) 15.sp else 17.sp,
                                    color = Color.White
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val subtitleText = buildString {
                                if (isLiveStream) {
                                    append("LIVE • ")
                                }
                                append(currentVideo.resolution)
                                append(" • ")
                                append(currentVideo.category)
                                if (currentVideo.playCount > 0) {
                                    append(" • Diputar ${currentVideo.playCount}x")
                                }
                            }
                            Text(
                                text = subtitleText,
                                color = Color.LightGray,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        if (!isTv) {
                            if (pipEnabled && onEnterPip != null) {
                                IconButton(
                                    onClick = onEnterPip,
                                    modifier = Modifier.size(40.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.PictureInPictureAlt,
                                        contentDescription = "Mode Popup",
                                        tint = Color.White
                                    )
                                }
                            }
                            IconButton(
                                onClick = onMinimizeToMiniPlayer,
                                modifier = Modifier.size(40.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.KeyboardArrowDown,
                                    contentDescription = "Perkecil ke Mini Player",
                                    tint = Color.White
                                )
                            }
                        }

                        if (!isCompact) {
                            Spacer(modifier = Modifier.width(10.dp))
                            if (isTv) {
                                Text(
                                    text = "Tekan ▲ untuk Menu & Pengaturan",
                                    color = Color(0xFFBDBDBD),
                                    fontSize = 12.sp,
                                    maxLines = 1
                                )
                            } else if (!isMobileSplitView) {
                                // Di mode portrait (split view), Pengaturan cukup lewat
                                // tombol kualitas di bawah player; pill di bar atas
                                // hanya untuk landscape/non-split. TV tidak terpengaruh.
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        PlayerTopActionPill(
                            icon = Icons.Default.Settings,
                            label = "Pengaturan",
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            onClick = {
                                showControls = false
                                showTopMenu = true
                            }
                        )
                    }
                            }
                        }
                    }

                    // Baris kedua "Pengaturan" hanya untuk layar kompak non-split
                    // (mis. landscape di HP kecil). Di portrait split, pengaturan
                    // sudah ada di bawah player sehingga pill ini dihilangkan.
                    if (isCompact && !isTv && !isMobileSplitView) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 6.dp, top = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            PlayerTopActionPill(
                                icon = Icons.Default.Settings,
                                label = "Pengaturan",
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                onClick = {
                                    showControls = false
                                    showTopMenu = true
                                }
                            )
                        }
                    }
                }

                // Center Controls Simetris: [Prev] [Rewind 10s] [Play/Pause tepat di tengah] [Forward 10s] [Next]
                Row(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(centerGap),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (hasTrackSwitch && prevVideo != null) {
                        IconButton(
                            onClick = { onVideoChange(prevVideo) },
                            modifier = Modifier
                                .size(sideBtnSize)
                                .background(
                                    if (isTv) Color.White.copy(alpha = 0.94f) else Color.Black.copy(alpha = 0.45f),
                                    CircleShape
                                )
                                .dpadFocusable(
                                    shape = CircleShape,
                                    onClick = { onVideoChange(prevVideo) }
                                )
                        ) {
                            Icon(
                                imageVector = Icons.Default.SkipPrevious,
                                contentDescription = "Video Sebelumnya",
                                tint = if (isTv) Color(0xFF111827) else Color.White,
                                modifier = Modifier.size(sideIconSize)
                            )
                        }
                    } else {
                        Spacer(modifier = Modifier.size(sideBtnSize))
                    }

                    IconButton(
                        onClick = {
                            MediaPlaybackManager.seekBy(-10000L)
                            interactionTick++
                        },
                        modifier = Modifier
                            .size(sideBtnSize)
                            .background(
                                if (isTv) Color.White.copy(alpha = 0.94f) else Color.Black.copy(alpha = 0.45f),
                                CircleShape
                            )
                            .dpadFocusable(
                                shape = CircleShape,
                                onClick = {
                                    MediaPlaybackManager.seekBy(-10000L)
                                    interactionTick++
                                }
                            )
                    ) {
                        Icon(
                            imageVector = Icons.Default.Replay10,
                            contentDescription = "Mundur 10 Detik",
                            tint = if (isTv) Color(0xFF111827) else Color.White,
                            modifier = Modifier.size(sideIconSize)
                        )
                    }

                    // Tombol Utama Play / Pause selalu tepat di tengah
                    Surface(
                        onClick = {
                            MediaPlaybackManager.togglePlayPause()
                            interactionTick++
                        },
                        shape = CircleShape,
                        color = if (isTv) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.58f),
                        border = if (isTv) null else BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
                        modifier = Modifier
                            .size(playBtnSize)
                            .dpadFocusable(
                                shape = CircleShape,
                                onClick = {
                                    MediaPlaybackManager.togglePlayPause()
                                    interactionTick++
                                }
                            )
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (isPlaying) "Pause" else "Play",
                                tint = if (isTv) MaterialTheme.colorScheme.onPrimary else Color.White,
                                modifier = Modifier.size(if (isCompact) 32.dp else 44.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = {
                            MediaPlaybackManager.seekBy(10000L)
                            interactionTick++
                        },
                        modifier = Modifier
                            .size(sideBtnSize)
                            .background(
                                if (isTv) Color.White.copy(alpha = 0.94f) else Color.Black.copy(alpha = 0.45f),
                                CircleShape
                            )
                            .dpadFocusable(
                                shape = CircleShape,
                                onClick = {
                                    MediaPlaybackManager.seekBy(10000L)
                                    interactionTick++
                                }
                            )
                    ) {
                        Icon(
                            imageVector = Icons.Default.Forward10,
                            contentDescription = "Maju 10 Detik",
                            tint = if (isTv) Color(0xFF111827) else Color.White,
                            modifier = Modifier.size(sideIconSize)
                        )
                    }

                    if (hasTrackSwitch && nextVideo != null) {
                        IconButton(
                            onClick = { onVideoChange(nextVideo) },
                            modifier = Modifier
                                .size(sideBtnSize)
                                .background(
                                    if (isTv) Color.White.copy(alpha = 0.94f) else Color.Black.copy(alpha = 0.45f),
                                    CircleShape
                                )
                                .dpadFocusable(
                                    shape = CircleShape,
                                    onClick = { onVideoChange(nextVideo) }
                                )
                        ) {
                            Icon(
                                imageVector = Icons.Default.SkipNext,
                                contentDescription = "Video Berikutnya",
                                tint = if (isTv) Color(0xFF111827) else Color.White,
                                modifier = Modifier.size(sideIconSize)
                            )
                        }
                    } else {
                        Spacer(modifier = Modifier.size(sideBtnSize))
                    }
                }

                // Bottom Controls: Slider Posisi, Durasi, dan Tombol Buka Rekomendasi
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .then(if (!isMobileSplitView && !isTv) Modifier.navigationBarsPadding() else Modifier)
                        .padding(
                            start = if (isMobileSplitView) 0.dp else (if (isCompact) 12.dp else 20.dp),
                            end = if (isMobileSplitView) 0.dp else (if (isCompact) 12.dp else 20.dp),
                            bottom = if (isMobileSplitView) 2.dp else (if (isTv) 16.dp else 6.dp)
                        )
                ) {
                    val controlRow = @Composable {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = if (isMobileSplitView) 14.dp else (if (!isTv) 6.dp else 0.dp)),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (isLiveStream) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = MaterialTheme.colorScheme.primary
                                ) {
                                    Text(
                                        text = "LIVE",
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            } else {
                                Text(
                                    text = "${formatTimeMs(if (isSeeking) seekPositionMs else currentPositionMs)} / ${formatTimeMs(durationMs)}",
                                    color = Color.LightGray,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }

                            if (isTv) {
                                // Di Android TV: Tombol Buka Rekomendasi Video (D-Pad)
                                if (recommendations.isNotEmpty()) {
                                    Surface(
                                        onClick = { showRecommendations = !showRecommendations },
                                        shape = RoundedCornerShape(16.dp),
                                        color = Color(0xFF212121),
                                        modifier = Modifier
                                            .heightIn(min = 38.dp)
                                            .dpadFocusable(
                                                shape = RoundedCornerShape(16.dp),
                                                onClick = { showRecommendations = !showRecommendations }
                                            )
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.VideoLibrary,
                                                contentDescription = "Rekomendasi",
                                                tint = Color.White,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = "Rekomendasi (${recommendations.size})",
                                                color = Color.White,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Icon(
                                                imageVector = if (showRecommendations) Icons.Default.KeyboardArrowDown else Icons.Default.PlayArrow,
                                                contentDescription = null,
                                                tint = Color.LightGray,
                                                modifier = Modifier.size(14.dp)
                                            )
                                        }
                                    }
                                }
                            } else if (!isShortStream) {
                                // Di HP / Mobile: Tombol Fullscreen (Layar Penuh) khusus video reguler 16:9
                                Surface(
                                    onClick = {
                                        val activity = context as? Activity
                                        if (isPortrait) {
                                            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                                        } else {
                                            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                                        }
                                    },
                                    shape = RoundedCornerShape(50),
                                    color = Color.Black.copy(alpha = 0.5f),
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Box(
                                        modifier = Modifier.fillMaxSize(),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = if (isPortrait) Icons.Default.Fullscreen else Icons.Default.FullscreenExit,
                                            contentDescription = if (isPortrait) "Layar Penuh" else "Keluar Layar Penuh",
                                            tint = Color.White,
                                            modifier = Modifier.size(24.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    val seekbarSlider = @Composable {
                        if (isLiveStream && durationMs <= 0L) {
                            LinearProgressIndicator(
                                progress = { 1f },
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = Color.DarkGray,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = if (isMobileSplitView) 0.dp else 12.dp)
                                    .height(if (isMobileSplitView) 3.dp else 4.dp)
                                    .clip(RoundedCornerShape(2.dp))
                            )
                        } else {
                            val maxRange = durationMs.toFloat().coerceAtLeast(1f)
                            val sliderPos = (if (isSeeking) seekPositionMs else currentPositionMs)
                                .toFloat()
                                .coerceIn(0f, maxRange)
                            val bufferedFraction = (bufferedPositionMs.toFloat() / maxRange).coerceIn(0f, 1f)
                            // Slider Seekbar Waktu dengan track buffer abu-abu di belakang progress aktif.
                            // Di portrait split, tanpa offset dan tinggi slider dipadatkan
                            // (lihat Slider di bawah) agar track rapat di bawah baris
                            // durasi/fullscreen, bukan melayang jauh di bawahnya.
                            Box(
                                modifier = Modifier.fillMaxWidth(),
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = if (isMobileSplitView) 0.dp else 8.dp)
                                        .height(if (isMobileSplitView) 3.dp else (if (isTv) 6.dp else 4.dp))
                                        .clip(RoundedCornerShape(3.dp))
                                        .background(Color.White.copy(alpha = if (isTv) 0.28f else 0.18f))
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(bufferedFraction)
                                            .fillMaxHeight()
                                            .background(Color.White.copy(alpha = if (isTv) 0.50f else 0.42f))
                                    )
                                }
                                Slider(
                                    value = sliderPos,
                                    onValueChange = {
                                        isSeeking = true
                                        seekPositionMs = it.toLong()
                                    },
                                    onValueChangeFinished = {
                                        MediaPlaybackManager.seekTo(seekPositionMs)
                                        isSeeking = false
                                    },
                                    valueRange = 0f..maxRange,
                                    colors = SliderDefaults.colors(
                                        thumbColor = MaterialTheme.colorScheme.primary,
                                        activeTrackColor = MaterialTheme.colorScheme.primary,
                                        inactiveTrackColor = Color.Transparent
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        // Portrait split: padatkan tinggi slider bawaan
                                        // M3 (~44dp) menjadi 28dp agar tidak ada gap besar
                                        // antara baris durasi/fullscreen dan track.
                                        // TV & landscape tetap memakai tinggi bawaan.
                                        .then(if (isMobileSplitView) Modifier.height(28.dp) else Modifier)
                                        .focusProperties { canFocus = false }
                                )
                            }
                        }
                    }

                    if (isTv) {
                        seekbarSlider()
                        Spacer(modifier = Modifier.height(4.dp))
                        controlRow()
                    } else {
                        // Di Mobile view: baris durasi & tombol fullscreen di atas, slider di bawahnya tepat di garis pembatas video
                        controlRow()
                        seekbarSlider()
                    }
                }
                }
            }
        }

        // Garis progress tipis di batas bawah video saat kontrol sedang tidak aktif (khusus Mobile Split View)
        if (isMobileSplitView && !showControls && isPlaying && !isLoadingStream) {
            val maxRange = durationMs.toFloat().coerceAtLeast(1f)
            val progress = (currentPositionMs.toFloat() / maxRange).coerceIn(0f, 1f)
            val buffered = (bufferedPositionMs.toFloat() / maxRange).coerceIn(0f, 1f)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp)
                    .align(Alignment.BottomCenter)
                    .background(Color.White.copy(alpha = 0.2f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(buffered)
                        .fillMaxHeight()
                        .background(Color.White.copy(alpha = 0.35f))
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress)
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.primary)
                )
            }
        }

        // Indikator Hold Kiri/Kanan (Video Sebelumnya / Berikutnya)
        AnimatedVisibility(
            visible = longPressHint != null && !isInPictureInPictureMode && !isLoadingStream,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 24.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Color(0xCC181818),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
            ) {
                Text(
                    text = longPressHint ?: "",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
        }

        // 3. Popup Kecil Autoplay Video Berikutnya di Sisi Bawah (Muncul 5 detik sebelum selesai)
        AnimatedVisibility(
            visible = showAutoplayCountdown && nextVideo != null && !isInPictureInPictureMode && !isLoadingStream,
            enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            nextVideo?.let { targetNext ->
                LaunchedEffect(targetNext.id) {
                    delay(60)
                    try {
                        autoplayFocusRequester.requestFocus()
                    } catch (_: Exception) {
                    }
                }

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xEE181818),
                    border = BorderStroke(1.dp, Color(0xFF3A3A3A)),
                    shadowElevation = 10.dp,
                    modifier = Modifier
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .widthIn(max = 620.dp)
                        .fillMaxWidth()
                ) {
                    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                        val stackAutoplayButtons = maxWidth < 460.dp
                        Column(modifier = Modifier.fillMaxWidth()) {
                            if (stackAutoplayButtons) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .width(76.dp)
                                            .height(44.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Color.Black)
                                    ) {
                                        AsyncImage(
                                            model = targetNext.thumbnailUrl,
                                            contentDescription = targetNext.title,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Berikutnya dalam ${countdownSeconds}s",
                                            color = Color(0xFFFFD54F),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = targetNext.title,
                                            color = Color.White,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
                                        .focusGroup()
                                ) {
                                    Surface(
                                        onClick = {
                                            showAutoplayCountdown = false
                                            onVideoChange(targetNext)
                                        },
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 42.dp)
                                            .focusRequester(autoplayFocusRequester)
                                            .dpadFocusable(
                                                shape = RoundedCornerShape(8.dp),
                                                style = FocusStyle.CTA,
                                                onClick = {
                                                    showAutoplayCountdown = false
                                                    onVideoChange(targetNext)
                                                }
                                            )
                                    ) {
                                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                                            Text(
                                                text = "Putar",
                                                color = MaterialTheme.colorScheme.onPrimary,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }

                                    Surface(
                                        onClick = {
                                            autoplayDismissedForCurrentVideo = true
                                            showAutoplayCountdown = false
                                        },
                                        shape = RoundedCornerShape(8.dp),
                                        color = Color(0xFF333333),
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 42.dp)
                                            .dpadFocusable(
                                                shape = RoundedCornerShape(8.dp),
                                                style = FocusStyle.CTA,
                                                onClick = {
                                                    autoplayDismissedForCurrentVideo = true
                                                    showAutoplayCountdown = false
                                                }
                                            )
                                    ) {
                                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                                            Text(
                                                text = "Batal",
                                                color = Color.LightGray,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }
                                }
                            } else {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .width(88.dp)
                                            .height(50.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Color.Black)
                                    ) {
                                        AsyncImage(
                                            model = targetNext.thumbnailUrl,
                                            contentDescription = targetNext.title,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }

                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Berikutnya dalam ${countdownSeconds}s",
                                            color = Color(0xFFFFD54F),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = targetNext.title,
                                            color = Color.White,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }

                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.focusGroup()
                                    ) {
                                        Surface(
                                            onClick = {
                                                showAutoplayCountdown = false
                                                onVideoChange(targetNext)
                                            },
                                            shape = RoundedCornerShape(8.dp),
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier
                                                .focusRequester(autoplayFocusRequester)
                                                .dpadFocusable(
                                                    shape = RoundedCornerShape(8.dp),
                                                    style = FocusStyle.CTA,
                                                    onClick = {
                                                        showAutoplayCountdown = false
                                                        onVideoChange(targetNext)
                                                    }
                                                )
                                        ) {
                                            Text(
                                                text = "Putar",
                                                color = MaterialTheme.colorScheme.onPrimary,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                softWrap = false,
                                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                                            )
                                        }

                                        Surface(
                                            onClick = {
                                                autoplayDismissedForCurrentVideo = true
                                                showAutoplayCountdown = false
                                            },
                                            shape = RoundedCornerShape(8.dp),
                                            color = Color(0xFF333333),
                                            modifier = Modifier.dpadFocusable(
                                                shape = RoundedCornerShape(8.dp),
                                                style = FocusStyle.CTA,
                                                onClick = {
                                                    autoplayDismissedForCurrentVideo = true
                                                    showAutoplayCountdown = false
                                                }
                                            )
                                        ) {
                                            Text(
                                                text = "Batal",
                                                color = Color.LightGray,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                softWrap = false,
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                            )
                                        }
                                    }
                                }
                            }

                            // Indikator hitung mundur 5 detik
                            LinearProgressIndicator(
                                progress = { (countdownSeconds / 5f).coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(3.dp)
                                    .clip(RoundedCornerShape(bottomStart = 14.dp, bottomEnd = 14.dp)),
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = Color(0xFF2A2A2A)
                            )
                        }
                    }
                }
            }
        }

        // 4. Panel Rekomendasi Video Ringkas di Sisi Bawah (D-Pad Down / Swipe di TV & Fullscreen)
        AnimatedVisibility(
            visible = !isMobileSplitView && showRecommendations && recommendations.isNotEmpty() && !isInPictureInPictureMode && !isLoadingStream,
            enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            LaunchedEffect(Unit) {
                delay(60)
                try {
                    firstRecFocusRequester.requestFocus()
                } catch (_: Exception) {
                }
            }

            Surface(
                color = Color(0xE6141414),
                shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(vertical = 10.dp)
                ) {
                    // Header Rekomendasi
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.VideoLibrary,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Rekomendasi Video Lainnya (Tekan Atas untuk tutup)",
                                style = MaterialTheme.typography.titleSmall.copy(
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold
                                )
                            )
                        }

                        IconButton(
                            onClick = { showRecommendations = false },
                            modifier = Modifier
                                .size(32.dp)
                                .focusProperties { canFocus = false }
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Tutup Rekomendasi",
                                tint = Color.LightGray,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // Horizontal Carousel Rekomendasi Video
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusGroup()
                            .onPreviewKeyEvent { keyEvent ->
                                // Tekan Panah Atas mentok -> tutup menu rekomendasi & kembalikan fokus ke Video
                                if (keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_DOWN &&
                                    keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_UP
                                ) {
                                    showRecommendations = false
                                    true
                                } else {
                                    false
                                }
                            }
                    ) {
                        itemsIndexed(recommendations, key = { _, item -> item.id }) { index, video ->
                            Card(
                                onClick = {
                                    showRecommendations = false
                                    onVideoChange(video)
                                },
                                shape = RoundedCornerShape(10.dp),
                                colors = CardDefaults.cardColors(containerColor = Color(0xFF242424)),
                                modifier = Modifier
                                    .width(176.dp)
                                    .then(
                                        if (index == 0) Modifier.focusRequester(firstRecFocusRequester)
                                        else Modifier
                                    )
                                    .dpadFocusable(
                                        shape = RoundedCornerShape(10.dp),
                                        onClick = {
                                            showRecommendations = false
                                            onVideoChange(video)
                                        }
                                    )
                            ) {
                                Column {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .aspectRatio(16f / 9f)
                                    ) {
                                        AsyncImage(
                                            model = video.thumbnailUrl,
                                            contentDescription = video.title,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )

                                        // Badge Kategori & Resolusi
                                        Surface(
                                            shape = RoundedCornerShape(4.dp),
                                            color = Color.Black.copy(alpha = 0.75f),
                                            modifier = Modifier
                                                .align(Alignment.BottomEnd)
                                                .padding(6.dp)
                                        ) {
                                            Text(
                                                text = video.resolution,
                                                color = Color.White,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                                            )
                                        }
                                    }

                                    Column(modifier = Modifier.padding(10.dp)) {
                                        Text(
                                            text = video.title,
                                            color = Color.White,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 13.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = video.category,
                                                color = Color.LightGray,
                                                fontSize = 11.sp
                                            )
                                            if (video.playCount > 0) {
                                                Text(
                                                    text = "Putar ${video.playCount}x",
                                                    color = Color(0xFFFF9800),
                                                    fontSize = 11.sp
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4b. Scrim penutup menu atas khusus mode HP Fullscreen: tap di mana saja di area layar/video akan menutup menu
        if (!isMobileSplitView && showTopMenu && !isTv && !isInPictureInPictureMode) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .pointerInput(Unit) {
                        detectTapGestures {
                            showTopMenu = false
                        }
                    }
            )
        }

        // 5. Menu Atas Pemutar Video (D-Pad UP / Fullscreen): Ke Channel Utama & Ganti Resolusi (khusus stream online)
        AnimatedVisibility(
            visible = !isMobileSplitView && showTopMenu && !isInPictureInPictureMode && !isLoadingStream,
            enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            var isChannelFocused by remember { mutableStateOf(false) }
            var isQualityFocused by remember { mutableStateOf(false) }
            val hasQualityOptions = isRemoteStream && streamQualityOptions.isNotEmpty()
            val activeResLabel = activeStreamQuality?.label ?: currentVideo.resolution

            LaunchedEffect(Unit) {
                delay(60)
                try {
                    topMenuChannelFocusRequester.requestFocus()
                } catch (_: Exception) {
                }
            }

            if (isTv) {
                // TV Glassmorphic "Pengaturan Pemutar" panel matching reference design
                Surface(
                    color = Color(0xF5F6F8FB),
                    shape = RoundedCornerShape(24.dp),
                    shadowElevation = 16.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 32.dp, vertical = 20.dp)
                        .focusGroup()
                        .onPreviewKeyEvent { keyEvent ->
                            if (keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_DOWN &&
                                keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_BACK
                            ) {
                                showTopMenu = false
                                true
                            } else {
                                false
                            }
                        }
                ) {
                    var showResChoices by remember { mutableStateOf(false) }
                    val boostActive = audioBoostLevel != AudioBoostLevel.OFF
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Tune,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = "Pengaturan Pemutar",
                                    color = Color(0xFF111827),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 18.sp
                                )
                            }
                            Text(
                                text = "⌄ Tekan Bawah untuk kembali",
                                color = Color(0xFF6B7280),
                                fontSize = 12.sp
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            TvSettingsTile(
                                icon = Icons.Default.Settings,
                                label = "Resolusi",
                                value = activeResLabel.ifBlank { "Auto" },
                                modifier = Modifier
                                    .weight(1f)
                                    .focusRequester(topMenuChannelFocusRequester),
                                onClick = { showResChoices = !showResChoices }
                            )
                            TvSettingsTile(
                                icon = Icons.AutoMirrored.Filled.VolumeUp,
                                label = "Audio Boost",
                                value = if (!boostActive) "Normal" else audioBoostLevel.shortLabel,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    val all = AudioBoostLevel.entries
                                    val next = all[(all.indexOf(audioBoostLevel) + 1) % all.size]
                                    onAudioBoostChange?.invoke(next)
                                }
                            )
                            TvSettingsTile(
                                icon = Icons.Default.Tune,
                                label = "Filter Gambar",
                                value = projectorVideoMode.label,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    val all = ProjectorVideoMode.entries
                                    val next = all[(all.indexOf(projectorVideoMode) + 1) % all.size]
                                    onProjectorVideoModeChange?.invoke(next)
                                }
                            )
                        }

                        if (showResChoices) {
                            if (hasQualityOptions) {
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    items(streamQualityOptions) { option ->
                                        val isActive = option.height == activeStreamQuality?.height &&
                                            option.label == activeStreamQuality?.label
                                        TvResolutionChip(
                                            label = option.label,
                                            selected = isActive,
                                            onClick = {
                                                MediaPlaybackManager.selectStreamQuality(option)
                                                showResChoices = false
                                            }
                                        )
                                    }
                                }
                            } else {
                                Text(
                                    text = "Hanya resolusi ${activeResLabel.ifBlank { "saat ini" }} yang tersedia untuk video ini.",
                                    color = Color(0xFF475569),
                                    fontSize = 12.sp
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            val isDownloaded = !isRemoteStream || !currentVideo.localFilePath.startsWith("http")
                            TvSettingsTile(
                                icon = if (isDownloaded) Icons.Default.Check else Icons.Default.Download,
                                label = "Unduhan",
                                value = if (isDownloaded) "Tersimpan" else "Download",
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    if (!isDownloaded && isRemoteStream) {
                                        onTriggerDownload?.invoke()
                                    }
                                    showTopMenu = false
                                }
                            )
                            TvSettingsTile(
                                icon = Icons.Default.Autorenew,
                                label = "Autoplay",
                                value = if (isAutoplayEnabled) "Aktif" else "Nonaktif",
                                badge = if (isAutoplayEnabled) "ON" else "OFF",
                                modifier = Modifier.weight(1f),
                                onClick = { MediaPlaybackManager.setAutoplayEnabled(!isAutoplayEnabled) }
                            )
                            TvSettingsTile(
                                icon = Icons.Default.Close,
                                label = "Tutup Menu",
                                value = "Kembali ke video",
                                modifier = Modifier.weight(1f),
                                onClick = { showTopMenu = false }
                            )
                        }
                    }
                }
            } else {
            Surface(
                color = Color(0xF2161616),
                shape = RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusGroup()
                    .onPreviewKeyEvent { keyEvent ->
                        if (keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_DOWN &&
                            keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                        ) {
                            if (!hasQualityOptions || isQualityFocused) {
                                showTopMenu = false
                                true
                            } else if (isChannelFocused) {
                                try {
                                    topMenuQualityFocusRequester.requestFocus()
                                } catch (_: Exception) {
                                    showTopMenu = false
                                }
                                true
                            } else {
                                showTopMenu = false
                                true
                            }
                        } else if (hasQualityOptions &&
                            isQualityFocused &&
                            keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_DOWN &&
                            keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_UP
                        ) {
                            try {
                                topMenuChannelFocusRequester.requestFocus()
                            } catch (_: Exception) {
                            }
                            true
                        } else {
                            false
                        }
                    }
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .weight(1f)
                                .onFocusChanged { isChannelFocused = it.hasFocus }
                                .focusGroup()
                        ) {
                            item {
                                Surface(
                                    onClick = {
                                        showTopMenu = false
                                        MediaPlaybackManager.stopAndClear(context)
                                        onOpenChannel?.invoke(activeChannelId, currentVideo.author, currentVideo.videoId)
                                    },
                                    shape = RoundedCornerShape(50),
                                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.9f),
                                    modifier = Modifier
                                        .height(36.dp)
                                        .focusRequester(topMenuChannelFocusRequester)
                                        .dpadFocusable(
                                            shape = RoundedCornerShape(50),
                                            style = FocusStyle.PILL,
                                            onClick = {
                                                showTopMenu = false
                                                MediaPlaybackManager.stopAndClear(context)
                                                onOpenChannel?.invoke(activeChannelId, currentVideo.author, currentVideo.videoId)
                                            }
                                        )
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.AccountCircle,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = currentVideo.author.ifBlank { "Ke Channel Utama" },
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }

                            if (onAudioBoostChange != null) {
                                item {
                                    val boostActive = audioBoostLevel != AudioBoostLevel.OFF
                                    PlayerTopActionPill(
                                        icon = Icons.AutoMirrored.Filled.VolumeUp,
                                        label = if (!boostActive) "Boost: OFF" else "Boost: ${audioBoostLevel.shortLabel}",
                                        containerColor = if (boostActive) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                        isActive = boostActive,
                                        activeColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                        onClick = {
                                            onAudioBoostChange(audioBoostLevel.next())
                                        }
                                    )
                                }
                            }

                            if (onProjectorVideoModeChange != null) {
                                item {
                                    val nextMode = when (projectorVideoMode) {
                                        ProjectorVideoMode.NORMAL -> ProjectorVideoMode.BRIGHT
                                        ProjectorVideoMode.BRIGHT -> ProjectorVideoMode.PROJECTOR
                                        ProjectorVideoMode.PROJECTOR -> ProjectorVideoMode.NORMAL
                                    }
                                    PlayerTopActionPill(
                                        icon = Icons.Default.Tune,
                                        label = "Gambar: ${projectorVideoMode.label}",
                                        containerColor = if (projectorVideoMode == ProjectorVideoMode.NORMAL) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f) else MaterialTheme.colorScheme.primaryContainer,
                                        isActive = projectorVideoMode != ProjectorVideoMode.NORMAL,
                                        activeColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                        onClick = { onProjectorVideoModeChange(nextMode) }
                                    )
                                }
                            }

                            item {
                                val autoPlayActive = isAutoplayEnabled
                                PlayerTopActionPill(
                                    icon = Icons.Default.Autorenew,
                                    label = if (isAutoplayEnabled) "Autoplay: ON" else "Autoplay: OFF",
                                    containerColor = if (isAutoplayEnabled) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                    isActive = autoPlayActive,
                                    activeColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    onClick = {
                                        MediaPlaybackManager.setAutoplayEnabled(!isAutoplayEnabled)
                                    }
                                )
                            }

                            if (onTriggerDownload != null) {
                                item {
                                    PlayerTopActionPill(
                                        icon = Icons.Default.Download,
                                        label = "Download",
                                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                        onClick = {
                                            showTopMenu = false
                                            onTriggerDownload()
                                        }
                                    )
                                }
                            }

                            if (!isTv) {
                                item {
                                    IconButton(
                                        onClick = { showTopMenu = false },
                                        modifier = Modifier.size(34.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "Tutup Menu",
                                            tint = Color.LightGray,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }

                        if (isTv) {
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "Tekan Bawah untuk kembali ke video",
                                color = Color.Gray,
                                fontSize = 11.sp
                            )
                        }
                    }

                    // Opsi Ganti Resolusi Video hanya untuk stream YouTube online (video offline sesuai file unduhan)
                    if (hasQualityOptions) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "Resolusi Video (Sedang diputar: $activeResLabel)",
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )

                            // Material 3 Expressive Segmented Capsule Bar (Pill Toolbar)
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                modifier = Modifier.wrapContentWidth()
                            ) {
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .padding(3.dp)
                                        .focusGroup()
                                ) {
                                    itemsIndexed(streamQualityOptions) { index, option ->
                                        val isCurrentRes = activeStreamQuality?.height == option.height ||
                                            (activeStreamQuality == null && activeResLabel.startsWith(option.label))
                                        val isFirstOrCurrent = (activeStreamQuality?.height == option.height) ||
                                            (activeStreamQuality == null && index == 0)

                                        Surface(
                                            onClick = {
                                                if (!isCurrentRes) {
                                                    onSelectStreamQuality?.invoke(option)
                                                }
                                                showTopMenu = false
                                            },
                                            shape = RoundedCornerShape(50),
                                            color = if (isCurrentRes) MaterialTheme.colorScheme.primary else Color.Transparent,
                                            contentColor = if (isCurrentRes) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier
                                                .then(
                                                    if (isFirstOrCurrent) Modifier.focusRequester(topMenuQualityFocusRequester)
                                                    else Modifier
                                                )
                                                .onFocusChanged { focusState ->
                                                    if (focusState.isFocused) {
                                                        isQualityFocused = true
                                                    } else if (!focusState.hasFocus) {
                                                        isQualityFocused = false
                                                    }
                                                }
                                                .dpadFocusable(
                                                    shape = RoundedCornerShape(50),
                                                    style = FocusStyle.PILL,
                                                    onClick = {
                                                        if (!isCurrentRes) {
                                                            onSelectStreamQuality?.invoke(option)
                                                        }
                                                        showTopMenu = false
                                                    }
                                                )
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp)
                                            ) {
                                                if (isCurrentRes) {
                                                    Icon(
                                                        imageVector = Icons.Default.Check,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.onPrimary,
                                                        modifier = Modifier.size(13.dp)
                                                    )
                                                    Spacer(modifier = Modifier.width(4.dp))
                                                }
                                                Text(
                                                    text = if (isCurrentRes) "${option.label} • Aktif" else option.label,
                                                    color = if (isCurrentRes) MaterialTheme.colorScheme.onPrimary else Color.White.copy(alpha = 0.85f),
                                                    fontSize = 12.sp,
                                                    fontWeight = if (isCurrentRes) FontWeight.Bold else FontWeight.Medium
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
            }
    }

        if (isMobileSplitView) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .padding(top = playerHeightDp)
                    .background(MaterialTheme.colorScheme.background)
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
                ) {
                // Judul Video
                item {
                    Text(
                        text = currentVideo.title,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 17.sp,
                            lineHeight = 22.sp
                        ),
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                }

                // Baris Channel & Subscribe
                item {
                    val targetChannelId = activeChannelId?.ifBlank { null } ?: currentVideo.author
                    val isSubscribed = subscriptions.any {
                        it.channelId == targetChannelId || it.channelName.equals(currentVideo.author, ignoreCase = true)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    if (targetChannelId.isNotBlank()) {
                                        onOpenChannel?.invoke(targetChannelId, currentVideo.author, currentVideo.videoId)
                                    }
                                }
                                .padding(vertical = 4.dp, horizontal = 2.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = currentVideo.author.take(1).uppercase(),
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp
                                )
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = currentVideo.author.ifBlank { "YouTube" },
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onBackground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (isSubscribed) "Langganan aktif" else "Ketuk untuk buka channel",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 11.sp
                                )
                            }
                        }

                        Button(
                            onClick = {
                                coroutineScope.launch {
                                    if (isSubscribed) {
                                        channelDao.unsubscribe(targetChannelId)
                                        Toast.makeText(context, "Batal berlangganan ${currentVideo.author}", Toast.LENGTH_SHORT).show()
                                    } else {
                                        channelDao.subscribe(
                                            SubscribedChannelEntity(
                                                channelId = targetChannelId,
                                                channelName = currentVideo.author
                                            )
                                        )
                                        Toast.makeText(context, "Berlangganan ${currentVideo.author}", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isSubscribed) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.primary,
                                contentColor = if (isSubscribed) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onPrimary
                            ),
                            shape = RoundedCornerShape(50),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = if (isSubscribed) "Disubscribe" else "Langganan",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                }

                // Tombol Aksi: Download, Bagikan, Kualitas
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            onClick = {
                                onTriggerDownload?.invoke()
                                Toast.makeText(context, "Mulai mengunduh...", Toast.LENGTH_SHORT).show()
                            },
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Download,
                                    contentDescription = "Download",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Download",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Surface(
                            onClick = {
                                val shareUrl = if (currentVideo.originalUrl.isNotBlank()) {
                                    currentVideo.originalUrl
                                } else {
                                    "https://www.youtube.com/watch?v=${currentVideo.videoId}"
                                }
                                val sendIntent = Intent().apply {
                                    action = Intent.ACTION_SEND
                                    putExtra(Intent.EXTRA_TEXT, "${currentVideo.title}\n$shareUrl")
                                    type = "text/plain"
                                }
                                context.startActivity(Intent.createChooser(sendIntent, "Bagikan video"))
                            },
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Share,
                                    contentDescription = "Bagikan",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Bagikan",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Surface(
                            onClick = {
                                showMobileQualityMenu = !showMobileQualityMenu
                            },
                            shape = RoundedCornerShape(50),
                            color = if (showMobileQualityMenu) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Tune,
                                    contentDescription = "Kualitas",
                                    tint = if (showMobileQualityMenu) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = activeStreamQuality?.label ?: currentVideo.resolution.ifBlank { "Kualitas" },
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (showMobileQualityMenu) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    // Panel Pengaturan Kualitas & Audio di Bawah Tombol Aksi (Khusus Mobile Split View)
                    AnimatedVisibility(
                        visible = showMobileQualityMenu,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 10.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .padding(12.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Tune,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Resolusi Video (${activeStreamQuality?.label ?: currentVideo.resolution.ifBlank { "360p" }})",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            if (streamQualityOptions.isNotEmpty()) {
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    items(streamQualityOptions) { option ->
                                        val isCurrent = option.label == (activeStreamQuality?.label ?: currentVideo.resolution)
                                        Surface(
                                            onClick = {
                                                onSelectStreamQuality?.invoke(option)
                                                showMobileQualityMenu = false
                                            },
                                            shape = RoundedCornerShape(50),
                                            color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerLowest,
                                            border = if (isCurrent) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                            ) {
                                                if (isCurrent) {
                                                    Icon(
                                                        imageVector = Icons.Default.Check,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.onPrimary,
                                                        modifier = Modifier.size(13.dp)
                                                    )
                                                    Spacer(modifier = Modifier.width(4.dp))
                                                }
                                                Text(
                                                    text = if (isCurrent) "${option.label} • Aktif" else option.label,
                                                    fontSize = 12.sp,
                                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                                    color = if (isCurrent) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                                                )
                                            }
                                        }
                                    }
                                }
                            } else {
                                Text(
                                    text = "Sedang mengambil opsi resolusi lengkap...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            Spacer(modifier = Modifier.height(12.dp))
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            Spacer(modifier = Modifier.height(10.dp))

                            // Penguat Suara & Autoplay
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Penguat Suara (Audio Boost)",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                items(AudioBoostLevel.entries) { level ->
                                    val isCurrent = level == audioBoostLevel
                                    Surface(
                                        onClick = {
                                            onAudioBoostChange?.invoke(level)
                                        },
                                        shape = RoundedCornerShape(50),
                                        color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerLowest,
                                        border = if (isCurrent) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                    ) {
                                        Text(
                                            text = level.label,
                                            fontSize = 12.sp,
                                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                            color = if (isCurrent) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    Spacer(modifier = Modifier.height(14.dp))
                }

                // Rekomendasi Video
                if (recommendations.isNotEmpty()) {
                    item {
                        Text(
                            text = "Video Terkait",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                    }

                    items(recommendations, key = { it.id }) { rec ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onVideoChange(rec) }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(120.dp)
                                    .aspectRatio(16f / 9f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color.DarkGray)
                            ) {
                                AsyncImage(
                                    model = rec.thumbnailUrl,
                                    contentDescription = rec.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                                if (rec.durationSeconds > 0) {
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = Color.Black.copy(alpha = 0.8f),
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .padding(4.dp)
                                    ) {
                                        Text(
                                            text = formatTimeMs(rec.durationSeconds * 1000),
                                            color = Color.White,
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.width(12.dp))

                            Column(
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = rec.title,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 13.sp,
                                        lineHeight = 17.sp
                                    ),
                                    color = MaterialTheme.colorScheme.onBackground,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = rec.author.ifBlank { "YouTube" },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    item {
                        Spacer(modifier = Modifier.height(100.dp))
                    }
                }
            }
        }
    }
}
}

@Composable
private fun PlayerTopActionPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    containerColor: Color,
    onClick: () -> Unit,
    isActive: Boolean = false,
    activeColor: Color = MaterialTheme.colorScheme.primary
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = containerColor,
        modifier = Modifier
            .height(36.dp)
            .dpadFocusable(
                shape = RoundedCornerShape(50),
                style = FocusStyle.PILL,
                onClick = onClick
            )
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (isActive) activeColor else Color.White,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = label,
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun TvSettingsTile(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    value: String,
    badge: String? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var isFocused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(16.dp)
    val bgColor = if (isFocused) Color(0xFF1A202C) else Color.White
    val borderColor = if (isFocused) MaterialTheme.colorScheme.primary else Color(0xFFE2E8F0)
    val borderWidth = if (isFocused) 2.dp else 1.dp
    val titleColor = if (isFocused) Color(0xFF94A3B8) else Color(0xFF64748B)
    val valueColor = if (isFocused) Color.White else Color(0xFF111827)
    val iconBg = if (isFocused) MaterialTheme.colorScheme.primary else Color(0xFFEEF2F7)
    val iconTint = if (isFocused) MaterialTheme.colorScheme.onPrimary else Color(0xFF334155)

    Surface(
        onClick = onClick,
        shape = shape,
        color = bgColor,
        border = BorderStroke(borderWidth, borderColor),
        shadowElevation = if (isFocused) 6.dp else 2.dp,
        modifier = modifier
            .onFocusChanged { isFocused = it.isFocused }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .background(iconBg, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = iconTint,
                    modifier = Modifier.size(18.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    color = titleColor,
                    fontSize = 11.sp,
                    maxLines = 1
                )
                Text(
                    text = value,
                    color = valueColor,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!badge.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (badge == "ON") MaterialTheme.colorScheme.primary else Color(0xFFE2E8F0)
                ) {
                    Text(
                        text = badge,
                        color = if (badge == "ON") MaterialTheme.colorScheme.onPrimary else Color(0xFF475569),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun TvResolutionChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    var isFocused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    val bgColor = when {
        selected -> Color(0xFF1A202C)
        isFocused -> Color(0xFFE2E8F0)
        else -> Color.White
    }
    val borderColor = when {
        isFocused -> MaterialTheme.colorScheme.primary
        selected -> MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
        else -> Color(0xFFE2E8F0)
    }
    Surface(
        onClick = onClick,
        shape = shape,
        color = bgColor,
        border = BorderStroke(if (isFocused) 2.dp else 1.dp, borderColor),
        modifier = Modifier.onFocusChanged { isFocused = it.isFocused }
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
            Text(
                text = label,
                color = if (selected) Color.White else Color(0xFF111827),
                fontSize = 12.sp,
                fontWeight = if (selected || isFocused) FontWeight.Bold else FontWeight.Medium
            )
        }
    }
}

/**
 * Format milidetik ke representasi string MM:SS atau HH:MM:SS
 */
private fun formatTimeMs(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        String.format("%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format("%02d:%02d", minutes, seconds)
    }
}
