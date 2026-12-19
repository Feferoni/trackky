package se.trackky.sync

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

enum class AddressProblem { EMPTY, NOT_A_URL, BAD_SCHEME, EXTRA_PARTS, PLAIN_HTTP_OFF, PLAIN_HTTP_NOT_PRIVATE }

sealed interface AddressCheck {
    data class Valid(
        val url: HttpUrl,
    ) : AddressCheck

    data class Invalid(
        val problem: AddressProblem,
    ) : AddressCheck
}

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
}
