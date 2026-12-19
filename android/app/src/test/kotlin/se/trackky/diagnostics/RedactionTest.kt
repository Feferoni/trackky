package se.trackky.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException

class RedactionTest {
    // 32 random bytes in the three shapes the token may take.
    private val b64Url = "q3J8xk2Vn0Zt_wP9aLm4Yc7DfEhGbR1uSoIjKX6TvNA"
    private val b64Std = "q3J8xk2Vn0Zt/wP9aLm4Yc7DfEhGbR1uSoIjKX6TvN+="
    private val hex = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"

    private fun assertMasked(
        input: String,
        vararg secrets: String,
    ) {
        val out = Redaction.redact(input)
        for (s in secrets) assertFalse("leaked $s in: $out", out.contains(s))
        assertTrue(out, out.contains(Redaction.MASK))
    }

    @Test
    fun table_ofRealisticSamples() {
        val cases =
            listOf(
                "Authorization: Bearer $b64Url" to listOf(b64Url),
                "authorization=Bearer abc.def-ghi" to listOf("abc.def-ghi"),
                "--> POST https://192.168.1.5:8443/v1/sync\nAuthorization: Bearer short1" to listOf("short1"),
                "header Bearer shortsecret failed" to listOf("shortsecret"),
                "GET /v1/sync?token=$hex&since=0" to listOf(hex),
                "request failed token=abc123" to listOf("abc123"),
                """{"api_token":"abc123xyz","device":"d"}""" to listOf("abc123xyz"),
                """{"token": "s3cr3t"}""" to listOf("s3cr3t"),
                "X-Access-Token: hunter2" to listOf("hunter2"),
                "saved $b64Std ok" to listOf(b64Std),
                "saved $hex ok" to listOf(hex),
                "url https://trackky.lan:8443/v1/sync?foo=bar&k=v" to listOf("foo=bar", "k=v"),
            )
        for ((input, secrets) in cases) assertMasked(input, *secrets.toTypedArray())
    }

    @Test
    fun keepsUsefulText() {
        val uuid = "3f2b8c1e-5a47-4d0e-9c1a-7b6e2d9f4a10"
        val text =
            "2026-12-19T12:00:00.123Z sync req=$uuid outcome=success status=200 " +
                "at se.trackky.data.TrackkyRepository.logEvent(TrackkyRepository.kt:57) url=https://trackky.lan:8443/v1/sync"
        assertEquals(text, Redaction.redact(text))
    }

    @Test
    fun longWordsWithoutDigitsAreKept() {
        val word = "AbstractSingletonProxyFactoryBeanXxx"
        assertEquals(word, Redaction.redact(word))
    }

    @Test
    fun idempotent() {
        val once = Redaction.redact("Authorization: Bearer $b64Url token=$hex")
        assertEquals(once, Redaction.redact(once))
    }

    @Test
    fun insideExceptionMessageAndStackTrace() {
        val e =
            ConnectException(
                "Failed to connect to https://10.0.0.2:8443/v1/sync?token=$hex, header Authorization: Bearer $b64Url",
            )
        val wrapped = IllegalStateException("sync failed for token=$b64Url", e)
        val out = Redaction.redact(wrapped.stackTraceToString())
        assertFalse(out, out.contains(hex))
        assertFalse(out, out.contains(b64Url))
        assertTrue(out.contains("ConnectException"))
        assertTrue(out.contains("RedactionTest"))
    }
}
