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
import se.trackky.sync.AddressProblem
import se.trackky.sync.ApiTimeouts
import se.trackky.sync.DefaultApiFactory
import se.trackky.sync.ErrorKind
import se.trackky.sync.Fingerprint
import se.trackky.sync.SyncHarness
import se.trackky.sync.SyncRunner
import se.trackky.sync.SyncScheduler
import se.trackky.sync.SyncServices
import se.trackky.sync.SyncSettings
import se.trackky.sync.TEST_TOKEN
import se.trackky.sync.TestPki
import se.trackky.sync.TlsProbe
import java.time.Instant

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

    private fun vm() = SettingsViewModel(services)

    private fun SettingsViewModel.await(cond: (SettingsState) -> Boolean): SettingsState =
        runBlocking { withTimeout(10_000) { state.first(cond) } }

    private fun httpsServer(
        chain: List<HeldCertificate>,
        health: Boolean = true,
    ): String {
        val (server, url) = pki.httpsServer(chain)
        if (health) {
            server.enqueue(
                mockwebserver3.MockResponse
                    .Builder()
                    .code(200)
                    .body(HEALTH)
                    .build(),
            )
        }
        tlsServers += server
        return "https://127.0.0.1:${url.port}"
    }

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

    @Test
    fun syncNow_showsSuccess_andLastSuccessTime() {
        h.tokens.set(TEST_TOKEN)
        h.enqueueSync()
        val vm = vm()
        vm.syncNow()
        val s = vm.await { it.notice == Notice.SyncOk && it.lastSuccess != null }
        assertEquals("2026-12-19 12:00:00", s.lastSuccess)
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
}
