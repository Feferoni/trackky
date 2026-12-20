package se.trackky.sync

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * What a `trackky://setup?...` link carries. The token is a secret: [toString] hides it, and nothing that is
 * shown, logged or saved may contain it.
 */
class SetupLink(
    /** `https://host[:port]` (or `http://` for a private address when the link has no [ca]). */
    val address: String,
    val host: String,
    val port: Int,
    val isHttps: Boolean,
    val token: String,
    /** SHA-256 of the root CA, 64 lowercase hex characters; null only for a plain-http link. */
    val ca: String?,
    /** The optional second address as `https://host[:port]` (Tailscale); null when the link has none. */
    val remoteAddress: String? = null,
) {
    /** Host of [remoteAddress], for the confirm screen. */
    val remoteHost: String? get() = remoteAddress?.let { ServerAddress.split(it).host }

    /** The CA fingerprint as the app and `mise run pi:ca` show it: uppercase hex pairs separated by colons. */
    val caDisplay: String? get() = ca?.uppercase()?.chunked(2)?.joinToString(":")

    override fun toString(): String =
        "SetupLink(host=$host, port=$port, https=$isHttps, token=***, ca=$ca, remote=$remoteHost)"
}

enum class SetupLinkProblem {
    TOO_LONG,
    NOT_A_SETUP_LINK,
    UNKNOWN_VERSION,
    MISSING_FIELD,
    EXTRA_FIELD,
    DUPLICATE_FIELD,
    BAD_TOKEN,
    BAD_CA,
    BAD_URL,
    NOT_HTTPS,
    HTTP_NOT_PRIVATE,
    HTTP_WITH_CA,

    /** `remote=` is not a bare `host[:port]`, or the link is not https (a remote address needs the pinned root). */
    BAD_REMOTE,
}

sealed interface SetupLinkResult {
    class Valid(
        val link: SetupLink,
    ) : SetupLinkResult {
        override fun toString() = "Valid($link)"
    }

    data class Invalid(
        val problem: SetupLinkProblem,
    ) : SetupLinkResult
}

/**
 * The one parser of `trackky://setup?v=1&url=<urlencoded https://host:port>&token=<64 hex>&ca=<64 hex>[&remote=<host[:port]>]`
 * (format documented in backlog/docs/pi-setup.md). Strict: an unknown version, a missing, repeated or extra field,
 * a malformed token or fingerprint, or a url that is not a bare https origin is rejected.
 * `http://` is accepted only for a private address and only when the link has no `ca` (nothing to pin
 * over http); whether plain http is switched on is checked again when the setup is applied.
 */
object SetupLinkParser {
    const val SCHEME = "trackky"
    const val MAX_LENGTH = 1024
    private const val HEX_LENGTH = 64
    private val hex = Regex("^[0-9a-fA-F]{$HEX_LENGTH}$")

    fun parse(raw: String?): SetupLinkResult {
        fun bad(p: SetupLinkProblem) = SetupLinkResult.Invalid(p)
        val text = raw?.trim().orEmpty()
        if (text.length > MAX_LENGTH) return bad(SetupLinkProblem.TOO_LONG)
        // OkHttp has no parser for custom schemes: the same URL syntax is read under a known one.
        if (!text.startsWith("$SCHEME://", ignoreCase = true)) return bad(SetupLinkProblem.NOT_A_SETUP_LINK)
        val parsed =
            ("https://" + text.substring(SCHEME.length + "://".length)).toHttpUrlOrNull()
                ?: return bad(SetupLinkProblem.NOT_A_SETUP_LINK)
        val onlySetup =
            parsed.host == "setup" && parsed.username.isEmpty() && parsed.password.isEmpty() &&
                parsed.port == HttpUrl.defaultPort("https") && parsed.encodedPath == "/" && parsed.fragment == null
        if (!onlySetup) return bad(SetupLinkProblem.NOT_A_SETUP_LINK)

        val names = parsed.queryParameterNames
        val values = HashMap<String, String>()
        for (name in names) {
            val all = parsed.queryParameterValues(name)
            if (all.size != 1) return bad(SetupLinkProblem.DUPLICATE_FIELD)
            values[name] = all.single().orEmpty()
        }
        if (values["v"] != "1") {
            return bad(if ("v" in values) SetupLinkProblem.UNKNOWN_VERSION else SetupLinkProblem.MISSING_FIELD)
        }
        if (names.any { it !in KNOWN }) return bad(SetupLinkProblem.EXTRA_FIELD)
        val url = values["url"] ?: return bad(SetupLinkProblem.MISSING_FIELD)
        val token = values["token"] ?: return bad(SetupLinkProblem.MISSING_FIELD)
        if (!hex.matches(token)) return bad(SetupLinkProblem.BAD_TOKEN)
        val ca = values["ca"]
        if (ca != null && !hex.matches(ca)) return bad(SetupLinkProblem.BAD_CA)

        if (url.trim() != url) return bad(SetupLinkProblem.BAD_URL)
        val origin =
            when (val check = ServerAddress.parse(url, allowPlainHttp = true)) {
                is AddressCheck.Valid -> {
                    check.url
                }

                is AddressCheck.Invalid -> {
                    return bad(
                        when (check.problem) {
                            AddressProblem.BAD_SCHEME -> SetupLinkProblem.NOT_HTTPS
                            AddressProblem.PLAIN_HTTP_NOT_PRIVATE -> SetupLinkProblem.HTTP_NOT_PRIVATE
                            else -> SetupLinkProblem.BAD_URL
                        },
                    )
                }
            }
        val remote = values["remote"]
        var remoteAddress: String? = null
        if (remote != null) {
            if (!origin.isHttps) return bad(SetupLinkProblem.BAD_REMOTE)
            remoteAddress = remoteOrigin(remote) ?: return bad(SetupLinkProblem.BAD_REMOTE)
        }
        if (origin.isHttps) {
            if (ca == null) return bad(SetupLinkProblem.MISSING_FIELD)
        } else {
            if (ca != null) return bad(SetupLinkProblem.HTTP_WITH_CA)
            if (!ServerAddress.isPrivateHost(origin.host)) return bad(SetupLinkProblem.HTTP_NOT_PRIVATE)
        }
        return SetupLinkResult.Valid(
            SetupLink(
                address = ServerAddress.build(ServerAddress.split(url)),
                host = origin.host,
                port = origin.port,
                isHttps = origin.isHttps,
                token = token.lowercase(),
                ca = ca?.lowercase(),
                remoteAddress = remoteAddress,
            ),
        )
    }

    /** `host[:port]` as the Pi's `trk` writes it, validated like the home address but https only. Null if not valid. */
    private fun remoteOrigin(value: String): String? {
        if (value.isEmpty() || value.trim() != value || "://" in value || '/' in value || '@' in value) return null
        return when (ServerAddress.parseRemote("https://$value")) {
            is AddressCheck.Valid -> ServerAddress.build(ServerAddress.split("https://$value"))
            is AddressCheck.Invalid -> null
        }
    }

    private val KNOWN = setOf("v", "url", "token", "ca", "remote")
}
