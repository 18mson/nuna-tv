package com.nunatv.app.downloader

import org.junit.Test
import org.junit.Assert.assertEquals

class YoutubeDlManagerTest {
    @Test
    fun classifiesBotCheck() {
        assertEquals(
            ResolveFailureKind.BOT_CHECK,
            classifyResolveFailure("LOGIN_REQUIRED: Sign in to confirm you're not a bot")
        )
    }

    @Test
    fun classifiesUnavailableVideo() {
        assertEquals(
            ResolveFailureKind.NOT_AVAILABLE,
            classifyResolveFailure("UNPLAYABLE: This video is not available")
        )
    }

    @Test
    fun classifiesHttpFailure() {
        assertEquals(ResolveFailureKind.HTTP, classifyResolveFailure("HTTP 400"))
    }
}
