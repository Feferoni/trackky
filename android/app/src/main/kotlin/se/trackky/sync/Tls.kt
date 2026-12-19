package se.trackky.sync

import android.annotation.SuppressLint
import se.trackky.Clock
import java.io.IOException
import java.net.InetSocketAddress
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.cert.CertPathValidator
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * SHA-256 of the DER certificate, formatted exactly like `openssl x509 -noout -fingerprint -sha256`
 * prints it after `SHA256 Fingerprint=`: uppercase hex pairs separated by colons. docs/pi-setup.md
 * tells the user to compare this string with the Pi's output.
 */
object Fingerprint {
    fun of(cert: X509Certificate): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(cert.encoded)
            .joinToString(":") { "%02X".format(it) }
}

/**
 * Trusts exactly one certificate as the trust anchor, never the system store: a presented chain is valid
 * only if it validates (signatures, dates, CA constraints) up to [anchor]. Hostname verification is not
 * done here; OkHttp's default verifier (SAN match, IP SANs included) always runs on top of it.
 *
 * With Caddy's `tls internal` the leaf (about 12 h) and the intermediate rotate while the root CA stays,
 * so [anchor] should be the root. A chain that contains the anchor itself is accepted as is.
 */
@SuppressLint("CustomX509TrustManager")
class PinnedTrustManager(
    private val anchor: X509Certificate?,
    private val clock: Clock,
) : X509TrustManager {
    override fun checkClientTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?,
    ) = throw CertificateException("client certificates are not supported")

    override fun checkServerTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?,
    ) {
        val pinned = anchor ?: throw CertificateException("no certificate has been pinned for this server")
        if (chain.isNullOrEmpty()) throw CertificateException("empty certificate chain")
        // The anchor may be the leaf or sit anywhere in the chain; what follows it is irrelevant.
        val anchorIndex = chain.indexOfFirst { it == pinned }
        val toValidate = if (anchorIndex >= 0) chain.take(anchorIndex) else chain.toList()
        val date = Date.from(clock.now())
        if (toValidate.isEmpty()) {
            pinned.checkValidity(date)
            return
        }
        try {
            val path = CertificateFactory.getInstance("X.509").generateCertPath(toValidate)
            val params =
                PKIXParameters(setOf(TrustAnchor(pinned, null))).apply {
                    isRevocationEnabled = false
                    this.date = date
                }
            CertPathValidator.getInstance("PKIX").validate(path, params)
        } catch (e: CertPathValidatorException) {
            throw CertificateException("certificate does not chain to the pinned certificate: ${e.message}", e)
        } catch (e: GeneralSecurityException) {
            throw CertificateException("certificate validation failed: ${e.message}", e)
        }
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = listOfNotNull(anchor).toTypedArray()

    companion object {
        fun sslContext(trust: X509TrustManager): SSLContext =
            SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(trust), null) }
    }
}

/** What the server presents on first contact, ready to show to the user. */
data class PinCandidate(
    /** The certificate to pin: the top-most one the server sent. */
    val certificate: X509Certificate,
    val fingerprint: String,
    /** True when [certificate] is a self-signed root; false when the server did not send its root. */
    val isRoot: Boolean,
)

fun interface ChainFetcher {
    /** Handshakes with [host]:[port] and returns the presented chain, leaf first. Throws [IOException]. */
    fun fetch(
        host: String,
        port: Int,
    ): List<X509Certificate>
}

/**
 * Reads the certificate chain a server presents. The handshake accepts anything because its only purpose
 * is to look at the chain; nothing is sent over it and nothing from it is trusted until the user
 * confirms the fingerprint and [PinnedTrustManager] takes over.
 */
class TlsProbe(
    private val timeoutMs: Int = DEFAULT_TIMEOUT_MS,
) : ChainFetcher {
    override fun fetch(
        host: String,
        port: Int,
    ): List<X509Certificate> {
        var seen: List<X509Certificate> = emptyList()

        // Only records the chain to show its fingerprint; nothing is sent over this connection and it is closed at once.
        @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
        val capture =
            object : X509TrustManager {
                override fun checkClientTrusted(
                    chain: Array<out X509Certificate>?,
                    authType: String?,
                ) = Unit

                override fun checkServerTrusted(
                    chain: Array<out X509Certificate>?,
                    authType: String?,
                ) {
                    seen = chain?.toList().orEmpty()
                }

                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
        val socket = PinnedTrustManager.sslContext(capture).socketFactory.createSocket() as SSLSocket
        socket.use {
            it.soTimeout = timeoutMs
            it.connect(InetSocketAddress(host, port), timeoutMs)
            it.startHandshake()
        }
        if (seen.isEmpty()) throw IOException("the server presented no certificate")
        return seen
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 8_000

        fun candidate(chain: List<X509Certificate>): PinCandidate {
            val top = chain.last()
            return PinCandidate(top, Fingerprint.of(top), isSelfSigned(top))
        }

        fun isSelfSigned(cert: X509Certificate): Boolean =
            cert.subjectX500Principal == cert.issuerX500Principal &&
                try {
                    cert.verify(cert.publicKey)
                    true
                } catch (_: GeneralSecurityException) {
                    false
                }
    }
}
