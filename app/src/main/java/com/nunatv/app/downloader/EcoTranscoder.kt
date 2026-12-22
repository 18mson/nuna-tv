package com.nunatv.app.downloader

import android.content.Context
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Presentation
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.TransformationRequest
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.nunatv.app.util.DebugLogStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume

/**
 * Transcode file MP4 hasil unduhan/muxing menjadi versi "Sedang Hemat":
 * video diturunkan ke [targetHeight] (bila sumbernya lebih tinggi), lalu
 * di-encode ulang dengan bitrate yang ditargetkan, sehingga ukuran file
 * akhir mendekati ukuran preset Rendah pada durasi yang sama. Codec modern
 * HEVC dipakai lebih dulu bila perangkat punya encoder HEVC hardware
 * (kualitas per-bit lebih baik daripada H.264); kegagalan codec mana pun
 * otomatis jatuh ke H.264. Audio selalu AAC (Opus tidak bisa di-mux MP4
 * oleh MediaMuxer Android).
 *
 * Memakai Media3 Transformer (decode → scale → encode → mux) agar tidak perlu
 * membawa FFmpeg. Semua kegagalan dilaporkan sebagai `false`; pemanggil wajib
 * menyediakan fallback memakai file sumber apa adanya.
 *
 * Sebagian encoder (software emulator, beberapa chipset TV) mengabaikan
 * bitrate rendah yang diminta dan hasilnya overshoot jauh. Karena itu hasil
 * percobaan pertama diukur; bila bitrate aktual >12% di atas target, encode
 * diulang sekali dengan bitrate video yang diskalakan turun proporsional.
 */
object EcoTranscoder {

    private const val TAG = "EcoTranscoder"
    private const val MAX_ATTEMPTS = 2
    private const val MIN_CORRECTED_VIDEO_KBPS = 64

    suspend fun transcode(
        context: Context,
        input: File,
        output: File,
        targetHeight: Int,
        videoBitrateKbps: Int,
        audioBitrateKbps: Int,
        onProgress: (Float) -> Unit = {}
    ): Boolean {
        if (!input.exists() || input.length() == 0L) return false
        if (videoBitrateKbps <= 0) return false
        if (output.exists()) output.delete()

        val appContext = context.applicationContext
        val (sourceHeight, durationSec) = withContext(Dispatchers.IO) { probeMediaInfo(input) }
        DebugLogStore.d(
            TAG,
            "Transcode ${input.name} (${input.length()} b, sumber ~${sourceHeight}p/${durationSec}s) " +
                "-> ${output.name} maks ${targetHeight}p @${videoBitrateKbps}k video/${audioBitrateKbps}k audio"
        )

        val effects = if (sourceHeight > targetHeight) {
            Effects(emptyList(), listOf(Presentation.createForHeight(targetHeight)))
        } else {
            Effects.EMPTY
        }

        // Codec modern (HEVC) lebih dulu bila encodernya tersedia; kegagalan
        // pada satu codec tidak menggagalkan total — dicoba codec berikutnya.
        val videoMimeCandidates = buildList {
            if (hasPreferredHevcEncoder()) add(MimeTypes.VIDEO_H265)
            add(MimeTypes.VIDEO_H264)
        }
        DebugLogStore.d(TAG, "Urutan codec video yang dicoba: $videoMimeCandidates")
        for ((index, mimeType) in videoMimeCandidates.withIndex()) {
            if (output.exists()) output.delete()
            val ok = runWithCorrection(
                appContext = appContext,
                input = input,
                output = output,
                effects = effects,
                videoMimeType = mimeType,
                targetHeight = targetHeight,
                videoBitrateKbps = videoBitrateKbps,
                audioBitrateKbps = audioBitrateKbps,
                durationSec = durationSec,
                onProgress = onProgress
            )
            if (ok) return true
            DebugLogStore.d(
                TAG,
                "Codec $mimeType gagal" +
                    if (index < videoMimeCandidates.lastIndex) ", coba codec berikutnya" else ", menyerah"
            )
        }
        return false
    }

