package se.trackky.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import timber.log.Timber
import java.net.InetAddress
import java.net.ServerSocket

/**
 * Home and remote address (task 031). The home address is plain http on 127.0.0.1 (a MockWebServer, or a closed
 * port for "not at home"); the remote one is https on `localhost`, whose leaf comes from the same root the app
 * pins. No sleeps: a closed port is refused at once, and every loop is bounded by the two addresses.
 */
@RunWith(RobolectricTestRunner::class)
class RemoteAddressTest {
    private lateinit var h: SyncHarness
    private val logged = mutableListOf<String>()
    private val pki = TestPki(java.time.Instant.parse("2026-12-19T12:00:00Z"))
    private val chain = pki.chain()
    private val extra = mutableListOf<MockWebServer>()
    private var network: Long? = 1L

    @Before
    fun setUp() {
        h = SyncHarness(ApplicationProvider.getApplicationContext<Context>())
        h.pins.set(chain.root.certificate)
        Timber.plant(
            object : Timber.Tree() {
                override fun log(
                    priority: Int,
                    tag: String?,
                    message: String,
                    t: Throwable?,
                ) {
                    logged += message
                }
            },
        )
    }

    @After
    fun tearDown() {
        Timber.uprootAll()
        extra.forEach { it.close() }
        h.close()
    }

    private fun closedPort(): Int = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

    private fun syncJson(): String =
        Wire.json.encodeToString(
            SyncResponse.serializer(),
            SyncResponse(
                emptyList(),
                emptyList(),
                Changes(emptyList(), emptyList()),
                "c1",
                false,
                "2026-12-19T12:00:00.000Z",
                "rid",
            ),
        )

    /** An https server for [host] under [signer]; answers [responses] in order (default: one good sync response). */
    private fun remote(
        host: String = "localhost",
        signer: TestPki.Chain = chain,
        responses: List<MockResponse> = listOf(ok()),
    ): HttpUrl {
        val leaf = pki.leaf(signer.intermediate, host)
        val (server, url) = pki.httpsServer(listOf(leaf, signer.intermediate))
        responses.forEach { server.enqueue(it) }
        extra += server
        return url.newBuilder().host("localhost").build()
    }

    private fun ok() =
        MockResponse
            .Builder()
            .code(200)
            .body(syncJson())
            .build()

    private fun setAddresses(
        homePort: Int,
        remote: HttpUrl?,
    ) {
        val s = h.prefs.state.value.settings
        h.prefs.updateSettings(
            s.copy(address = "http://127.0.0.1:$homePort", remoteAddress = remote?.toString()?.trimEnd('/').orEmpty()),
        )
    }

    private fun engine(): SyncEngine =
        SyncEngine(
            h.local,
            h.prefs,
            h.tokens,
            h.pins,
            DefaultApiFactory(h.clock, "0.1.0", ApiTimeouts(2_000, 2_000, 5_000), networkId = { network }),
            { "5c1d9f0e-7a43-4b0e-9d36-2f8b6a1c4e70" },
            h.syncLog,
            h.clock,
            h.network,
        ) { "00000000-0000-4000-8000-%012d".format(ids++) }

    private var ids = 1

    private fun run(e: SyncEngine = engine()) = runBlocking { e.run() }

    private fun fallbacks() = logged.count { "is not reachable" in it }

    @Test
    fun homeUnreachable_syncGoesThroughRemote_andIsLoggedByHostOnly() {
        val remote = remote()
        setAddresses(closedPort(), remote)
        val result = run()
        assertTrue(result.toString(), result is SyncResult.Success)
        assertEquals(Via.REMOTE, h.prefs.state.value.lastVia)
        val request = h.extraRequest(extra.single())
        assertEquals("Bearer $TEST_TOKEN", request.headers["Authorization"]) // the same token for both
        val line = logged.single { "via=remote" in it }
        assertTrue(line, "host=localhost" in line && "request=00000000-0000-4000-8000-" in line)
        assertFalse(logged.any { TEST_TOKEN in it })
    }

    @Test
    fun homeAnswers_remoteIsNeverTouched() {
        val remote = remote()
        setAddresses(h.server.port, remote)
        h.enqueueSync()
        assertTrue(run() is SyncResult.Success)
        assertEquals(Via.HOME, h.prefs.state.value.lastVia)
        assertEquals(0, extra.single().requestCount)
    }

    @Test
    fun httpErrorsFromHome_doNotFallBack() {
        for ((status, kind) in listOf(401 to ErrorKind.AUTH, 500 to ErrorKind.SERVER, 400 to ErrorKind.BAD_REQUEST)) {
            val remote = remote()
            setAddresses(h.server.port, remote)
            h.enqueue(status, "{\"error\":\"x\",\"code\":\"c\",\"request_id\":\"r\"}")
            val result = run() as SyncResult.Failure
            assertEquals("status $status", kind, result.kind)
            assertEquals("status $status", 0, extra.last().requestCount)
            assertEquals(0, fallbacks())
        }
    }

    @Test
    fun withoutARemoteAddress_aDeadHomeIsJustOffline() {
        setAddresses(closedPort(), null)
        val result = run() as SyncResult.Failure
        assertEquals(ErrorKind.NETWORK, result.kind)
        assertNull(h.prefs.state.value.lastVia)
        assertEquals(0, fallbacks())
    }

    @Test
    fun bothUnreachable_isOneNetworkFailure_withTwoAttemptsAtMost() {
        val deadRemote = closedPort().let { "https://localhost:$it".toHttpUrl() }
        setAddresses(closedPort(), deadRemote)
        val result = run() as SyncResult.Failure
        assertEquals(ErrorKind.NETWORK, result.kind)
        assertEquals(1, fallbacks())
    }

