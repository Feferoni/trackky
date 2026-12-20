package se.trackky.sync

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import java.net.InetAddress
import java.time.Instant

/** Root -> intermediate -> leaf chains like Caddy's `tls internal`, valid around the fixed [now]. */
class TestPki(
    private val now: Instant,
) {
    class Chain(
        val root: HeldCertificate,
        val intermediate: HeldCertificate,
    )

    fun ca(
        name: String,
        pathLen: Int,
        signedBy: HeldCertificate? = null,
        validForMs: Long = YEAR_MS,
    ): HeldCertificate =
        HeldCertificate
            .Builder()
            .commonName(name)
            .certificateAuthority(pathLen)
            .validityInterval(now.toEpochMilli() - DAY_MS, now.toEpochMilli() + validForMs)
            .apply { if (signedBy != null) signedBy(signedBy) }
            .build()

    fun leaf(
        signedBy: HeldCertificate,
        host: String = "127.0.0.1",
        validForMs: Long = 12 * HOUR_MS,
    ): HeldCertificate =
        HeldCertificate
            .Builder()
            .commonName("leaf")
            .addSubjectAlternativeName(host)
            .validityInterval(now.toEpochMilli() - HOUR_MS, now.toEpochMilli() + validForMs)
            .signedBy(signedBy)
            .build()

    fun chain(name: String = "root"): Chain = ca(name, 1).let { Chain(it, ca("$name-int", 0, it)) }

    /** An HTTPS MockWebServer on 127.0.0.1 presenting [serverChain] (leaf first). Caller closes it. */
    fun httpsServer(serverChain: List<HeldCertificate>): Pair<MockWebServer, HttpUrl> {
        val certs =
            HandshakeCertificates
                .Builder()
                .heldCertificate(serverChain.first(), *serverChain.drop(1).map { it.certificate }.toTypedArray())
                .build()
        val server = MockWebServer()
        server.useHttps(certs.sslSocketFactory())
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        return server to
            HttpUrl
                .Builder()
                .scheme("https")
                .host("127.0.0.1")
                .port(server.port)
                .build()
    }

    companion object {
        /** Answers [ca] to `GET /trackky-ca.crt` and [other] (a queued sequence) to everything else. */
        fun route(
            server: MockWebServer,
            ca: MockResponse,
            other: List<MockResponse>,
        ) {
            val rest = ArrayDeque(other)
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse =
                        if (request.url.encodedPath == ROOT_PATH) {
                            ca
                        } else {
                            rest.removeFirstOrNull() ?: MockResponse.Builder().code(500).build()
                        }
                }
        }

        fun notFound(): MockResponse =
            MockResponse
                .Builder()
                .code(404)
                .body("404 page not found")
                .build()

        fun pem(body: String): MockResponse =
            MockResponse
                .Builder()
                .code(200)
                .body(body)
                .build()

        const val HOUR_MS = 3_600_000L
        const val DAY_MS = 24 * HOUR_MS
        const val YEAR_MS = 365 * DAY_MS
    }
}