    /** Satu rangkaian encode dengan loop koreksi bitrate untuk satu codec. */
    private suspend fun runWithCorrection(
        appContext: Context,
        input: File,
        output: File,
        effects: Effects,
        videoMimeType: String,
        targetHeight: Int,
        videoBitrateKbps: Int,
        audioBitrateKbps: Int,
        durationSec: Long,
        onProgress: (Float) -> Unit
    ): Boolean {
        var attemptVideoKbps = videoBitrateKbps
        var attempt = 0
        while (true) {
            val ok = runAttempt(
                appContext = appContext,
                input = input,
                output = output,
                effects = effects,
                videoMimeType = videoMimeType,
                targetHeight = targetHeight,
                videoBitrateKbps = attemptVideoKbps,
                audioBitrateKbps = audioBitrateKbps,
                onProgress = onProgress
            )
            if (!ok) return false

            // Penjaga resolusi: encoder fallback Media3 bisa diam-diam
            // menurunkan tinggi output (mis. HEVC software hanya mampu 288p).
            // Hasil di bawah target ditolak agar codec berikutnya (H.264 480p)
            // yang dipakai — janji Sedang Hemat adalah 480p.
            val (outHeight, _) = withContext(Dispatchers.IO) { probeMediaInfo(output) }
            if (outHeight in 1 until targetHeight) {
                DebugLogStore.d(
                    TAG,
                    "Hasil $videoMimeType hanya ${outHeight}p (< target ${targetHeight}p), codec ini ditolak"
                )
                if (output.exists()) output.delete()
                return false
            }

            if (attempt >= MAX_ATTEMPTS - 1) return true

            val actualKbps = if (durationSec > 0L) {
                ((output.length() * 8L) / durationSec / 1000L).toInt()
            } else {
                0
            }
            val targetTotalKbps = attemptVideoKbps + audioBitrateKbps
            if (actualKbps <= 0 || actualKbps <= (targetTotalKbps * 1.12f).toInt()) return true

            val correctedKbps = (attemptVideoKbps * targetTotalKbps.toFloat() / actualKbps.toFloat())
                .toInt()
                .coerceAtLeast(MIN_CORRECTED_VIDEO_KBPS)
            if (correctedKbps >= attemptVideoKbps) return true
            DebugLogStore.d(
                TAG,
                "Percobaan ${attempt + 1} ($videoMimeType): aktual ${actualKbps}kbps > target ${targetTotalKbps}kbps, " +
                    "encode ulang @${correctedKbps}k video"
            )
            if (output.exists()) output.delete()
            attemptVideoKbps = correctedKbps
            attempt++
        }
    }

