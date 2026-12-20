package se.trackky.ui.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.display.TimeFormat
import se.trackky.display.TimeFormatter
import se.trackky.sync.AddressProblem
import se.trackky.sync.ApiTimeouts
import se.trackky.sync.DefaultApiFactory
import se.trackky.sync.ErrorKind
import se.trackky.sync.Fingerprint
import se.trackky.sync.PinStatus
import se.trackky.sync.SyncHarness
import se.trackky.sync.SyncInterval
import se.trackky.sync.SyncRunner
import se.trackky.sync.SyncScheduler
import se.trackky.sync.SyncServices
import se.trackky.sync.SyncSettings
import se.trackky.sync.TEST_TOKEN
import se.trackky.sync.TestPki
import se.trackky.sync.TlsProbe
import java.time.Instant
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SettingsViewModelTest {
    private lateinit var context: Context
    private lateinit var h: SyncHarness
    private lateinit var services: SyncServices
    private val pki = TestPki(Instant.parse("2026-12-19T12:00:00Z"))
    private val tlsServers = mutableListOf<MockWebServer>()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        context = ApplicationProvider.getApplicationContext()
        h = SyncHarness(context)
        h.tokens.clear()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        services =
            SyncServices(
                h.prefs,
                h.tokens,
                h.pins,
                SyncRunner(h.engine, h.prefs, h.network),
                SyncScheduler(lazyOf(WorkManager.getInstance(context))),
                h.syncLog,
                TlsProbe(2_000),
                DefaultApiFactory(h.clock, "0.1.0", ApiTimeouts(2_000, 2_000, 5_000)),
                h.clock,
                h.network,
            ) { "00000000-0000-4000-8000-0000000000aa" }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        tlsServers.forEach { it.close() }
        h.close()
    }

    private fun vm() = SettingsViewModel(services, TimeFormatter({ TimeFormat.H24 }, { false }, h.clock, { Locale.US }))

    private fun SettingsViewModel.await(cond: (SettingsState) -> Boolean): SettingsState =
        runBlocking { withTimeout(10_000) { state.first(cond) } }

    /** [ca] is what `GET /trackky-ca.crt` answers (default: 404, an old server). */
    private fun httpsServer(
        chain: List<HeldCertificate>,
        health: Boolean = true,
        ca: MockResponse = TestPki.notFound(),
    ): String {
        val (server, url) = pki.httpsServer(chain)
        val healthResponses =
            if (health) {
                listOf(
                    MockResponse
                        .Builder()
                        .code(200)
                        .body(HEALTH)
                        .build(),
                )
            } else {
                emptyList()
            }
        TestPki.route(server, ca, healthResponses)
        tlsServers += server
        return "https://127.0.0.1:${url.port}"
    }

    private fun pemOf(cert: HeldCertificate) = TestPki.pem(cert.certificatePem())

    @Test
    fun addressProblems_areShownWhileTyping_andDependOnThePlainHttpToggle() {
        val vm = vm()
        vm.onAllowPlainHttp(false)
        vm.onAddress("http://192.168.1.50")
        assertEquals(AddressProblem.PLAIN_HTTP_OFF, vm.state.value.addressProblem)
        vm.onAllowPlainHttp(true)
        assertNull(vm.state.value.addressProblem)
        vm.onAddress("http://8.8.8.8")
        assertEquals(AddressProblem.PLAIN_HTTP_NOT_PRIVATE, vm.state.value.addressProblem)
        vm.onAddress("ftp://x")
        assertEquals(AddressProblem.BAD_SCHEME, vm.state.value.addressProblem)
    }

    @Test
    fun save_rejectsAnInvalidAddress_andStoresNothing() {
        val vm = vm()
        vm.onAddress("not a url")
        vm.onToken("some-secret-token-value")
        vm.save()
        assertEquals(Notice.AddressInvalid(AddressProblem.NOT_A_URL), vm.state.value.notice)
        assertNull(h.tokens.get())
    }

    @Test
    fun theToken_isStoredEncryptedPath_butNeverAppearsInState() {
        val vm = vm()
        vm.onAddress("http://127.0.0.1:${h.server.port}")
        vm.onAllowPlainHttp(true)
        vm.onToken(TEST_TOKEN)
        vm.save()
        assertEquals(TEST_TOKEN, h.tokens.get())
        assertTrue(vm.state.value.tokenSet)
        assertEquals("", vm.tokenDraft.value)
        assertFalse(
            vm.state.value
                .toString()
                .contains(TEST_TOKEN),
        )
        vm.clearToken()
        assertNull(h.tokens.get())
        assertFalse(vm.state.value.tokenSet)
    }

    @Test
    fun savingChangedSettings_liftsABlock_andANewServerForgetsPinAndCursor() {
        h.tokens.set(TEST_TOKEN)
        h.prefs.setBlocked("auth")
        h.prefs.setCursor("old")
        h.pins.set(
            HeldCertificate
                .Builder()
                .commonName("x")
                .build()
                .certificate,
        )
        val vm = vm()
        assertTrue(vm.state.value.blocked)
        vm.save() // same server
        assertFalse(vm.state.value.blocked)
        assertEquals("old", h.prefs.state.value.cursor)
        assertNotNull(h.pins.get())
        vm.onAddress("http://127.0.0.1:1")
        vm.save()
        assertNull(h.prefs.state.value.cursor)
        assertNull(h.pins.get())
    }

    @Test
    fun testConnection_overPlainHttp_callsHealthWithoutAToken() {
        h.enqueue(200, HEALTH)
        val vm = vm()
        vm.testConnection()
        assertEquals(Notice.ConnectionOk("1.0.0"), vm.await { it.notice is Notice.ConnectionOk }.notice)
        val request = h.server.takeRequest(2, java.util.concurrent.TimeUnit.SECONDS)!!
        assertEquals("/api/health", request.url.encodedPath)
        assertNull(request.headers["Authorization"])
        assertEquals("0.1.0", request.headers["X-Client-Version"])
    }

    @Test
    fun testConnection_overHttpsFirstTime_asksToConfirmTheRootFingerprint_thenPinsIt() {
        val chain = pki.chain()
        val address = httpsServer(listOf(pki.leaf(chain.intermediate), chain.intermediate, chain.root))
        val vm = vm()
        vm.onAddress(address)
        vm.testConnection()
        val prompt = vm.await { it.pinPrompt != null }.pinPrompt!!
        assertEquals(Fingerprint.of(chain.root.certificate), prompt.fingerprint)
        assertTrue(prompt.isRoot)
        assertNull(prompt.previousFingerprint)
        assertNull(h.pins.get()) // nothing is trusted until the user accepts

        vm.acceptPin()
        assertEquals(chain.root.certificate, h.pins.get())
        val done = vm.await { it.notice is Notice.ConnectionOk }
        assertEquals(Fingerprint.of(chain.root.certificate), done.pinnedFingerprint)
        assertNull(done.pinPrompt)
    }

    @Test
    fun declining_thePin_trustsNothing() {
        val chain = pki.chain()
        val vm = vm()
        vm.onAddress(httpsServer(listOf(pki.leaf(chain.intermediate), chain.intermediate, chain.root), health = false))
        vm.testConnection()
        vm.await { it.pinPrompt != null }
        vm.dismissPin()
        assertNull(vm.state.value.pinPrompt)
        assertNull(h.pins.get())
    }

    @Test
    fun serverWithoutItsRoot_showsTheTopMostCertificate_asNotRoot() {
        val chain = pki.chain()
        val vm = vm()
        vm.onAddress(httpsServer(listOf(pki.leaf(chain.intermediate), chain.intermediate), health = false))
        vm.testConnection()
        val prompt = vm.await { it.pinPrompt != null }.pinPrompt!!
        assertFalse(prompt.isRoot)
        assertEquals(Fingerprint.of(chain.intermediate.certificate), prompt.fingerprint)
    }

    @Test
    fun aChangedRoot_failsAsTls_withARepinOption_thatShowsBothFingerprints() {
        val oldChain = pki.chain("old")
        val newChain = pki.chain("new")
        h.pins.set(oldChain.root.certificate)
        val address =
            httpsServer(listOf(pki.leaf(newChain.intermediate), newChain.intermediate, newChain.root), health = false)
        h.prefs.updateSettings(SyncSettings(address, allowPlainHttp = false, enabled = true)) // the pinned server
        val vm = vm()
        vm.testConnection()
        val failed = vm.await { it.notice is Notice.ConnectionFailed }.notice as Notice.ConnectionFailed
        assertEquals(ErrorKind.TLS, failed.kind)
        assertTrue(failed.canRepin)
        assertEquals(Fingerprint.of(oldChain.root.certificate), vm.state.value.pinnedFingerprint)

        vm.repin()
        val prompt = vm.await { it.pinPrompt != null }.pinPrompt!!
        assertEquals(Fingerprint.of(newChain.root.certificate), prompt.fingerprint)
        assertEquals(Fingerprint.of(oldChain.root.certificate), prompt.previousFingerprint)
        assertEquals(oldChain.root.certificate, h.pins.get()) // still the old one until accepted
    }

    // --- root CA pinning (task 016) ---------------------------------------------------------------------

    @Test
    fun firstContact_withTheRootEndpoint_offersTheRoot_evenThoughTheServerSendsOnlyLeafAndIntermediate() {
        val chain = pki.chain()
        val vm = vm()
        vm.onAddress(httpsServer(listOf(pki.leaf(chain.intermediate), chain.intermediate), ca = pemOf(chain.root)))
        vm.testConnection()
        val prompt = vm.await { it.pinPrompt != null }.pinPrompt!!
        assertTrue(prompt.isRoot)
        assertEquals(Fingerprint.of(chain.root.certificate), prompt.fingerprint)
        assertEquals("2027-12-19", prompt.expires) // TestPki roots are valid for a year from "now"
        assertNull(h.pins.get())

        vm.acceptPin()
        assertEquals(chain.root.certificate, h.pins.get())
        assertFalse(h.pins.isFallback())
        val done = vm.await { it.notice is Notice.ConnectionOk }
        assertEquals(PinStatus.ROOT, done.pinStatus)
    }

    @Test
    fun aRootThatDoesNotSignThePresentedChain_isRefused_andNothingIsOffered() {
        val real = pki.chain("real")
        val other = pki.chain("other")
        val vm = vm()
        vm.onAddress(httpsServer(listOf(pki.leaf(real.intermediate), real.intermediate), ca = pemOf(other.root)))
        vm.testConnection()
        val failed = vm.await { it.notice is Notice.ConnectionFailed }
        val notice = failed.notice as Notice.ConnectionFailed
        assertEquals(ErrorKind.TLS, notice.kind)
        assertTrue(notice.message, notice.message.contains("does not sign"))
        assertNull(failed.pinPrompt)
        assertNull(h.pins.get())
    }

    @Test
    fun anOfferedCertificateThatIsNotSelfSigned_isRefused() {
        val chain = pki.chain()
        val vm = vm()
        vm.onAddress(
            httpsServer(listOf(pki.leaf(chain.intermediate), chain.intermediate), ca = pemOf(chain.intermediate)),
        )
        vm.testConnection()
        val notice = vm.await { it.notice is Notice.ConnectionFailed }.notice as Notice.ConnectionFailed
        assertTrue(notice.message, notice.message.contains("not a self-signed root"))
        assertNull(h.pins.get())
    }

    @Test
    fun anExpiredOfferedRoot_isRefused() {
        val expired = pki.ca("old-root", 1, validForMs = TestPki.HOUR_MS)
        val inter = pki.ca("old-int", 0, expired)
        val vm = vm()
        vm.onAddress(httpsServer(listOf(pki.leaf(inter), inter), ca = pemOf(expired)))
        h.clock.set(Instant.parse("2026-12-19T14:00:00Z"))
        vm.testConnection()
        val failed = vm.await { it.notice is Notice.ConnectionFailed || it.pinPrompt != null }
        assertNull(failed.pinPrompt)
        assertNull(h.pins.get())
    }

    @Test
    fun endpointMissing_fallsBackToTheLastCertificateOfTheChain_andMarksTheFallback() {
        val chain = pki.chain()
        val vm = vm()
        vm.onAddress(httpsServer(listOf(pki.leaf(chain.intermediate), chain.intermediate), ca = TestPki.notFound()))
        vm.testConnection()
        val prompt = vm.await { it.pinPrompt != null }.pinPrompt!!
        assertFalse(prompt.isRoot)
        vm.acceptPin()
        assertTrue(h.pins.isFallback())
        assertEquals(PinStatus.FALLBACK, vm.await { it.notice is Notice.ConnectionOk }.pinStatus)
    }

    @Test
    fun endpointAnswersWithNonCertificate_fallsBack() {
        val chain = pki.chain()
        val vm = vm()
        vm.onAddress(
            httpsServer(
                listOf(pki.leaf(chain.intermediate), chain.intermediate),
                ca = TestPki.pem("<html>login</html>"),
            ),
        )
        vm.testConnection()
        assertFalse(vm.await { it.pinPrompt != null }.pinPrompt!!.isRoot)
    }

    @Test
    fun anOversizedRootResponse_isRefused() {
        val chain = pki.chain()
        val vm = vm()
        vm.onAddress(
            httpsServer(listOf(pki.leaf(chain.intermediate), chain.intermediate), ca = TestPki.pem("A".repeat(20_000))),
        )
        vm.testConnection()
        val failed = vm.await { it.notice is Notice.ConnectionFailed }
        assertTrue((failed.notice as Notice.ConnectionFailed).message.contains("16 KB"))
        assertNull(failed.pinPrompt)
        assertNull(h.pins.get())
    }

    @Test
    fun anOldIntermediatePin_needsARepin_isNotUsed_andRepinOffersTheRoot() {
        val chain = pki.chain()
        h.pins.set(chain.intermediate.certificate) // what versions before task 016 stored
        val address = httpsServer(listOf(pki.leaf(chain.intermediate), chain.intermediate), ca = pemOf(chain.root))
        h.prefs.updateSettings(SyncSettings(address, allowPlainHttp = false, enabled = true))
        val vm = vm()
        assertEquals(PinStatus.OUTDATED, vm.state.value.pinStatus)

        // Connection test: no health request over the old pin, the root is offered instead.
        vm.testConnection()
        val prompt = vm.await { it.pinPrompt != null }.pinPrompt!!
        assertTrue(prompt.isRoot)
        assertEquals(Fingerprint.of(chain.intermediate.certificate), prompt.previousFingerprint)
        assertEquals(chain.intermediate.certificate, h.pins.get()) // nothing replaced silently

        vm.acceptPin()
        assertEquals(chain.root.certificate, h.pins.get())
        assertEquals(PinStatus.ROOT, vm.await { it.notice is Notice.ConnectionOk }.pinStatus)
    }

    @Test
    fun anOldIntermediatePin_blocksTheSync_withARepinMessage() {
        val chain = pki.chain()
        h.pins.set(chain.intermediate.certificate)
        h.tokens.set(TEST_TOKEN)
        val address = httpsServer(listOf(pki.leaf(chain.intermediate), chain.intermediate), health = false)
        h.prefs.updateSettings(SyncSettings(address, allowPlainHttp = false, enabled = true))
        val vm = vm()
        vm.syncNow()
        val s = vm.await { it.notice is Notice.SyncFailed }
        val notice = s.notice as Notice.SyncFailed
        assertEquals(ErrorKind.TLS, notice.kind)
        assertTrue(notice.message.contains("re-pin"))
        assertTrue(s.blocked)
    }

    @Test
    fun aKnownFallbackPin_isNotOutdated_andStillWorks() {
        val chain = pki.chain()
        h.pins.set(chain.intermediate.certificate, fallback = true)
        val address = httpsServer(listOf(pki.leaf(chain.intermediate), chain.intermediate))
        h.prefs.updateSettings(SyncSettings(address, allowPlainHttp = false, enabled = true))
        val vm = vm()
        assertEquals(PinStatus.FALLBACK, vm.state.value.pinStatus)
        vm.testConnection()
        vm.await { it.notice is Notice.ConnectionOk }
    }

    @Test
    fun syncNow_showsSuccess_andLastSuccessTime() {
        h.tokens.set(TEST_TOKEN)
        h.enqueueSync()
        val vm = vm()
        vm.syncNow()
        val s = vm.await { it.notice == Notice.SyncOk && it.lastSuccess != null }
        assertEquals("Dec 19, 2026, 12:00", s.lastSuccess)
        assertNull(s.lastError)
    }

    @Test
    fun syncNow_failure_showsTheErrorWithItsRequestId() {
        h.tokens.set(TEST_TOKEN)
        h.enqueue(401, """{"error":"missing or invalid API token","code":"unauthorized","request_id":"srv-req-7"}""")
        val vm = vm()
        vm.syncNow()
        val s = vm.await { it.lastError != null }
        assertEquals("srv-req-7", s.lastError!!.requestId)
        assertEquals("auth:unauthorized", s.lastError.errorClass)
        assertTrue(s.blocked)
        assertEquals(Notice.SyncFailed(ErrorKind.AUTH, "unauthorized: missing or invalid API token"), s.notice)
    }

    @Test
    fun syncNow_whenSyncIsOff_doesNothing() {
        h.prefs.updateSettings(SyncSettings(h.prefs.state.value.settings.address, true, enabled = false))
        val vm = vm()
        vm.syncNow()
        assertEquals(Notice.SyncOff, vm.await { it.notice != null }.notice)
        assertEquals(0, h.server.requestCount)
    }

    @Test
    fun switchingSyncOn_schedulesWork_andOffCancelsIt() {
        val vm = vm()
        vm.onEnabled(false)
        assertFalse(vm.state.value.enabled)
        vm.onEnabled(true)
        assertTrue(vm.state.value.enabled)
        val wm = WorkManager.getInstance(context)
        assertEquals(1, wm.getWorkInfosForUniqueWork(SyncScheduler.PERIODIC).get().size)
        vm.onEnabled(false)
        assertTrue(wm.getWorkInfosForUniqueWork(SyncScheduler.PERIODIC).get().all { it.state.isFinished })
    }

    @Test
    fun syncNow_withoutThePermission_asksForIt_andMakesNoRequest_thenRunsWhenGranted() {
        h.tokens.set(TEST_TOKEN)
        h.network.granted = false
        val vm = vm()
        vm.syncNow()
        assertTrue(vm.state.value.permissionRequest)
        assertEquals(0, h.server.requestCount)
        vm.onPermissionRequestLaunched()
        assertFalse(vm.state.value.permissionRequest)

        h.network.granted = true
        h.enqueueSync()
        vm.onPermissionResult(true)
        vm.await { it.notice == Notice.SyncOk }
        assertFalse(vm.state.value.permissionDenied)
    }

    @Test
    fun testConnection_denied_showsTheRationale_andMakesNoRequest() {
        h.network.granted = false
        val vm = vm()
        vm.testConnection()
        assertTrue(vm.state.value.permissionRequest)
        vm.onPermissionResult(false)
        assertTrue(vm.state.value.permissionDenied)
        assertEquals(0, h.server.requestCount)
    }

    @Test
    fun switchingSyncOn_withoutThePermission_staysOffUntilAllowed() {
        h.prefs.updateSettings(SyncSettings(h.prefs.state.value.settings.address, true, enabled = false))
        h.network.granted = false
        val vm = vm()
        vm.onEnabled(true)
        assertTrue(vm.state.value.permissionRequest)
        assertFalse(vm.state.value.enabled)
        vm.onPermissionResult(false)
        assertFalse(vm.state.value.enabled)
        assertTrue(vm.state.value.permissionDenied)

        h.network.granted = true
        vm.onEnabled(true)
        assertTrue(vm.state.value.enabled)
        assertFalse(vm.state.value.permissionDenied)
    }

    @Test
    fun resumingSettings_afterGrantingInSystemSettings_hidesTheRationale_andLiftsTheBlock() {
        h.network.granted = false
        val vm = vm()
        vm.testConnection()
        vm.onPermissionResult(false)
        h.prefs.setBlocked("permission")
        assertTrue(vm.state.value.blocked)

        vm.onResume()
        assertTrue(vm.state.value.permissionDenied)

        h.network.granted = true
        vm.onResume()
        assertFalse(vm.state.value.permissionDenied)
        assertFalse(vm.state.value.blocked)
    }

    private companion object {
        const val HEALTH =
            """{"status":"ok","version":"1.0.0","commit":"abc","schema_version":2,"db_ok":true,"counts":{"trackers":0,"events":0,"sync_log":0}}"""
    }

    @Test
    fun hostAndPort_composeTheAddress_andAnEmptyPortIsTheDefault() {
        val vm = vm()
        vm.onAddress("")
        vm.onHost("192.168.1.50")
        assertEquals("https://192.168.1.50", vm.state.value.address)
        assertNull(vm.state.value.addressProblem)
        vm.onPort("8443")
        assertEquals("https://192.168.1.50:8443", vm.state.value.address)
        vm.onPort("")
        assertEquals("https://192.168.1.50", vm.state.value.address)
    }

    @Test
    fun portProblems_areShown_andNonDigitsAreDropped() {
        val vm = vm()
        vm.onAddress("")
        vm.onHost("pi.local")
        vm.onPort("70000")
        assertEquals(AddressProblem.BAD_PORT, vm.state.value.addressProblem)
        vm.onPort("0")
        assertEquals(AddressProblem.BAD_PORT, vm.state.value.addressProblem)
        vm.onPort("84a43")
        assertEquals("8443", vm.state.value.port)
        assertNull(vm.state.value.addressProblem)
        vm.onPort("70000")
        vm.save()
        assertEquals(Notice.AddressInvalid(AddressProblem.BAD_PORT), vm.state.value.notice)
    }

    @Test
    fun aPastedUrlOrHostColonPort_isSplitOverTheFields() {
        val vm = vm()
        vm.onAddress("")
        vm.onHost("https://pi.local:8443")
        assertEquals(
            Triple("https", "pi.local", "8443"),
            Triple(vm.state.value.scheme, vm.state.value.host, vm.state.value.port),
        )
        vm.onHost("10.0.0.7:9000")
        assertEquals(Pair("10.0.0.7", "9000"), Pair(vm.state.value.host, vm.state.value.port))
        vm.onHost("10.0.0.7:") // still typing the port: the colon stays out of the field, host is kept as typed
        assertEquals("10.0.0.7:", vm.state.value.host)
    }

    @Test
    fun plainHttp_needsTheToggle_andSwitchingItOffGoesBackToHttps() {
        val vm = vm()
        vm.onAddress("")
        vm.onAllowPlainHttp(false)
        vm.onHost("192.168.1.50")
        vm.onScheme("http")
        assertEquals(AddressProblem.PLAIN_HTTP_OFF, vm.state.value.addressProblem)
        vm.onAllowPlainHttp(true)
        assertNull(vm.state.value.addressProblem)
        vm.onHost("8.8.8.8")
        assertEquals(AddressProblem.PLAIN_HTTP_NOT_PRIVATE, vm.state.value.addressProblem)
        vm.onAllowPlainHttp(false)
        assertEquals("https", vm.state.value.scheme)
    }

    @Test
    fun anOldStoredUrl_isShownAsHostAndPort_withoutUserAction() {
        h.prefs.updateSettings(SyncSettings("https://192.168.1.50:8443", false, true))
        val s = vm().state.value
        assertEquals(Triple("https", "192.168.1.50", "8443"), Triple(s.scheme, s.host, s.port))
        h.prefs.updateSettings(SyncSettings("https://pi.local", false, true))
        val t = vm().state.value
        assertEquals(Pair("pi.local", ""), Pair(t.host, t.port))
    }

    @Test
    fun changingHostOrPort_clearsPinAndCursor_butTheSameServerDoesNot() {
        h.prefs.updateSettings(SyncSettings("https://192.168.1.50", false, true))
        h.prefs.setCursor("c1")
        h.pins.set(
            HeldCertificate
                .Builder()
                .commonName("x")
                .build()
                .certificate,
        )
        val vm = vm()
        vm.save()
        assertEquals("c1", h.prefs.state.value.cursor)
        vm.onPort("443") // explicit default port: same server
        vm.save()
        assertEquals("c1", h.prefs.state.value.cursor)
        assertNotNull(h.pins.get())
        vm.onPort("8443")
        vm.save()
        assertNull(h.prefs.state.value.cursor)
        assertNull(h.pins.get())
        assertEquals("https://192.168.1.50:8443", h.prefs.state.value.settings.address)
        h.prefs.setCursor("c2")
        h.pins.set(
            HeldCertificate
                .Builder()
                .commonName("x")
                .build()
                .certificate,
        )
        vm.onHost("192.168.1.51")
        vm.save()
        assertNull(h.prefs.state.value.cursor)
        assertNull(h.pins.get())
    }

    @Test
    fun interval_isStoredAtOnce_andReschedulesThePeriodicWork() {
        h.prefs.updateSettings(SyncSettings("https://192.168.1.50", false, true))
        services.scheduler.settingsChanged(true)
        val vm = vm()
        assertEquals(SyncInterval.MIN_15, vm.state.value.interval)
        vm.onInterval(SyncInterval.HOUR_6)
        assertEquals(SyncInterval.HOUR_6, vm.state.value.interval)
        assertEquals(SyncInterval.HOUR_6, h.prefs.state.value.settings.interval)
        val wm = WorkManager.getInstance(context)
        val periodic = wm.getWorkInfosForUniqueWork(SyncScheduler.PERIODIC).get().single { !it.state.isFinished }
        assertEquals(
            java.util.concurrent.TimeUnit.HOURS
                .toMillis(6),
            periodic.periodicityInfo!!.repeatIntervalMillis,
        )
        vm.onInterval(SyncInterval.MANUAL)
        assertTrue(wm.getWorkInfosForUniqueWork(SyncScheduler.PERIODIC).get().all { it.state.isFinished })
    }

    @Test
    fun theLog_hasTheHostAndIntervalChanges_butNeverTheToken() {
        val lines = mutableListOf<String>()
        val tree =
            object : timber.log.Timber.Tree() {
                override fun log(
                    priority: Int,
                    tag: String?,
                    message: String,
                    t: Throwable?,
                ) {
                    lines += message
                }
            }
        timber.log.Timber.plant(tree)
        try {
            val vm = vm()
            vm.onAllowPlainHttp(true)
            vm.onScheme("http")
            vm.onHost("192.168.1.77")
            vm.onPort("8080")
            vm.onToken(TEST_TOKEN)
            vm.save()
            vm.onInterval(SyncInterval.HOUR_1)
            assertTrue(lines.toString(), lines.any { it.contains("host=192.168.1.77") })
            assertTrue(lines.toString(), lines.any { it.contains("interval changed: 1h") })
            assertTrue(lines.none { it.contains(TEST_TOKEN) })
        } finally {
            timber.log.Timber.uproot(tree)
        }
    }

    @Test
    fun theRemoteAddress_isSavedAndShown_andBlankMeansNone() {
        val vm = vm()
        vm.onRemoteHost("pi.tail1234.ts.net")
        vm.onRemotePort("8443")
        assertNull(vm.state.value.remoteProblem)
        vm.save()
        assertEquals("https://pi.tail1234.ts.net:8443", h.prefs.state.value.settings.remoteAddress)
        assertEquals(Notice.Saved, vm.state.value.notice)
        assertEquals("pi.tail1234.ts.net", vm().state.value.remoteHost)
        assertEquals("8443", vm().state.value.remotePort)
        val again = vm()
        again.onRemoteHost("")
        again.onRemotePort("")
        again.save()
        assertEquals("", h.prefs.state.value.settings.remoteAddress)
    }

    @Test
    fun aPastedRemoteAddress_isSplitIntoHostAndPort() {
        val vm = vm()
        vm.onRemoteHost("https://100.64.1.2:8443")
        assertEquals("100.64.1.2", vm.state.value.remoteHost)
        assertEquals("8443", vm.state.value.remotePort)
        vm.onRemoteHost("100.64.1.2:9443")
        assertEquals("9443", vm.state.value.remotePort)
    }

    @Test
    fun anInvalidRemote_isShownWhileTyping_andNothingIsSaved() {
        for (host in listOf("pi.ts.net/path", "u@pi.ts.net", "a b")) {
            val vm = vm()
            vm.onRemoteHost(host)
            assertNotNull(host, vm.state.value.remoteProblem)
            vm.save()
            assertEquals(host, true, vm.state.value.notice is Notice.RemoteInvalid)
            assertEquals(host, "", h.prefs.state.value.settings.remoteAddress)
        }
        val vm = vm()
        vm.onRemoteHost("100.64.1.2")
        vm.onRemotePort("70000")
        assertEquals(AddressProblem.BAD_PORT, vm.state.value.remoteProblem)
        vm.save()
        assertEquals("", h.prefs.state.value.settings.remoteAddress)
    }

    @Test
    fun theStatus_showsWhichAddressWasUsedLast() {
        val vm = vm()
        assertNull(vm.state.value.lastVia)
        h.prefs.setLastVia(se.trackky.sync.Via.REMOTE)
        assertEquals(se.trackky.sync.Via.REMOTE, vm.state.value.lastVia)
    }

    @Test
    fun changingOnlyTheRemote_keepsThePinAndTheCursor() {
        h.tokens.set(TEST_TOKEN)
        h.prefs.setCursor("keep")
        h.pins.set(
            HeldCertificate
                .Builder()
                .commonName("x")
                .build()
                .certificate,
        )
        val vm = vm()
        vm.onRemoteHost("100.64.1.2")
        vm.save()
        assertEquals("keep", h.prefs.state.value.cursor)
        assertNotNull(h.pins.get())
    }
}
