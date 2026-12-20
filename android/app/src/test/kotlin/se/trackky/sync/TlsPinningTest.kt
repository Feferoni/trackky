package se.trackky.sync

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import se.trackky.FakeClock
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.ZoneOffset

/** Root -> intermediate -> leaf chains like Caddy's `tls internal`; only the root is long-lived. */
class TlsPinningTest {
    private val now = Instant.parse("2026-12-19T12:00:00Z")
    private val clock = FakeClock(now, ZoneOffset.UTC)
    private val servers = mutableListOf<MockWebServer>()

    @After
    fun tearDown() = servers.forEach { it.close() }

    private val tools = TestPki(now)

    private fun ca(
        name: String,
        pathLen: Int,
        signedBy: HeldCertificate? = null,
        validForMs: Long = TestPki.YEAR_MS,
    ) = tools.ca(name, pathLen, signedBy, validForMs)

    private fun leaf(
        signedBy: HeldCertificate,
        host: String = "127.0.0.1",
        validFor: Long = 12 * HOUR_MS,
    ) = tools.leaf(signedBy, host, validFor)

    private fun pki(name: String = "root") = tools.chain(name)

    private fun chainOf(vararg certs: HeldCertificate): Array<X509Certificate> =
        certs.map { it.certificate }.toTypedArray()

    private fun trusts(
        pin: X509Certificate?,
        chain: Array<X509Certificate>,
    ): Boolean =
        try {
            PinnedTrustManager(pin, clock).checkServerTrusted(chain, "ECDHE_ECDSA")
            true
        } catch (_: CertificateException) {
            false
        }

    @Test
    fun fingerprint_usesOpensslFormat() {
        val root = ca("root", 1)
        val fp = Fingerprint.of(root.certificate)
        assertTrue(fp, Regex("^([0-9A-F]{2}:){31}[0-9A-F]{2}$").matches(fp))
        val expected =
            java.security.MessageDigest
                .getInstance("SHA-256")
                .digest(root.certificate.encoded)
                .joinToString(":") { "%02X".format(it) }
        assertEquals(expected, fp)
    }

    @Test
    fun pinnedRoot_acceptsLeafAndIntermediate() {
        val p = pki()
        assertTrue(trusts(p.root.certificate, chainOf(leaf(p.intermediate), p.intermediate)))
    }

    @Test
    fun pinnedRoot_acceptsAChainThatIncludesTheRoot() {
        val p = pki()
        assertTrue(trusts(p.root.certificate, chainOf(leaf(p.intermediate), p.intermediate, p.root)))
    }

    @Test
    fun rotatedLeafAndIntermediate_underTheSameRoot_stillWork() {
        val p = pki()
        val pin = p.root.certificate
        val rotatedIntermediate = ca("root-int-2", 0, p.root)
        assertTrue(trusts(pin, chainOf(leaf(p.intermediate), p.intermediate)))
        assertTrue(trusts(pin, chainOf(leaf(p.intermediate), p.intermediate)))
        assertTrue(trusts(pin, chainOf(leaf(rotatedIntermediate), rotatedIntermediate)))
    }

    @Test
    fun differentRoot_isRejected() {
        val p = pki("root")
        val other = pki("other")
        assertFalse(trusts(p.root.certificate, chainOf(leaf(other.intermediate), other.intermediate)))
        assertFalse(trusts(p.root.certificate, chainOf(leaf(other.intermediate), other.intermediate, other.root)))
    }

    @Test
    fun selfSignedLookalikeWithTheSameName_isRejected() {
        val p = pki("root")
        val impostor = ca("root", 1)
        assertFalse(trusts(p.root.certificate, chainOf(leaf(impostor), impostor)))
    }

    @Test
    fun noPin_rejectsEverything() {
        val p = pki()
        assertFalse(trusts(null, chainOf(leaf(p.intermediate), p.intermediate)))
    }

    @Test
    fun missingIntermediate_isRejected() {
        val p = pki()
        assertFalse(trusts(p.root.certificate, chainOf(leaf(p.intermediate))))
    }

