package se.trackky.ui.setup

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
import se.trackky.sync.ApiTimeouts
import se.trackky.sync.Changes
import se.trackky.sync.DefaultApiFactory
import se.trackky.sync.Fingerprint
import se.trackky.sync.SetupLinkProblem
import se.trackky.sync.SyncHarness
import se.trackky.sync.SyncResponse
import se.trackky.sync.SyncRunner
import se.trackky.sync.SyncScheduler
import se.trackky.sync.SyncServices
import se.trackky.sync.TestPki
import se.trackky.sync.TlsProbe
import se.trackky.sync.Wire
import timber.log.Timber
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SetupFlowTest {
    private lateinit var context: Context
    private lateinit var h: SyncHarness
    private lateinit var services: SyncServices
    private val pki = TestPki(Instant.parse("2026-12-19T12:00:00Z"))
    private val servers = mutableListOf<MockWebServer>()
    private val logged = mutableListOf<String>()
    private val tree =
        object : Timber.Tree() {
            override fun log(
                priority: Int,
                tag: String?,
                message: String,
                t: Throwable?,
            ) {
                logged += message
            }
        }
    private val newToken = "cd".repeat(32)

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        Timber.plant(tree)
        context = ApplicationProvider.getApplicationContext()
        h = SyncHarness(context)
        h.tokens.clear()
        h.prefs.updateSettings(
            h.prefs.state.value.settings
                .copy(address = "", enabled = false, allowPlainHttp = false),
        )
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
        Timber.uproot(tree)
        Dispatchers.resetMain()
        servers.forEach { it.close() }
        h.close()
    }

    private fun hex(cert: HeldCertificate) = Fingerprint.of(cert.certificate).replace(":", "").lowercase()

    private fun syncResponse() =
        MockResponse
            .Builder()
            .code(200)
            .body(
                Wire.json.encodeToString(
                    SyncResponse.serializer(),
                    SyncResponse(
                        emptyList(),
                        emptyList(),
                        Changes(emptyList(), emptyList()),
                        "c1",
                        false,
                        "2026-12-19T12:00:00.000Z",
                        "00000000-0000-4000-8000-000000000000",
                    ),
                ),
            ).build()

    /** An https server whose root endpoint serves [served]; returns its port. */
    private fun server(servedInstead: HeldCertificate? = null): Pair<Int, HeldCertificate> {
        val chain = pki.chain()
        val served = servedInstead ?: chain.root
        val (server, url) = pki.httpsServer(listOf(pki.leaf(chain.intermediate), chain.intermediate))
        TestPki.route(server, TestPki.pem(served.certificatePem()), listOf(syncResponse(), syncResponse()))
        servers += server
        return url.port to chain.root
    }

    private fun linkFor(
        port: Int,
        ca: String,
    ) = "trackky://setup?v=1&url=https%3A%2F%2F127.0.0.1%3A$port&token=$newToken&ca=$ca"

    private fun vm() = SetupViewModel(services)

    private fun SetupViewModel.await(cond: (SetupState) -> Boolean): SetupState =
        runBlocking { withTimeout(10_000) { state.first(cond) } }

    @Test
    fun aLink_leadsToTheConfirmScreen_andSavesNothingYet() {
        val vm = vm()
        val (port, root) = server()
        vm.onLink(linkFor(port, hex(root)))
        val s = vm.state.value
        assertEquals(SetupStage.CONFIRM, s.stage)
        assertEquals("127.0.0.1", s.host)
        assertEquals(port, s.port)
        assertEquals(hex(root).uppercase().chunked(2).joinToString(":"), s.fingerprint)
        assertNull(h.tokens.get())
        assertNull(h.pins.get())
        assertEquals("", h.prefs.state.value.settings.address)
        assertTrue(logged.toString(), logged.any { it == "setup link accepted for host 127.0.0.1" })
    }

    @Test
    fun cancel_savesNothing() {
        val vm = vm()
        val (port, root) = server()
        vm.onLink(linkFor(port, hex(root)))
        vm.cancel()
        assertEquals(SetupStage.CANCELLED, vm.state.value.stage)
        vm.confirm() // after a cancel, confirming does nothing
        assertEquals(SetupStage.CANCELLED, vm.state.value.stage)
        assertNull(h.tokens.get())
        assertNull(h.pins.get())
        assertEquals("", h.prefs.state.value.settings.address)
    }

    @Test
    fun withoutConfirm_nothingIsApplied() {
        val vm = vm()
        val (port, root) = server()
        vm.onLink(linkFor(port, hex(root)))
        assertEquals(0, servers.sumOf { it.requestCount })
        assertNull(h.tokens.get())
    }

    @Test
    fun aRejectedLink_isShownWithItsReason_andLogged() {
        val vm = vm()
        vm.onLink("trackky://setup?v=7&url=x&token=y")
        assertEquals(SetupStage.REJECTED, vm.state.value.stage)
        assertEquals(SetupLinkProblem.UNKNOWN_VERSION, vm.state.value.rejected)
        assertTrue(logged.toString(), logged.any { it == "setup link rejected: UNKNOWN_VERSION" })
        vm.retry()
        assertEquals(SetupStage.WAITING, vm.state.value.stage)
    }

    @Test
    fun aFingerprintMismatch_savesNothing() {
        val vm = vm()
        val (port, _) = server()
        vm.onLink(linkFor(port, "11".repeat(32)))
        vm.confirm()
        val s = vm.await { it.stage == SetupStage.DONE }
        val outcome = s.outcome as SetupOutcome.CaMismatch
        assertEquals("11".repeat(32).uppercase().chunked(2).joinToString(":"), outcome.expected)
        assertNull(h.tokens.get())
        assertNull(h.pins.get())
        assertEquals("", h.prefs.state.value.settings.address)
        assertFalse(h.prefs.state.value.settings.enabled)
    }

    @Test
    fun aRootThatDoesNotSignTheChain_savesNothing() {
        val vm = vm()
        val other = pki.chain("other").root
        val (port, _) = server(other)
        vm.onLink(linkFor(port, hex(other)))
        vm.confirm()
        assertTrue(vm.await { it.stage == SetupStage.DONE }.outcome is SetupOutcome.Failed)
        assertNull(h.tokens.get())
        assertNull(h.pins.get())
    }

    @Test
    fun aServerThatIsDown_savesNothing() {
        val vm = vm()
        vm.onLink(linkFor(1, "11".repeat(32)))
        vm.confirm()
        assertTrue(vm.await { it.stage == SetupStage.DONE }.outcome is SetupOutcome.Failed)
        assertNull(h.tokens.get())
        assertEquals("", h.prefs.state.value.settings.address)
    }

    @Test
    fun withoutTheLocalNetworkPermission_nothingIsSent_andNothingSaved() {
        h.network.granted = false
        val vm = vm()
        val (port, root) = server()
        vm.onLink(linkFor(port, hex(root)))
        vm.confirm()
        assertTrue(vm.state.value.permissionRequest)
        vm.onPermissionRequestLaunched()
        vm.onPermissionResult(false)
        assertEquals(SetupOutcome.PermissionDenied, vm.state.value.outcome)
        assertEquals(0, servers.sumOf { it.requestCount })
        assertNull(h.tokens.get())
    }

    @Test
    fun grantingThePermission_continuesTheSetup() {
        h.network.granted = false
        val vm = vm()
        val (port, root) = server()
        vm.onLink(linkFor(port, hex(root)))
        vm.confirm()
        h.network.granted = true
        vm.onPermissionResult(true)
        assertEquals(SetupOutcome.SyncOk, vm.await { it.stage == SetupStage.DONE }.outcome)
        assertEquals(newToken, h.tokens.get())
    }

    @Test
    fun aSuccessfulSetup_storesPinAndToken_enablesSync_andRunsATestSync() {
        val vm = vm()
        val (port, root) = server()
        vm.onLink(linkFor(port, hex(root)))
        vm.confirm()
        val s = vm.await { it.stage == SetupStage.DONE }
        assertEquals(SetupOutcome.SyncOk, s.outcome)
        assertEquals(newToken, h.tokens.get())
        val pin = h.pins.get()
        assertNotNull(pin)
        assertEquals(hex(root), Fingerprint.of(pin!!).replace(":", "").lowercase())
        assertFalse(h.pins.isFallback())
        val settings = h.prefs.state.value.settings
        assertEquals("https://127.0.0.1:$port", settings.address)
        assertTrue(settings.enabled)
        // the periodic sync is scheduled
        val infos = WorkManager.getInstance(context).getWorkInfosForUniqueWork(SyncScheduler.PERIODIC).get()
        assertTrue(infos.isNotEmpty())
    }

    @Test
    fun theTokenNeverAppearsInStateOrLogs() {
        val vm = vm()
        val (port, root) = server()
        val raw = linkFor(port, hex(root))
        vm.onLink(raw)
        val seen = mutableListOf<SetupState>()
        seen += vm.state.value
        vm.confirm()
        seen += vm.await { it.stage == SetupStage.DONE }
        for (s in seen) {
            assertFalse(s.toString(), s.toString().contains(newToken))
            assertFalse(s.toString(), s.toString().contains("trackky://"))
        }
        assertTrue(logged.toString(), logged.none { it.contains(newToken) || it.contains("trackky://setup?") })
        // and a rejected link that carried a token
        val vm2 = vm()
        vm2.onLink(raw.replace("v=1", "v=3"))
        assertFalse(
            vm2.state.value
                .toString()
                .contains(newToken),
        )
        assertTrue(logged.none { it.contains(newToken) })
    }

    @Test
    fun plainHttp_needsTheOptIn() {
        val vm = vm()
        vm.onLink("trackky://setup?v=1&url=http%3A%2F%2F192.168.1.50%3A8080&token=$newToken")
        assertEquals(SetupStage.CONFIRM, vm.state.value.stage)
        assertNull(vm.state.value.fingerprint)
        vm.confirm()
        val outcome = vm.await { it.stage == SetupStage.DONE }.outcome
        assertTrue(outcome.toString(), outcome is SetupOutcome.Invalid)
        assertNull(h.tokens.get())
    }

    @Test
    fun aSecondLinkWhileConfirming_isIgnored() {
        val vm = vm()
        val (port, root) = server()
        vm.onLink(linkFor(port, hex(root)))
        vm.onLink(linkFor(9, "22".repeat(32)))
        assertEquals(port, vm.state.value.port)
    }

    @Test
    fun aLinkWithARemote_showsItOnTheConfirmScreen_andSavesItOnlyOnConfirm() {
        val vm = vm()
        val (port, root) = server()
        vm.onLink(linkFor(port, hex(root)) + "&remote=localhost%3A$port")
        assertEquals("localhost", vm.state.value.remoteHost)
        assertEquals("", h.prefs.state.value.settings.remoteAddress)
        vm.confirm()
        assertEquals(SetupOutcome.SyncOk, vm.await { it.stage == SetupStage.DONE }.outcome)
        assertEquals("https://localhost:$port", h.prefs.state.value.settings.remoteAddress)
        assertEquals("https://127.0.0.1:$port", h.prefs.state.value.settings.address)
    }

    @Test
    fun cancelling_aLinkWithARemote_savesNoRemote() {
        val vm = vm()
        val (port, root) = server()
        vm.onLink(linkFor(port, hex(root)) + "&remote=localhost%3A$port")
        vm.cancel()
        assertEquals("", h.prefs.state.value.settings.remoteAddress)
    }

    @Test
    fun aLinkWithoutARemote_clearsAnOldRemoteAddress() {
        h.prefs.updateSettings(
            h.prefs.state.value.settings
                .copy(remoteAddress = "https://100.64.1.2"),
        )
        val vm = vm()
        val (port, root) = server()
        vm.onLink(linkFor(port, hex(root)))
        vm.confirm()
        vm.await { it.stage == SetupStage.DONE }
        assertEquals("", h.prefs.state.value.settings.remoteAddress)
    }
}
