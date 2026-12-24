package com.nunatv.app.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import com.nunatv.app.downloader.FastHttpClient
import com.nunatv.app.util.DebugLogStore
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream

/**
 * HttpDataSource untuk stream progresif googlevideo.
 *
 * URL hasil ekstraksi Innertube menolak request tanpa `Range` maupun dengan
 * range terbuka (`bytes=N-`) — keduanya dijawab HTTP 403. Karena itu setiap
 * koneksi di sini memakai range terbatas (default 2 MB), tetapi **rangkaian
 * chunk disambung transparan** di dalam satu `open()`:
 *
 * - Ekstraktor Media3 melihat aliran byte yang utuh tanpa batas buatan, jadi
 *   `Mp4Extractor` bisa membaca sample table di mana pun, bukan berhenti di
 *   akhir chunk pertama.
 * - Panjang yang dikembalikan `open()` mengikuti kontrak [HttpDataSource]:
 *   `dataSpec.length` bila request dibatasi, atau panjang total dari
 *   `Content-Range` / `Content-Length` bila tidak. Mengembalikan panjang satu
 *   chunk akan membuat `ProgressiveMediaPeriod` mengira video selesai di 2 MB.
 * - HTTP 200 dengan posisi awal ≠ 0 (server mengabaikan Range) dilewati
 *   manual, 416 di akhir stream dianggap EOF, dan redirect diikuti OkHttp.
 */
