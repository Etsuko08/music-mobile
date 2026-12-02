package com.convx.music.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChunkedDataSourceTest {

    @Test
    fun `206 probe with wildcard total never falls back to 1-byte Content-Length`() {
        val headers = mapOf(
            "Content-Range" to listOf("bytes 0-0/*"),
            "Content-Length" to listOf("1"),
        )
        assertNull(parseProbeTotalLength(responseCode = 206, responseHeaders = headers))
        assertNull(parseProbeTotalLength(responseCode = null, responseHeaders = headers))
    }

    @Test
    fun `206 probe with explicit total returns real stream size`() {
        val headers = mapOf(
            "Content-Range" to listOf("bytes 0-0/3145728"),
            "Content-Length" to listOf("1"),
        )
        assertEquals(3_145_728L, parseProbeTotalLength(responseCode = 206, responseHeaders = headers))
    }

    @Test
    fun `200 probe when CDN ignores Range accepts full Content-Length`() {
        val headers = mapOf(
            "Content-Length" to listOf("4194304"),
        )
        assertEquals(4_194_304L, parseProbeTotalLength(responseCode = 200, responseHeaders = headers))
    }

    @Test
    fun `header lookup is case-insensitive and ignores non-positive values`() {
        val headers = mapOf(
            "content-range" to listOf("bytes 0-0/0"),
            "content-length" to listOf("1"),
        )
        assertNull(parseProbeTotalLength(responseCode = 206, responseHeaders = headers))
        assertNull(parseProbeTotalLength(responseCode = null, responseHeaders = mapOf("content-length" to listOf("1"))))
    }

    @Test
    fun `416 Content-Range total resolves cleanly while wildcard 416 returns null`() {
        assertEquals(
            3_145_728L,
            parseProbeTotalLength(
                responseCode = 416,
                responseHeaders = mapOf("Content-Range" to listOf("bytes */3145728")),
            )
        )
        assertNull(
            parseProbeTotalLength(
                responseCode = 416,
                responseHeaders = mapOf(
                    "Content-Range" to listOf("bytes */*"),
                    "Content-Length" to listOf("1"),
                ),
            )
        )
    }
}
