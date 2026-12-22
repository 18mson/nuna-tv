package com.nunatv.app.downloader

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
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
 * di-encode ulang H.264 + AAC dengan bitrate yang dikunci ke target, sehingga
 * ukuran file akhir mendekati ukuran preset Rendah pada durasi yang sama.
 *
 * Memakai Media3 Transformer (decode → scale → encode → mux) agar tidak perlu
 * membawa FFmpeg. Semua kegagalan dilaporkan sebagai `false`; pemanggil wajib
 * menyediakan fallback memakai file sumber apa adanya.
 */
object EcoTranscoder {

    private const val TAG = "EcoTranscoder"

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
        val sourceHeight = withContext(Dispatchers.IO) { probeVideoHeight(input) }
        DebugLogStore.d(
            TAG,
            "Transcode ${input.name} (${input.length()} b, sumber ~${sourceHeight}p) " +
                "-> ${output.name} maks ${targetHeight}p @${videoBitrateKbps}k video/${audioBitrateKbps}k audio"
        )

        val effects = if (sourceHeight > targetHeight) {
            Effects(emptyList(), listOf(Presentation.createForHeight(targetHeight)))
        } else {
            Effects.EMPTY
        }

        return withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                val transformer = Transformer.Builder(appContext)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setEncoderFactory(
                        DefaultEncoderFactory.Builder(appContext)
                            .setRequestedVideoEncoderSettings(
                                VideoEncoderSettings.Builder()
                                    .setBitrate(videoBitrateKbps * 1000)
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
    }

    private fun probeVideoHeight(file: File): Int {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            var height = 0
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) {
                    height = format.getInteger(MediaFormat.KEY_HEIGHT)
                    break
                }
            }
            height
        } catch (_: Exception) {
            0
        } finally {
            try {
                extractor.release()
            } catch (_: Exception) {
            }
        }
    }
}
