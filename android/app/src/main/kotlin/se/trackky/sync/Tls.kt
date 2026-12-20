package se.trackky.sync

import android.annotation.SuppressLint
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import se.trackky.Clock
import timber.log.Timber
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.cert.CertPathValidator
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateFactory
import java.security.cert.CertificateNotYetValidException
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.time.Instant
import java.util.Date
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * SHA-256 of the DER certificate, formatted exactly like `openssl x509 -noout -fingerprint -sha256`
 * prints it after `SHA256 Fingerprint=`: uppercase hex pairs separated by colons. backlog/docs/pi-setup.md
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
        try {
            validate(chain)
        } catch (e: CertificateException) {
            // The reason only: never the token, and the fingerprint is public.
            Timber.w("TLS trust failure: %s (pinned %s)", e.message, anchor?.let(Fingerprint::of) ?: "none")
            throw e
        }
    }

    private fun validate(chain: Array<out X509Certificate>?) {
        val pinned = anchor ?: throw CertificateException("no certificate has been pinned for this server")
        if (chain.isNullOrEmpty()) throw CertificateException("empty certificate chain")
        val date = Date.from(clock.now())
        // PKIX does not look at the validity of its trust anchor, so an expired pinned root is checked here.
        try {
            pinned.checkValidity(date)
        } catch (e: CertificateExpiredException) {
            throw CertificateException("the pinned certificate has expired (${pinned.notAfter.toInstant()})", e)
        } catch (e: CertificateNotYetValidException) {
            throw CertificateException("the pinned certificate is not valid yet", e)
        }
        // The anchor may be the leaf or sit anywhere in the chain; what follows it is irrelevant.
        val anchorIndex = chain.indexOfFirst { it == pinned }
        val toValidate = if (anchorIndex >= 0) chain.take(anchorIndex) else chain.toList()
        if (toValidate.isEmpty()) return
        try {
            val path = CertificateFactory.getInstance("X.509").generateCertPath(toValidate)
            val params =
                PKIXParameters(setOf(TrustAnchor(pinned, null))).apply {
                    isRevocationEnabled = false
                    this.date = date
                }
            CertPathValidator.getInstance("PKIX").validate(path, params)
        } catch (e: CertPathValidatorException) {
            throw CertificateException(describe(e), e)
        } catch (e: GeneralSecurityException) {
            throw CertificateException("certificate validation failed: ${e.message}", e)
        }
    }

    private fun describe(e: CertPathValidatorException): String =
        when (e.reason) {
            CertPathValidatorException.BasicReason.EXPIRED -> {
                "a certificate in the chain has expired: ${e.message}"
            }

            CertPathValidatorException.BasicReason.NOT_YET_VALID -> {
                "a certificate in the chain is not valid yet: ${e.message}"
            }

            else -> {
                "the chain does not lead to the pinned root (wrong anchor or bad signature): ${e.message}"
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
    /**
     * True when [certificate] is a self-signed root. False only for the fallback against a server that
     * does not offer its root at [ROOT_PATH]: then it is the last certificate of the chain, which may rotate.
     */
    val isRoot: Boolean,
) {
    val expiry: Instant get() = certificate.notAfter.toInstant()
}

/** What first contact found: the chain the server presented and, if it offers one, its root CA. */
class Discovery(
    val chain: List<X509Certificate>,
    /** The certificate served at [ROOT_PATH], or null (an old server without the endpoint). */
    val root: X509Certificate?,
)

/** The server's root CA is served here, unauthenticated (deploy/Caddyfile, backlog/docs/api.md). */
const val ROOT_PATH = "/trackky-ca.crt"

/** The most the app reads from [ROOT_PATH]; a root certificate is about 0.5 KB. */
const val ROOT_MAX_BYTES = 16 * 1024L

/** The root endpoint answered with more than [ROOT_MAX_BYTES]. */
class RootTooLargeException : IOException("the server's root certificate is larger than ${ROOT_MAX_BYTES / 1024} KB")

/** Pin state of the stored certificate, see [PinStore.status]. */
enum class PinStatus {
    NONE,

    /** A self-signed root: renewals of leaf and intermediate need no action. */
    ROOT,

    /** Pinned knowingly against a server without the root endpoint: an intermediate that may rotate. */
    FALLBACK,

    /** Not self-signed and not a confirmed fallback: the pin of an older version (an intermediate). Re-pin. */
    OUTDATED,
}

fun PinStore.status(): PinStatus {
    val pin = get() ?: return PinStatus.NONE
    return when {
        TlsProbe.isSelfSigned(pin) -> PinStatus.ROOT
        isFallback() -> PinStatus.FALLBACK
        else -> PinStatus.OUTDATED
    }
}

interface ChainFetcher {
    /** Handshakes with [host]:[port] and returns the presented chain, leaf first. Throws [IOException]. */
    fun fetch(
        host: String,
        port: Int,
    ): List<X509Certificate>

    /**
     * Handshakes with [host]:[port] and asks for [ROOT_PATH] over the same connection. Throws [IOException];
     * [RootTooLargeException] when the answer is over [ROOT_MAX_BYTES].
     */
    fun discover(
        host: String,
        port: Int,
    ): Discovery
}

/**
 * Reads the certificate chain a server presents, and the root CA it offers at [ROOT_PATH]. The handshake
 * accepts anything because its only purpose is to look at the chain: the certificate check is skipped
 * only for these probes, which send no token and nothing but a GET of one public path, and nothing from
 * them is trusted until the caller has verified the root against the chain and the user has confirmed
 * its fingerprint. [PinnedTrustManager] takes over after that.
 */
class TlsProbe(
    private val timeoutMs: Int = DEFAULT_TIMEOUT_MS,
) : ChainFetcher {
    // Only records the chain; nothing is sent over a raw probe and the connection is closed at once.
    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private class Capture : X509TrustManager {
        @Volatile
        var seen: List<X509Certificate> = emptyList()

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

    override fun fetch(
        host: String,
        port: Int,
    ): List<X509Certificate> {
        val capture = Capture()
        val socket = PinnedTrustManager.sslContext(capture).socketFactory.createSocket() as SSLSocket
        socket.use {
            it.soTimeout = timeoutMs
            it.connect(InetSocketAddress(host, port), timeoutMs)
            it.startHandshake()
        }
        if (capture.seen.isEmpty()) throw IOException("the server presented no certificate")
        return capture.seen
    }

    override fun discover(
        host: String,
        port: Int,
    ): Discovery {
        val capture = Capture()
        val client =
            OkHttpClient
                .Builder()
                .sslSocketFactory(PinnedTrustManager.sslContext(capture).socketFactory, capture)
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .callTimeout(timeoutMs.toLong() * 2, TimeUnit.MILLISECONDS)
                .build()
        val url: HttpUrl =
            HttpUrl
                .Builder()
                .scheme("https")
                .host(host)
                .port(port)
                .encodedPath(ROOT_PATH)
                .build()
        val bytes =
            try {
                client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                    if (response.code == HTTP_OK) readCapped(response.body.source()) else null
                }
            } catch (e: RootTooLargeException) {
                throw e
            } catch (e: IOException) {
                // The handshake succeeded but the HTTP exchange did not: an old or odd server. Only a
                // missing chain is an error; otherwise carry on without a root.
                if (capture.seen.isEmpty()) throw e
                Timber.i("root endpoint unavailable (%s); falling back to the presented chain", e.javaClass.simpleName)
                null
            }
        if (capture.seen.isEmpty()) throw IOException("the server presented no certificate")
        return Discovery(capture.seen, bytes?.let(::parseCertificate))
    }

    private fun readCapped(source: okio.BufferedSource): ByteArray {
        source.request(ROOT_MAX_BYTES + 1)
        if (source.buffer.size > ROOT_MAX_BYTES) throw RootTooLargeException()
        return source.readByteArray()
    }

    private fun parseCertificate(bytes: ByteArray): X509Certificate? =
        try {
            CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(bytes)) as? X509Certificate
        } catch (_: GeneralSecurityException) {
            null
        }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 8_000
        private const val HTTP_OK = 200

        /** The fallback pin for a server without [ROOT_PATH]: the top-most certificate it sent. */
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
