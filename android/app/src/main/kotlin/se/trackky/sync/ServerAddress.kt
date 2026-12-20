package se.trackky.sync

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

enum class AddressProblem {
    EMPTY,
    NOT_A_URL,
    BAD_SCHEME,
    EXTRA_PARTS,
    BAD_PORT,
    PLAIN_HTTP_OFF,
    PLAIN_HTTP_NOT_PRIVATE,

    /** The remote address must be `https://`: plain http is for private home addresses only. */
    REMOTE_NOT_HTTPS,
}

sealed interface AddressCheck {
    data class Valid(
        val url: HttpUrl,
    ) : AddressCheck

    data class Invalid(
        val problem: AddressProblem,
    ) : AddressCheck
}

/** The address as the Settings screen edits it. [port] is empty for the scheme's default (443 / 80). */
data class AddressParts(
    val scheme: String = "https",
    val host: String = "",
    val port: String = "",
)

/**
 * Rules for the server address, shared by the Settings screen (early feedback) and the HTTP client
 * (enforcement at request time: the UI check alone is not trusted).
 */
object ServerAddress {
    fun parse(
        input: String,
        allowPlainHttp: Boolean,
    ): AddressCheck {
        val text = input.trim()
        if (text.isEmpty()) return AddressCheck.Invalid(AddressProblem.EMPTY)
        val url = text.toHttpUrlOrNull()
        if (url == null) {
            val scheme = text.substringBefore("://", "")
            val problem =
                if (scheme.isNotEmpty() && scheme.lowercase() !in setOf("http", "https")) {
                    AddressProblem.BAD_SCHEME
                } else {
                    AddressProblem.NOT_A_URL
                }
            return AddressCheck.Invalid(problem)
        }
        val extras =
            url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null ||
                url.fragment != null || url.encodedPath != "/"
        if (extras) return AddressCheck.Invalid(AddressProblem.EXTRA_PARTS)
        violation(url, allowPlainHttp)?.let { return AddressCheck.Invalid(it) }
        return AddressCheck.Valid(url)
    }

    /**
     * The optional remote (Tailscale) address: like [parse], but https only. Blank input is not valid here:
     * callers treat "no remote address" before calling this.
     */
    fun parseRemote(input: String): AddressCheck =
        when (val check = parse(input, allowPlainHttp = false)) {
            is AddressCheck.Valid -> {
                check
            }

            is AddressCheck.Invalid -> {
                if (check.problem == AddressProblem.PLAIN_HTTP_OFF) {
                    AddressCheck.Invalid(AddressProblem.REMOTE_NOT_HTTPS)
                } else {
                    check
                }
            }
        }

    /** [parseRemote] for the Settings fields; the port range is checked too. */
    fun checkRemote(parts: AddressParts): AddressCheck {
        if (parts.host.isBlank()) return AddressCheck.Invalid(AddressProblem.EMPTY)
        if (parts.port.isNotBlank() && !validPort(parts.port)) return AddressCheck.Invalid(AddressProblem.BAD_PORT)
        return parseRemote(build(parts))
    }

    /** Checks [parts] the way [parse] checks a whole address, plus the port range. */
    fun check(
        parts: AddressParts,
        allowPlainHttp: Boolean,
    ): AddressCheck {
        if (parts.host.isBlank()) return AddressCheck.Invalid(AddressProblem.EMPTY)
        if (parts.port.isNotBlank() && !validPort(parts.port)) return AddressCheck.Invalid(AddressProblem.BAD_PORT)
        return parse(build(parts), allowPlainHttp)
    }

    fun validPort(port: String): Boolean {
        val p = port.trim()
        return p.isNotEmpty() && p.all { it in '0'..'9' } && p.length <= PORT_DIGITS && p.toInt() in 1..PORT_MAX
    }

    /** `scheme://host[:port]`; an IPv6 literal gets its brackets. Empty when there is no host. */
    fun build(parts: AddressParts): String {
        val host = parts.host.trim()
        if (host.isEmpty()) return ""
        val shown = if (':' in host && !host.startsWith("[")) "[$host]" else host
        val port = parts.port.trim()
        return "${parts.scheme.trim()}://$shown" + if (port.isEmpty()) "" else ":$port"
    }