    /**
     * HEVC hanya dipakai bila perangkat punya encoder HEVC hardware (proxy
     * yang baik untuk dukungan decode HEVC di perangkat yang sama); encoder
     * HEVC software-only diabaikan kecuali di emulator untuk pengujian.
     */
    private fun hasPreferredHevcEncoder(): Boolean {
        return try {
            val hevcEncoders = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.filter { info ->
                info.isEncoder && info.supportedTypes.any { it.equals(MimeTypes.VIDEO_H265, ignoreCase = true) }
            }
            if (hevcEncoders.isEmpty()) {
                false
            } else if (isEmulator()) {
                true
            } else if (Build.VERSION.SDK_INT >= 29) {
                hevcEncoders.any { it.isHardwareAccelerated }
            } else {
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun isEmulator(): Boolean {
        val fingerprint = Build.FINGERPRINT.lowercase()
        val model = Build.MODEL.lowercase()
        return fingerprint.contains("generic") ||
            fingerprint.contains("emulator") ||
            fingerprint.contains("emu64") ||
            model.contains("emulator") ||
            model.contains("sdk_gphone") ||
            model.contains("sdk_google") ||
            Build.HARDWARE == "goldfish" ||
            Build.HARDWARE == "ranchu" ||
            Build.MANUFACTURER.contains("Genymotion", ignoreCase = true) ||
            Build.BRAND.startsWith("generic", ignoreCase = true)
    }

    private suspend fun runAttempt(
        appContext: Context,
        input: File,
        output: File,
        effects: Effects,
        videoMimeType: String,
        targetHeight: Int,
        videoBitrateKbps: Int,
        audioBitrateKbps: Int,
        onProgress: (Float) -> Unit
    ): Boolean = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            lateinit var transformer: Transformer
            transformer = Transformer.Builder(appContext)
                .setVideoMimeType(videoMimeType)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setEncoderFactory(
                    DefaultEncoderFactory.Builder(appContext)
                        .setRequestedVideoEncoderSettings(
                            VideoEncoderSettings.Builder()
                                .setBitrate(videoBitrateKbps * 1000)
                                .setiFrameIntervalSeconds(2f)
                                .build()
                        )
                        .setRequestedAudioEncoderSettings(
                            AudioEncoderSettings.Builder()
                                .setBitrate(audioBitrateKbps.coerceAtLeast(32) * 1000)
                                .build()
                        )
                        .build()
                )
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        val ok = output.exists() && output.length() > 0L
                        DebugLogStore.d(TAG, "Transcode selesai: ${output.name} (${output.length()} b) ok=$ok")
                        if (cont.isActive) cont.resume(ok)
                    }

                    override fun onFallbackApplied(
                        composition: Composition,
                        originalRequest: TransformationRequest,
                        fallbackRequest: TransformationRequest
                    ) {
                        DebugLogStore.d(
                            TAG,
                            "Encoder fallback diterapkan: $originalRequest -> $fallbackRequest"
                        )
                        // Fallback yang menurunkan resolusi di bawah target atau
                        // mengganti codec dicatat di sini; keputusan menolak
                        // hasilnya diambil setelah encode selesai (runWithCorrection
                        // memeriksa tinggi output). JANGAN cancel() dari callback
                        // ini: di Media3 cancel() di dalam onFallbackApplied
                        // dapat menggantung tanpa memicu onError.
                        val heightFallback = fallbackRequest.outputHeight in 1 until targetHeight
                        val mimeFallback = fallbackRequest.videoMimeType != videoMimeType
                        if (heightFallback || mimeFallback) {
                            DebugLogStore.d(
                                TAG,
                                "Fallback menurunkan kualitas (height=${fallbackRequest.outputHeight}, " +
                                    "mime=${fallbackRequest.videoMimeType}); hasil codec $videoMimeType akan ditolak"
                            )
                        }
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exception: ExportException
                    ) {
                        Log.w(TAG, "Transcode gagal: ${exception.message}", exception)
                        DebugLogStore.d(TAG, "Transcode gagal untuk ${input.name}: ${exception.message}")
                        if (cont.isActive) cont.resume(false)
                    }
                })
                .build()

            val pollJob = launch {
                while (cont.isActive) {
                    val holder = ProgressHolder()
                    val state = transformer.getProgress(holder)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress(holder.progress.coerceIn(0, 100) / 100f)
                    }
                    delay(500L)
                }
            }
            cont.invokeOnCancellation {
                pollJob.cancel()
                try {
                    transformer.cancel()
                } catch (_: Exception) {
                }
            }

            try {
                val edited = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(input)))
                    .setEffects(effects)
                    .build()
                transformer.start(edited, output.absolutePath)
            } catch (e: Exception) {
                Log.w(TAG, "Transcode tidak bisa dimulai: ${e.message}", e)
                pollJob.cancel()
                if (cont.isActive) cont.resume(false)
            }
        }
    }

    /** (tinggi video, durasi detik) dari track video; komponen 0 bila tidak terbaca. */
    private fun probeMediaInfo(file: File): Pair<Int, Long> {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            var height = 0
            var durationSec = 0L
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) {
                    height = format.getInteger(MediaFormat.KEY_HEIGHT)
                    if (format.containsKey(MediaFormat.KEY_DURATION)) {
                        durationSec = format.getLong(MediaFormat.KEY_DURATION) / 1_000_000L
                    }
                    break
                }
            }
            height to durationSec
        } catch (_: Exception) {
            0 to 0L
        } finally {
            try {
                extractor.release()
            } catch (_: Exception) {
            }
        }
    }
}
