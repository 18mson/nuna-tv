package com.nunatv.app.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YoutubeCookieHelperTest {

    @Test
    fun mergesCookiesFromAllHostsWithoutDroppingEmptyFirstHost() {
        val cookies = mapOf(
            "https://www.youtube.com" to "PREF=1; SAPISID=abc",
            "https://music.youtube.com" to "SAPISID=abc; __Secure-3PAPISID=xyz"
        )
        val header = YoutubeDlManager.collectCookieHeader({ cookies[it] }, "www.youtube.com")
        assertTrue(header.contains("PREF=1"))
        assertTrue(header.contains("SAPISID=abc"))
        assertTrue(header.contains("__Secure-3PAPISID=xyz"))
        // Host pertama menang, nilai tidak dobel.
        assertEquals(1, header.split("; ").count { it.startsWith("SAPISID=") })
    }

    @Test
    fun collectsCookiesEvenWhenPrimaryHostReturnsEmptyString() {
        val cookies = mapOf(
            "https://www.youtube.com" to "",
            "https://m.youtube.com" to "SAPISID=abc"
        )
        val header = YoutubeDlManager.collectCookieHeader({ cookies[it] }, "www.youtube.com")
        assertEquals("SAPISID=abc", header)
    }

    @Test
    fun detectsLoginCookie() {
        assertTrue(YoutubeDlManager.hasLoginCookie("LOGIN_INFO=li; PREF=1; SAPISID=abc"))
        assertTrue(YoutubeDlManager.hasLoginCookie("LOGIN_INFO=li; __Secure-3PAPISID=abc"))
        assertFalse(YoutubeDlManager.hasLoginCookie("PREF=1; VISITOR_INFO1_LIVE=zzz"))
        assertFalse(YoutubeDlManager.hasLoginCookie("SAPISID=abc"))
        assertFalse(YoutubeDlManager.hasLoginCookie("LOGIN_INFO=deleted; SAPISID=abc"))
        assertFalse(YoutubeDlManager.hasLoginCookie("LOGIN_INFO=li; SAPISID="))
        assertFalse(YoutubeDlManager.hasLoginCookie(""))
    }

    @Test
    fun sapisidHashMatchesOrigin() {
        val cookie = "SAPISID=deadbeef"
        val www = YoutubeDlManager.buildSapisidAuthHeader(cookie, "https://www.youtube.com")
        val music = YoutubeDlManager.buildSapisidAuthHeader(cookie, "https://music.youtube.com")
        assertNotNull(www)
        assertNotNull(music)
        assertTrue(www!!.startsWith("SAPISIDHASH "))
        assertTrue(music!!.startsWith("SAPISIDHASH "))
        // Hash harus berbeda karena origin berbeda (timestamp bisa sama).
        val wwwDigest = www.substringAfter('_')
        val musicDigest = music.substringAfter('_')
        assertFalse(wwwDigest == musicDigest)
    }

    @Test
    fun sapisidAuthIncludesAllAvailableSchemes() {
        val cookie = "SAPISID=sap; __Secure-1PAPISID=one; __Secure-3PAPISID=three"
        val header = YoutubeDlManager.buildSapisidAuthHeader(cookie, "https://www.youtube.com")
        assertNotNull(header)
        assertTrue(header!!.contains("SAPISIDHASH "))
        assertTrue(header.contains("SAPISID1PHASH "))
        assertTrue(header.contains("SAPISID3PHASH "))
        // Tiga skema dipisah spasi menjadi satu nilai header.
        assertEquals(3, header.split(' ').count { it.endsWith("HASH") || it.endsWith("PHASH") })
    }

    @Test
    fun sapisidHashNullWithoutCookie() {
        assertNull(YoutubeDlManager.buildSapisidAuthHeader("PREF=1", "https://www.youtube.com"))
    }

    @Test
    fun onlyCookieCapableClientsGetSessionHeaders() {
        assertTrue(YoutubeDlManager.clientSupportsCookies("WEB"))
        assertTrue(YoutubeDlManager.clientSupportsCookies("WEB_REMIX"))
        assertTrue(YoutubeDlManager.clientSupportsCookies("TVHTML5"))
        assertFalse(YoutubeDlManager.clientSupportsCookies("VISIONOS"))
        assertFalse(YoutubeDlManager.clientSupportsCookies("IOS_PRODUCER"))
        assertFalse(YoutubeDlManager.clientSupportsCookies("ANDROID_VR"))
    }

    @Test
    fun rejectsTruncatedVisitorData() {
        assertFalse(isValidVisitorData("CgszSV9o"))
        assertFalse(isValidVisitorData(null))
        assertFalse(isValidVisitorData("x".repeat(5000)))
        assertTrue(isValidVisitorData("Cg" + "a".repeat(448)))
    }
}