    @Test
    fun expiredLeaf_isRejected() {
        val p = pki()
        val chain = chainOf(leaf(p.intermediate, validFor = HOUR_MS), p.intermediate)
        assertTrue(trusts(p.root.certificate, chain))
        clock.set(now.plusSeconds(2 * 3600))
        assertFalse(trusts(p.root.certificate, chain))
    }

    @Test
    fun theSystemStoreIsNeverConsulted() {
        // Even a chain a platform would trust cannot help: only the pinned anchor is accepted.
        val manager = PinnedTrustManager(null, clock)
        assertEquals(0, manager.acceptedIssuers.size)
    }

    // --- end to end over TLS, with hostname verification --------------------------------------------

    private fun start(
        serverChain: List<HeldCertificate>,
        body: String = HEALTH,
    ): HttpUrl {
        val (server, url) = tools.httpsServer(serverChain)
        server.enqueue(
            MockResponse
                .Builder()
                .code(200)
                .body(body)
                .build(),
        )
        servers += server
        return url
    }

    private fun health(
        url: HttpUrl,
        pin: X509Certificate?,
    ) = runBlocking { DefaultApiFactory(clock, "0.1.0").create(url, pin) { false }.health("req-1") }

    private fun assertTlsFailure(
        url: HttpUrl,
        pin: X509Certificate?,
    ) {
        try {
            health(url, pin)
            fail("expected a TLS failure")
        } catch (e: ApiFailure) {
            assertEquals(e.message, ErrorKind.TLS, e.kind)
            assertTrue(ErrorKind.TLS.blocksUntilSettingsChange)
        }
    }

    @Test
    fun https_withPinnedRoot_works_andSurvivesLeafRotation() {
        val p = pki()
        assertEquals("ok", health(start(listOf(leaf(p.intermediate), p.intermediate)), p.root.certificate).status)
        // Caddy renewed: a new leaf and a new intermediate under the same root.
        val newIntermediate = ca("root-int-2", 0, p.root)
        assertEquals("ok", health(start(listOf(leaf(newIntermediate), newIntermediate)), p.root.certificate).status)
    }

    @Test
    fun https_withADifferentRoot_failsAsTls() {
        val p = pki("root")
        val other = pki("other")
        assertTlsFailure(start(listOf(leaf(other.intermediate), other.intermediate)), p.root.certificate)
    }

    @Test
    fun https_withoutAPin_failsAsTls() {
        val p = pki()
        assertTlsFailure(start(listOf(leaf(p.intermediate), p.intermediate)), null)
    }

    @Test
    fun https_withWrongHostname_failsEvenThoughTheChainIsTrusted() {
        val p = pki()
        val wrongName = leaf(p.intermediate, host = "other.example")
        val url = start(listOf(wrongName, p.intermediate))
        assertTrue(trusts(p.root.certificate, chainOf(wrongName, p.intermediate)))
        assertTlsFailure(url, p.root.certificate)
    }

    // --- first contact ---------------------------------------------------------------------------------

    @Test
    fun probe_showsTheTopMostCertificate_andFlagsAnIntermediate() {
        val p = pki()
        val url = start(listOf(leaf(p.intermediate), p.intermediate))
        val chain = TlsProbe(2_000).fetch(url.host, url.port)
        assertEquals(2, chain.size)
        val candidate = TlsProbe.candidate(chain)
        assertEquals(p.intermediate.certificate, candidate.certificate)
        assertFalse(candidate.isRoot)
        assertEquals(Fingerprint.of(p.intermediate.certificate), candidate.fingerprint)
    }

    @Test
    fun probe_whenTheServerSendsItsRoot_pinsTheRoot() {
        val p = pki()
        val url = start(listOf(leaf(p.intermediate), p.intermediate, p.root))
        val candidate = TlsProbe.candidate(TlsProbe(2_000).fetch(url.host, url.port))
        assertTrue(candidate.isRoot)
        assertEquals(Fingerprint.of(p.root.certificate), candidate.fingerprint)
        // Once accepted, a later chain that does not send the root still validates against it.
        assertNotNull(candidate.certificate)
        assertTrue(trusts(candidate.certificate, chainOf(leaf(p.intermediate), p.intermediate)))
    }

