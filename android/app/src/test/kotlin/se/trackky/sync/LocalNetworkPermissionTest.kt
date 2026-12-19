package se.trackky.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import se.trackky.diagnostics.SyncOutcome

@RunWith(RobolectricTestRunner::class)
class LocalNetworkPermissionTest {
    private lateinit var context: Context
    private lateinit var h: SyncHarness
    private lateinit var runner: SyncRunner

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        h = SyncHarness(context)
        runner = SyncRunner(h.engine, h.prefs, h.network)
    }

    @After
    fun tearDown() = h.close()

    @Test
    fun granted_syncProceeds() {
        h.enqueueSync()
        val r = runBlocking { h.engine.run() }
        assertTrue(r is SyncResult.Success)
        assertEquals(1, h.server.requestCount)
    }

    @Test
    fun denied_noRequestIsMade_andTheOutcomeIsPermissionNotOffline() {
        h.network.granted = false
        val r = runBlocking { h.engine.run() } as SyncResult.Failure
        assertEquals(ErrorKind.PERMISSION, r.kind)
        assertEquals(0, h.server.requestCount)
        val record = h.last.last.value!!
        assertEquals(SyncOutcome.PERMISSION_DENIED, record.outcome)
        assertEquals("permission:local_network_denied", record.errorClass)
        assertNull(record.requestId)
        assertTrue(record.message!!.contains("Local network permission"))
        assertEquals("permission", h.prefs.state.value.blockedReason)
    }

    @Test
    fun scheduledRuns_areBlockedWhileDenied_andResumeOnceGranted() {
        h.network.granted = false
        runBlocking { h.engine.run() }
        h.network.granted = false
        assertTrue(runBlocking { runner.runScheduled() } is RunOutcome.Skipped)
        assertEquals(0, h.server.requestCount)

        h.network.granted = true
        h.enqueueSync()
        val outcome = runBlocking { runner.runScheduled() }
        assertTrue(outcome is RunOutcome.Done && outcome.result is SyncResult.Success)
        assertNull(h.prefs.state.value.blockedReason)
        assertEquals(1, h.server.requestCount)
    }

    @Test
    fun liftPermissionBlock_onlyLiftsAPermissionBlock_andOnlyWhenGranted() {
        h.prefs.setBlocked("auth")
        assertFalse(runner.liftPermissionBlock())
        assertEquals("auth", h.prefs.state.value.blockedReason)

        h.prefs.setBlocked("permission")
        h.network.granted = false
        assertFalse(runner.liftPermissionBlock())
        h.network.granted = true
        assertTrue(runner.liftPermissionBlock())
        assertNull(h.prefs.state.value.blockedReason)
    }

    @Test
    fun belowApi37_theAppCountsAsGranted_withoutAskingTheSystem() {
        assertTrue(AndroidLocalNetworkAccess(context, sdkInt = 36).isGranted())
        assertTrue(AndroidLocalNetworkAccess(context, sdkInt = 29).isGranted())
    }

    @Test
    fun onApi37_theRuntimePermissionDecides() {
        val access = AndroidLocalNetworkAccess(context, sdkInt = 37)
        shadowOf(context as android.app.Application).denyPermissions(AndroidLocalNetworkAccess.PERMISSION)
        assertFalse(access.isGranted())
        shadowOf(context as android.app.Application).grantPermissions(AndroidLocalNetworkAccess.PERMISSION)
        assertTrue(access.isGranted())
        assertEquals("android.permission.ACCESS_LOCAL_NETWORK", AndroidLocalNetworkAccess.PERMISSION)
    }
}
