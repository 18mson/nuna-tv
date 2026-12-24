package com.nunatv.app.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class MediaRangeTest {

    @Test
    fun parsesStandardContentRange() {
        val parsed = parseContentRangeHeader("bytes 1048576-2097151/10485760")
        assertNotNull(parsed)
        assertEquals(1048576L, parsed!!.start)
        assertEquals(2097151L, parsed.end)
        assertEquals(10485760L, parsed.total)
        assertEquals(1048576L, parsed.length)
    }

    @Test
    fun parsesUnknownTotal() {
        val parsed = parseContentRangeHeader("bytes 0-1023/*")
        assertNotNull(parsed)
        assertEquals(RANGE_LENGTH_UNSET, parsed!!.total)
    }

    @Test
    fun rejectsMalformedContentRange() {
        assertNull(parseContentRangeHeader(null))
        assertNull(parseContentRangeHeader(""))
        assertNull(parseContentRangeHeader("items 0-10/20"))
        assertNull(parseContentRangeHeader("bytes 10-5/20"))
        assertNull(parseContentRangeHeader("bytes 0-20/20"))
    }

    @Test
    fun parsesRangeTotalFrom416() {
        assertEquals(10485760L, parseContentRangeTotal("bytes */10485760"))
        assertEquals(2048L, parseContentRangeTotal("bytes 0-1023/2048"))
        assertEquals(RANGE_LENGTH_UNSET, parseContentRangeTotal("bytes */unknown"))
        assertEquals(RANGE_LENGTH_UNSET, parseContentRangeTotal(null))
    }

    @Test
    fun reportsRemainingLengthWhenRequestExceedsResource() {
        // Menonton dari awal tanpa batas: laporkan seluruh resource.
        assertEquals(10_480_000L, reportedStreamLength(RANGE_LENGTH_UNSET, 10_480_000L, 0L))
        // Menonton dari tengah: sisa resource, bukan total.
        assertEquals(6_480_000L, reportedStreamLength(RANGE_LENGTH_UNSET, 10_480_000L, 4_000_000L))
        // Media3 meminta lebih panjang dari sisa file (seek dekat akhir).
        assertEquals(2_000L, reportedStreamLength(1_048_576L, 10_480_000L, 10_478_000L))
        // Total belum diketahui: pakai nilai yang diminta.
        assertEquals(1_048_576L, reportedStreamLength(1_048_576L, RANGE_LENGTH_UNSET, 0L))
        assertEquals(RANGE_LENGTH_UNSET, reportedStreamLength(RANGE_LENGTH_UNSET, RANGE_LENGTH_UNSET, 0L))
        // Posisi di/lewati akhir resource tidak boleh negatif.
        assertEquals(0L, reportedStreamLength(RANGE_LENGTH_UNSET, 10_480_000L, 10_480_000L))
    }
}