    /**
     * Splits a stored or pasted address (`https://pi.local:8443`, `pi.local:8443`, `pi.local`) into parts.
     * Lenient: whatever cannot be split cleanly ends up in [AddressParts.host] so [check] reports it.
     * A port equal to the scheme's default becomes empty.
     */
    fun split(input: String): AddressParts {
        val text = input.trim()
        val scheme = if ("://" in text) text.substringBefore("://").lowercase() else "https"
        val rest = if ("://" in text) text.substringAfter("://") else text
        val url = (if (scheme in setOf("http", "https")) "$scheme://$rest" else "https://$rest").toHttpUrlOrNull()
        if (url != null && url.encodedPath == "/" && url.query == null && url.fragment == null &&
            url.username.isEmpty() && url.password.isEmpty()
        ) {
            val port = if (url.port == HttpUrl.defaultPort(url.scheme)) "" else url.port.toString()
            return AddressParts(scheme, url.host, port)
        }
        val m = Regex("""^([^:/\s]+):(\d*)$""").matchEntire(rest)
        return if (m !=
            null
        ) {
            AddressParts(scheme, m.groupValues[1], m.groupValues[2])
        } else {
            AddressParts(scheme, rest, "")
        }
    }

    /** Why a request to [url] must not be made, or null when it is allowed. */
    fun violation(
        url: HttpUrl,
        allowPlainHttp: Boolean,
    ): AddressProblem? =
        when {
            url.isHttps -> null
            !allowPlainHttp -> AddressProblem.PLAIN_HTTP_OFF
            !isPrivateHost(url.host) -> AddressProblem.PLAIN_HTTP_NOT_PRIVATE
            else -> null
        }

    private val ipv4 = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")

    /**
     * True for a private (10/8, 172.16/12, 192.168/16, fc00::/7), loopback or link-local IPv4/IPv6
     * literal, or a `.local` name. Never resolves names: only literals are parsed.
     */
    fun isPrivateHost(host: String): Boolean {
        val h = host.trim().trimEnd('.').lowercase()
        if (h.endsWith(".local") && h.length > ".local".length) return true
        val literal = ipLiteral(h) ?: return false
        return when (literal) {
            is Inet4Address -> isPrivate4(literal.address)
            is Inet6Address -> literal.isLoopbackAddress || literal.isLinkLocalAddress || isUniqueLocal(literal.address)
            else -> false
        }
    }

    private fun ipLiteral(host: String): InetAddress? =
        when {
            ipv4.matches(host) -> {
                val parts =
                    ipv4
                        .matchEntire(host)!!
                        .groupValues
                        .drop(1)
                        .map { it.toInt() }
                // Reject leading-zero octal lookalikes and out-of-range octets.
                val octets = host.split('.')
                if (parts.any { it > OCTET_MAX } || octets.any { it.length > 1 && it.startsWith("0") }) {
                    null
                } else {
                    InetAddress.getByAddress(ByteArray(4) { parts[it].toByte() })
                }
            }

            ':' in host && host.all { it.isDigit() || it in 'a'..'f' || it == ':' || it == '.' } -> {
                try {
                    // A string containing ':' and only address characters is parsed as a literal, never resolved.
                    InetAddress.getByName(host)
                } catch (_: java.net.UnknownHostException) {
                    null
                }
            }

            else -> {
                null
            }
        }

    private fun isPrivate4(b: ByteArray): Boolean {
        val a = b[0].toInt() and OCTET_MAX
        val c = b[1].toInt() and OCTET_MAX
        return a == 10 || a == 127 ||
            (a == 172 && c in 16..31) ||
            (a == 192 && c == 168) ||
            (a == 169 && c == 254)
    }

    private fun isUniqueLocal(b: ByteArray): Boolean = (b[0].toInt() and 0xFE) == 0xFC

    private const val OCTET_MAX = 255
    private const val PORT_MAX = 65535
    private const val PORT_DIGITS = 5
}