    @Test
    fun expiredRoot_isRejected_evenThoughPkixIgnoresAnAnchorsDates() {
        val root = ca("short-root", 1, validForMs = HOUR_MS)
        val inter = ca("short-int", 0, root)
        val chain = chainOf(leaf(inter), inter)
        assertTrue(trusts(root.certificate, chain))
        clock.set(now.plusSeconds(2 * 3600))
        assertFalse(trusts(root.certificate, chain))
    }

    @Test
    fun expiredIntermediate_isRejected() {
        val root = ca("long-root", 1)
        val inter = ca("short-int", 0, root, validForMs = HOUR_MS)
        val chain = chainOf(leaf(inter), inter)
        assertTrue(trusts(root.certificate, chain))
        clock.set(now.plusSeconds(2 * 3600))
        assertFalse(trusts(root.certificate, chain))
    }

    @Test
    fun notYetValidLeaf_isRejected() {
        val p = pki()
        val chain = chainOf(leaf(p.intermediate), p.intermediate)
        clock.set(now.minusSeconds(3 * 3600)) // before the leaf's start (an hour before "now")
        assertFalse(trusts(p.root.certificate, chain))
    }

    // --- discovering the root over the same connection ---------------------------------------------------

    private fun discover(
        serverChain: List<HeldCertificate>,
        ca: MockResponse,
    ): Discovery {
        val (server, url) = tools.httpsServer(serverChain)
        TestPki.route(server, ca, emptyList())
        servers += server
        return TlsProbe(2_000).discover(url.host, url.port)
    }

    @Test
    fun discover_returnsThePresentedChain_andTheRootFromTheEndpoint() {
        val p = pki()
        val d = discover(listOf(leaf(p.intermediate), p.intermediate), TestPki.pem(p.root.certificatePem()))
        assertEquals(2, d.chain.size)
        assertEquals(p.root.certificate, d.root)
    }

    @Test
    fun discover_with404_hasNoRoot() {
        val p = pki()
        val d = discover(listOf(leaf(p.intermediate), p.intermediate), TestPki.notFound())
        assertEquals(2, d.chain.size)
        assertEquals(null, d.root)
    }

    @Test
    fun discover_ofARedirect_isNotFollowed_andHasNoRoot() {
        val p = pki()
        val redirect =
            MockResponse
                .Builder()
                .code(302)
                .addHeader("Location", "/login")
                .build()
        assertEquals(null, discover(listOf(leaf(p.intermediate), p.intermediate), redirect).root)
    }

    @Test
    fun discover_ofAnOversizedBody_isRefused() {
        val p = pki()
        try {
            discover(listOf(leaf(p.intermediate), p.intermediate), TestPki.pem("A".repeat(ROOT_MAX_BYTES.toInt() + 1)))
            fail("expected RootTooLargeException")
        } catch (_: RootTooLargeException) {
        }
    }

    @Test
    fun discover_ofABodyExactlyAtTheLimit_isNotRefused() {
        val p = pki()
        val d = discover(listOf(leaf(p.intermediate), p.intermediate), TestPki.pem("A".repeat(ROOT_MAX_BYTES.toInt())))
        assertEquals(null, d.root) // not a certificate, but not "too large" either
    }

    @Test
    fun discover_toAClosedPort_isAnIoError() {
        try {
            TlsProbe(500).discover("127.0.0.1", 1)
            fail("expected an IOException")
        } catch (_: java.io.IOException) {
        }
    }

    @Test
    fun probe_toAClosedPort_isAnIoError() {
        try {
            TlsProbe(500).fetch("127.0.0.1", 1)
            fail("expected an IOException")
        } catch (_: java.io.IOException) {
        }
    }

    private companion object {
        const val HOUR_MS = TestPki.HOUR_MS
        const val HEALTH =
            """{"status":"ok","version":"1.0.0","commit":"abc","schema_version":2,"db_ok":true,"counts":{"trackers":0,"events":0,"sync_log":0}}"""
    }
}
