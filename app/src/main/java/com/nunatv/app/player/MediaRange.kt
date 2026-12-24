package com.nunatv.app.player

/**
 * Helper murni (tanpa dependensi Android) untuk membaca header `Content-Range`
 * googlevideo. Dipakai [OkHttpChunkedRangeDataSource] agar panjang total stream
 * bisa dilaporkan ke Media3 sesuai kontrak DataSource.
 */
internal const val RANGE_LENGTH_UNSET = -1L

/** Hasil parsing `Content-Range: bytes <start>-<end>/<total>`. */
internal data class ContentRangeHeader(
    val start: Long,
    val end: Long,
    /** Panjang total resource, atau [RANGE_LENGTH_UNSET] bila server mengirim `*`. */
    val total: Long
) {
    val length: Long get() = end - start + 1
}

private val CONTENT_RANGE_PATTERN =
    Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)

private val CONTENT_RANGE_TOTAL_ONLY_PATTERN =
    Regex("""bytes\s+(?:\d+-\d+|\*)/(\d+)""", RegexOption.IGNORE_CASE)

/** `bytes 1048576-2097151/10485760` → start/end/total; `null` bila tidak valid. */
internal fun parseContentRangeHeader(value: String?): ContentRangeHeader? {
    val raw = value?.trim().orEmpty()
    if (raw.isEmpty()) return null
    val match = CONTENT_RANGE_PATTERN.matchEntire(raw) ?: return null
    val start = match.groupValues[1].toLongOrNull() ?: return null
    val end = match.groupValues[2].toLongOrNull() ?: return null
    if (start < 0L || end < start) return null
    val totalRaw = match.groupValues[3]
    val total = if (totalRaw == "*") {
        RANGE_LENGTH_UNSET
    } else {
        totalRaw.toLongOrNull() ?: return null
    }
    if (total != RANGE_LENGTH_UNSET && end >= total) return null
    return ContentRangeHeader(start = start, end = end, total = total)
}

/**
 * Panjang total resource dari header `Content-Range`, termasuk bentuk 416
 * `bytes *\/10485760`. Mengembalikan [RANGE_LENGTH_UNSET] bila tidak diketahui.
 */
internal fun parseContentRangeTotal(value: String?): Long {
    val raw = value?.trim().orEmpty()
    if (raw.isEmpty()) return RANGE_LENGTH_UNSET
    parseContentRangeHeader(raw)?.let { if (it.total != RANGE_LENGTH_UNSET) return it.total }
    return CONTENT_RANGE_TOTAL_ONLY_PATTERN.matchEntire(raw)
        ?.groupValues
        ?.getOrNull(1)
        ?.toLongOrNull()
        ?: RANGE_LENGTH_UNSET
}

/**
 * Panjang yang harus dikembalikan `DataSource.open()`.
 *
 * Media3 mempercayai nilai ini sebagai jumlah byte yang akan tersedia. Bila
 * `length` yang diminta melebihi sisa resource (mis. seek dekat akhir file),
 * laporkan sisa resource; kalau tidak, `ProgressiveMediaPeriod` menunggu byte
 * yang tidak pernah ada dan berakhir "unexpected end of stream".
 *
 * @param requestedLength `DataSpec.length`, atau [RANGE_LENGTH_UNSET].
 * @param totalLength panjang total dari header, atau [RANGE_LENGTH_UNSET].
 * @param position posisi awal `open()`.
 */
internal fun reportedStreamLength(
    requestedLength: Long,
    totalLength: Long,
    position: Long
): Long {
    val remaining = if (totalLength != RANGE_LENGTH_UNSET) {
        (totalLength - position).coerceAtLeast(0L)
    } else {
        RANGE_LENGTH_UNSET
    }
    return when {
        requestedLength != RANGE_LENGTH_UNSET && remaining != RANGE_LENGTH_UNSET ->
            minOf(requestedLength, remaining)
        requestedLength != RANGE_LENGTH_UNSET -> requestedLength
        else -> remaining
    }
}