    @Test
    fun theSecondSyncOnTheSameNetwork_triesTheAddressThatWorkedFirst() {
        val remote = remote(responses = listOf(ok(), ok()))
        setAddresses(closedPort(), remote)
        val e = engine()
        assertTrue(run(e) is SyncResult.Success)
        assertEquals(1, fallbacks())
        assertTrue(run(e) is SyncResult.Success)
        assertEquals("the second sync went straight to remote", 1, fallbacks())
        assertEquals(2, extra.single().requestCount)
    }

    @Test
    fun aNetworkChange_resetsTheChoice() {
        val remote = remote(responses = listOf(ok(), ok(), ok()))
        setAddresses(closedPort(), remote)
        val e = engine()
        assertTrue(run(e) is SyncResult.Success)
        assertEquals(1, fallbacks())
        network = 2L // another Wi-Fi: home is tried first again
        assertTrue(run(e) is SyncResult.Success)
        assertEquals(2, fallbacks())
        assertTrue(run(e) is SyncResult.Success)
        assertEquals("same network again: remembered", 2, fallbacks())
    }

    @Test
    fun aRemoteCertificateFromAnotherRoot_isATlsFailure_withoutFallingBackToAnythingWeaker() {
        val foreign = remote(signer = pki.chain("foreign"))
        setAddresses(closedPort(), foreign)
        val result = run() as SyncResult.Failure
        assertEquals(ErrorKind.TLS, result.kind)
        assertTrue(ErrorKind.TLS.blocksUntilSettingsChange)
        assertEquals(0, extra.single().requestCount)
    }

    @Test
    fun aRemoteCertificateForTheWrongHostname_isATlsFailure() {
        val wrongName = remote(host = "other.example")
        setAddresses(closedPort(), wrongName)
        val result = run() as SyncResult.Failure
        assertEquals(ErrorKind.TLS, result.kind)
        assertEquals(0, extra.single().requestCount)
    }

    @Test
    fun aTlsFailureOnHome_doesNotFallBack() {
        // Home is https with a foreign root; remote would work, but a TLS failure is final.
        val foreignHome = pki.chain("foreign")
        val (home, homeUrl) =
            pki.httpsServer(
                listOf(pki.leaf(foreignHome.intermediate, "127.0.0.1"), foreignHome.intermediate),
            )
        extra += home
        val remote = remote()
        h.prefs.updateSettings(
            h.prefs.state.value.settings.copy(
                address = homeUrl.toString().trimEnd('/'),
                remoteAddress = remote.toString().trimEnd('/'),
            ),
        )
        val result = run() as SyncResult.Failure
        assertEquals(ErrorKind.TLS, result.kind)
        assertEquals(0, extra.last().requestCount)
        assertEquals(0, fallbacks())
    }

    @Test
    fun anHttpRemote_inTheSettings_isAConfigFailureAndNothingIsSent() {
        setAddresses(h.server.port, "http://127.0.0.1:1".toHttpUrl())
        h.prefs.updateSettings(
            h.prefs.state.value.settings
                .copy(remoteAddress = "http://127.0.0.1:1"),
        )
        val result = run() as SyncResult.Failure
        assertEquals(ErrorKind.CONFIG, result.kind)
        assertEquals(0, h.server.requestCount)
    }

    @Test
    fun theRemoteAddress_survivesRestart_andOldPreferencesStillLoad() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = "old-prefs"
        context
            .getSharedPreferences(file, Context.MODE_PRIVATE)
            .edit()
            .putString("address", "https://192.168.1.50:8443")
            .putBoolean("enabled", true)
            .putString("interval", "1h")
            .putString("cursor", "cur")
            .commit()
        val old = SyncPrefs(context.getSharedPreferences(file, Context.MODE_PRIVATE)).state.value
        assertEquals("https://192.168.1.50:8443", old.settings.address)
        assertTrue(old.settings.enabled)
        assertEquals(SyncInterval.HOUR_1, old.settings.interval)
        assertEquals("cur", old.cursor)
        assertEquals("", old.settings.remoteAddress)
        assertNull(old.lastVia)

        val prefs = SyncPrefs(context.getSharedPreferences(file, Context.MODE_PRIVATE))
        prefs.updateSettings(
            prefs.state.value.settings
                .copy(remoteAddress = "https://100.64.1.2"),
        )
        prefs.setLastVia(Via.REMOTE)
        val again = SyncPrefs(context.getSharedPreferences(file, Context.MODE_PRIVATE)).state.value
        assertEquals("https://100.64.1.2", again.settings.remoteAddress)
        assertEquals(Via.REMOTE, again.lastVia)
        assertEquals("https://192.168.1.50:8443", again.settings.address)
    }

    @Test
    fun changingTheServer_forgetsWhichAddressWasUsed() {
        h.prefs.setLastVia(Via.REMOTE)
        h.prefs.resetForNewServer(
            h.prefs.state.value.settings
                .copy(address = "https://other"),
        )
        assertNull(h.prefs.state.value.lastVia)
    }

    @Test
    fun theAddressMemory_isPerNetwork_andBounded() {
        var net: Long? = 7
        val memory = AddressMemory { net }
        assertEquals(listOf(Via.HOME, Via.REMOTE), memory.order())
        memory.worked(Via.REMOTE)
        assertEquals(listOf(Via.REMOTE, Via.HOME), memory.order())
        net = null // no network at all is a network of its own
        assertEquals(listOf(Via.HOME, Via.REMOTE), memory.order())
        memory.worked(Via.REMOTE)
        net = 7
        assertEquals(listOf(Via.HOME, Via.REMOTE), memory.order())
    }
}