@OptIn(UnstableApi::class)
internal class OkHttpChunkedRangeDataSource(
    private val defaultUserAgent: String,
    private val chunkBytes: Long = DEFAULT_CHUNK_BYTES
) : HttpDataSource {

    private val requestProperties = mutableMapOf<String, String>()
    private val transferListeners = mutableListOf<TransferListener>()

    private var currentDataSpec: DataSpec? = null
    private var currentResponse: Response? = null
    private var currentStream: InputStream? = null
    private var responseHeaders: Map<String, List<String>> = emptyMap()
    private var responseCode: Int = -1
    private var finalUri: Uri? = null

    /** Posisi absolut byte pertama pada `open()` terakhir. */
    private var openPosition: Long = 0L

    /** Jumlah byte yang sudah diserahkan ke pemanggil sejak `open()`. */
    private var bytesServed: Long = 0L

    /** Batas panjang per `open()`; [C.LENGTH_UNSET] berarti sampai akhir stream. */
    private var requestedLength: Long = C.LENGTH_UNSET.toLong()

    /** Panjang total resource bila diketahui dari header; [C.LENGTH_UNSET] bila tidak. */
    private var totalLength: Long = C.LENGTH_UNSET.toLong()

    private var transferStarted = false

    override fun open(dataSpec: DataSpec): Long {
        closeQuietly()
        currentDataSpec = dataSpec
        openPosition = dataSpec.position
        bytesServed = 0L
        requestedLength = dataSpec.length
        totalLength = C.LENGTH_UNSET.toLong()
        responseCode = -1
        finalUri = null
        responseHeaders = emptyMap()

        if (requestedLength == 0L) {
            transferStarted = true
            notifyTransferStart(dataSpec)
            return 0L
        }

        val wantedBytes = when {
            requestedLength == C.LENGTH_UNSET.toLong() -> chunkBytes
            else -> minOf(chunkBytes, requestedLength)
        }
        val opened = openChunk(
            dataSpec,
            openPosition,
            wantedBytes,
            openType = HttpDataSource.HttpDataSourceException.TYPE_OPEN
        )
        if (!opened) {
            // HTTP 416 di posisi akhir: dokumen memang sudah habis.
            transferStarted = true
            notifyTransferStart(dataSpec)
            return 0L
        }

        // `length` yang dilaporkan harus benar-benar tersedia: bila sisa resource
        // lebih pendek dari yang diminta (mis. seek dekat akhir file), laporkan
        // sisa itu agar Media3 tidak menunggu byte yang tidak pernah ada dan
        // berakhir "unexpected end of stream".
        return reportedStreamLength(requestedLength, totalLength, openPosition)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val spec = currentDataSpec ?: return C.RESULT_END_OF_INPUT

        // Satu chunk bisa habis di tengah permintaan baca; sambung ke chunk
        // berikutnya tanpa memberitahu pemanggil bahwa stream terputus.
        var emptyChunkStreak = 0
        var ioRetries = 0
        while (true) {
            if (requestedLength != C.LENGTH_UNSET.toLong() && bytesServed >= requestedLength) {
                return C.RESULT_END_OF_INPUT
            }

            val stream = currentStream
            if (stream == null) {
                val advanced = try {
                    advance(spec)
                } catch (e: HttpDataSource.InvalidResponseCodeException) {
                    throw e
                } catch (e: IOException) {
                    closeResponse()
                    if (ioRetries < MAX_CHUNK_RETRIES) {
                        ioRetries++
                        DebugLogStore.w(
                            TAG,
                            "Gagal membuka chunk di offset ${openPosition + bytesServed} " +
                                "(${e.javaClass.simpleName}) — percobaan $ioRetries/$MAX_CHUNK_RETRIES"
                        )
                        continue
                    }
                    throw e
                }
                if (!advanced) return C.RESULT_END_OF_INPUT
                emptyChunkStreak++
                if (emptyChunkStreak > MAX_EMPTY_CHUNKS) {
                    throw HttpDataSource.HttpDataSourceException(
                        "Server mengirim terlalu banyak chunk kosong",
                        spec,
                        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                        HttpDataSource.HttpDataSourceException.TYPE_READ
                    )
                }
                continue
            }

            val maxRead = if (requestedLength != C.LENGTH_UNSET.toLong()) {
                minOf(length.toLong(), requestedLength - bytesServed)
            } else {
                length.toLong()
            }
            if (maxRead <= 0L) return C.RESULT_END_OF_INPUT

            val bytesRead = try {
                stream.read(buffer, offset, maxRead.toInt())
            } catch (e: IOException) {
                // Koneksi putus di tengah chunk: buka ulang range tepat di posisi
                // terakhir sebelum menyerah. Tanpa ini satu reset TCP di detik ke
                // berapa pun akan menggagalkan seluruh pemutaran.
                closeResponse()
                if (ioRetries < MAX_CHUNK_RETRIES) {
                    ioRetries++
                    DebugLogStore.w(
                        TAG,
                        "Koneksi stream terputus di offset ${openPosition + bytesServed} " +
                            "(${e.javaClass.simpleName}) — mencoba sambung ulang ($ioRetries/$MAX_CHUNK_RETRIES)"
                    )
                    continue
                }
                throw HttpDataSource.HttpDataSourceException.createForIOException(
                    e,
                    spec,
                    HttpDataSource.HttpDataSourceException.TYPE_READ
                )
            }

            if (bytesRead == -1) {
                // Chunk habis (atau body lebih pendek dari yang diminta): sambung
                // di posisi absolut berikutnya. Bila sudah di akhir resource,
                // advance() mengembalikan false dan pembaca menerima EOF.
                closeResponse()
                continue
            }

            if (bytesRead > 0) {
                emptyChunkStreak = 0
                ioRetries = 0
                bytesServed += bytesRead
                transferListeners.forEach { it.onBytesTransferred(this, spec, true, bytesRead) }
            }
            return bytesRead
        }
    }

    /**
     * Menutup body yang habis lalu membuka chunk berikutnya. Mengembalikan
     * true bila ada body baru yang siap dibaca, false bila stream sudah selesai.
     */
    private fun advance(spec: DataSpec): Boolean {
        val nextPosition = openPosition + bytesServed
        if (totalLength != C.LENGTH_UNSET.toLong() && nextPosition >= totalLength) {
            return false
        }
        if (requestedLength != C.LENGTH_UNSET.toLong() && bytesServed >= requestedLength) {
            return false
        }
        val remainingForSpec = if (requestedLength != C.LENGTH_UNSET.toLong()) {
            requestedLength - bytesServed
        } else {
            C.LENGTH_UNSET.toLong()
        }
        val remainingForResource = if (totalLength != C.LENGTH_UNSET.toLong()) {
            (totalLength - nextPosition).coerceAtLeast(0L)
        } else {
            C.LENGTH_UNSET.toLong()
        }
        var wantedBytes = chunkBytes
        if (remainingForSpec != C.LENGTH_UNSET.toLong()) wantedBytes = minOf(wantedBytes, remainingForSpec)
        if (remainingForResource != C.LENGTH_UNSET.toLong()) wantedBytes = minOf(wantedBytes, remainingForResource)
        if (wantedBytes <= 0L) return false

        closeResponse()
        val opened = openChunk(
            spec = spec,
            position = nextPosition,
            wantedBytes = wantedBytes,
            openType = HttpDataSource.HttpDataSourceException.TYPE_READ
        )
        return opened
    }

    /**
     * Membuka satu request range. Mengembalikan false bila server menyatakan
     * posisi sudah di akhir resource (HTTP 416 tepat di akhir stream).
     */
    private fun openChunk(
        spec: DataSpec,
        position: Long,
        wantedBytes: Long,
        openType: Int
    ): Boolean {
        val end = position + wantedBytes - 1L
        val builder = Request.Builder()
            .url(spec.uri.toString())
            .get()
            .header("User-Agent", defaultUserAgent)
            .header("Referer", "https://www.youtube.com/")
            .header("Origin", "https://www.youtube.com")
            .header("Accept-Encoding", "identity")

        for ((key, value) in requestProperties) {
            builder.header(key, value)
        }
        for ((key, value) in spec.httpRequestHeaders) {
            if (!key.equals("Range", ignoreCase = true)) builder.header(key, value)
        }
        builder.header("Range", "bytes=$position-$end")

        val response = try {
            FastHttpClient.streamClient.newCall(builder.build()).execute()
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(e, spec, openType)
        }

        val code = response.code
        if (code == 416) {
            // Posisi di luar/tepat di akhir dokumen: bukan kegagalan fatal.
            val documentSize = parseContentRangeTotal(response.header("Content-Range"))
            val headers = response.headers.toMultimap()
            response.close()
            if (documentSize != RANGE_LENGTH_UNSET) {
                totalLength = documentSize
                if (position >= documentSize) return false
            }
            throw HttpDataSource.InvalidResponseCodeException(
                code,
                "Range not satisfiable",
                DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE),
                headers,
                spec,
                ByteArray(0)
            )
        }
        if (!response.isSuccessful) {
            val headers = response.headers.toMultimap()
            val body = try {
                response.body?.bytes() ?: ByteArray(0)
            } catch (_: Throwable) {
                ByteArray(0)
            }
            response.close()
            DebugLogStore.w(
                TAG,
                "Stream HTTP $code pada offset $position (posisi tayang ${openPosition + bytesServed})"
            )
            throw HttpDataSource.InvalidResponseCodeException(
                code,
                response.message,
                null,
                headers,
                spec,
                body
            )
        }

        val body = response.body ?: run {
            response.close()
            throw HttpDataSource.HttpDataSourceException(
                "Empty response body",
                spec,
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                openType
            )
        }

        currentResponse = response
        responseCode = code
        responseHeaders = response.headers.toMultimap()
        finalUri = Uri.parse(response.request.url.toString())

        // Server kadang mengabaikan batas akhir range dan mengirim lebih banyak
        // dari yang diminta (atau Content-Range lebih panjang dari `end`).
        // Batasi stream tepat sebanyak `wantedBytes` agar offset chunk berikutnya
        // tidak meleset; body yang tidak terbaca ditutup lewat closeResponse().
        val contentRange = parseContentRangeHeader(response.header("Content-Range"))
        if (contentRange != null && contentRange.total != RANGE_LENGTH_UNSET) {
            totalLength = contentRange.total
        } else if (code == 200) {
            // Server mengabaikan Range dan mengirim seluruh dokumen.
            val contentLength = response.header("Content-Length")?.toLongOrNull() ?: -1L
            if (contentLength >= 0L) totalLength = contentLength
        }

        var stream: InputStream = body.byteStream()
        // HTTP 200 untuk permintaan dari tengah stream berarti server tidak
        // mendukung partial content: byte sebelum posisi harus dibuang manual.
        val bytesToSkip = if (code == 200 && position > 0L) position else 0L
        if (bytesToSkip > 0L) {
            stream = try {
                skipFully(stream, bytesToSkip)
                stream
            } catch (e: IOException) {
                response.close()
                currentResponse = null
                throw HttpDataSource.HttpDataSourceException.createForIOException(e, spec, openType)
            }
        }
        stream = BoundedInputStream(stream, wantedBytes)

        currentStream = stream
        if (!transferStarted) {
            transferStarted = true
            notifyTransferStart(spec)
        }
        return true
    }

    /** InputStream yang berhenti setelah [limit] byte, tanpa membaca body lebih jauh. */
    private class BoundedInputStream(
        private val delegate: InputStream,
        private var remaining: Long
    ) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0L) return -1
            val value = delegate.read()
            if (value >= 0) remaining--
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0L) return -1
            val toRead = minOf(len.toLong(), remaining).toInt()
            val read = delegate.read(b, off, toRead)
            if (read > 0) remaining -= read
            return read
        }

        override fun close() = delegate.close()
    }

    private fun skipFully(stream: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        val scratch = ByteArray(16 * 1024)
        while (remaining > 0L) {
            val read = stream.read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
            if (read == -1) throw IOException("Stream berakhir saat melewati $bytesToSkip byte")
            remaining -= read
        }
    }

    private fun notifyTransferStart(spec: DataSpec) {
        transferListeners.forEach { it.onTransferStart(this, spec, true) }
    }

    override fun close() {
        val wasStarted = transferStarted
        val spec = currentDataSpec
        closeQuietly()
        if (wasStarted && spec != null) {
            transferListeners.forEach { it.onTransferEnd(this, spec, true) }
        }
        currentDataSpec = null
    }

    private fun closeResponse() {
        try {
            currentStream?.close()
        } catch (_: Throwable) {
        }
        currentStream = null
        try {
            currentResponse?.close()
        } catch (_: Throwable) {
        }
        currentResponse = null
    }

    private fun closeQuietly() {
        closeResponse()
        transferStarted = false
    }

    override fun addTransferListener(transferListener: TransferListener) {
        transferListeners.add(transferListener)
    }

    override fun getUri(): Uri? = finalUri ?: currentDataSpec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = responseHeaders

    override fun getResponseCode(): Int = responseCode

    override fun setRequestProperty(name: String, value: String) {
        requestProperties[name] = value
    }

    override fun clearRequestProperty(name: String) {
        requestProperties.remove(name)
    }

    override fun clearAllRequestProperties() {
        requestProperties.clear()
    }

    private companion object {
        const val TAG = "StreamDataSource"
        const val DEFAULT_CHUNK_BYTES = 2L * 1024L * 1024L
        const val MAX_EMPTY_CHUNKS = 4
        const val MAX_CHUNK_RETRIES = 2
    }
}
