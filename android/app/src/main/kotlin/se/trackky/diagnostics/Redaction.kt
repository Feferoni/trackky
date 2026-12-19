package se.trackky.diagnostics

/**
 * Removes secrets from text before it is written to the log, the screen or a shared zip.
 *
 * Rules, applied in this order:
 * 1. `Authorization: <anything>` (also JSON/`=` forms) and bare `Bearer <credential>`.
 * 2. Values of any key whose name contains `token` (`token=…`, `"api_token":"…"`, `access-token: …`).
 * 3. Query strings of URLs (they may carry the server address' parameters or tokens).
 * 4. Any run of 32+ URL-safe-base64/hex characters that contains a digit, the shape of the API token.
 *    UUIDs (request and event ids) are kept because they are needed for tracing.
 */
object Redaction {
    const val MASK = "[REDACTED]"

    private val authorization =
        Regex(
            """(?i)(\bauthorization\b["']?\s*[:=]\s*["']?)(?:(?:bearer|basic|token)\s+)?[^\s,;"'}&]+""",
        )
    private val bearer = Regex("""(?i)\b(bearer)\s+[A-Za-z0-9._~+/=\-]{4,}""")
    private val tokenKey = Regex("""(?i)([\w\-]*token[\w\-]*["']?\s*[:=]\s*["']?)[^\s,;"'}&]+""")
    private val urlQuery = Regex("""(?i)(https?://[^\s?#"']+)\?[^\s"']*""")
    private val longSecret = Regex("""(?<![A-Za-z0-9_\-+/])[A-Za-z0-9_\-+/]{32,}={0,2}(?![A-Za-z0-9_\-+/=])""")
    private val uuid = Regex("""(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}""")

    fun redact(text: String): String {
        if (text.isEmpty()) return text
        var out = authorization.replace(text) { "${it.groupValues[1]}$MASK" }
        out = bearer.replace(out) { "${it.groupValues[1]} $MASK" }
        out = tokenKey.replace(out) { "${it.groupValues[1]}$MASK" }
        out = urlQuery.replace(out) { "${it.groupValues[1]}?$MASK" }
        out =
            longSecret.replace(out) { m ->
                val s = m.value
                if (uuid.matches(s) || s.none { it.isDigit() }) s else MASK
            }
        return out
    }
}
