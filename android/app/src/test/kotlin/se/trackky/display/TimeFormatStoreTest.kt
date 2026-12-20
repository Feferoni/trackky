package se.trackky.display

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TimeFormatStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun prefs() = context.getSharedPreferences(SharedPrefsTimeFormatStore.FILE, Context.MODE_PRIVATE)

    @Test
    fun default_isPhone() {
        prefs().edit().clear().commit()
        assertEquals(TimeFormat.PHONE, SharedPrefsTimeFormatStore(prefs()).format.value)
    }

    @Test
    fun choice_isKeptByANewStoreOnTheSameFile() {
        prefs().edit().clear().commit()
        val first = SharedPrefsTimeFormatStore(prefs())
        first.set(TimeFormat.H12)
        assertEquals(TimeFormat.H12, first.format.value)
        assertEquals(TimeFormat.H12, SharedPrefsTimeFormatStore(prefs()).format.value)
    }

    @Test
    fun garbageInTheFile_meansPhone() {
        prefs().edit().putString("time_format", "banana").commit()
        assertEquals(TimeFormat.PHONE, SharedPrefsTimeFormatStore(prefs()).format.value)
    }

    @Test
    fun layout_defaultsToTabs() {
        prefs().edit().clear().commit()
        assertEquals(SettingsLayout.TABS, SharedPrefsTimeFormatStore(prefs()).layout.value)
    }

    @Test
    fun layout_isKeptByANewStore_andIndependentOfTheTimeFormat() {
        prefs().edit().clear().commit()
        val first = SharedPrefsTimeFormatStore(prefs())
        first.set(TimeFormat.H24)
        first.setLayout(SettingsLayout.LIST)
        assertEquals(SettingsLayout.LIST, first.layout.value)
        val second = SharedPrefsTimeFormatStore(prefs())
        assertEquals(SettingsLayout.LIST, second.layout.value)
        assertEquals(TimeFormat.H24, second.format.value)
    }

    @Test
    fun garbageLayoutInTheFile_meansTabs() {
        prefs()
            .edit()
            .clear()
            .putString("settings_layout", "banana")
            .commit()
        assertEquals(SettingsLayout.TABS, SharedPrefsTimeFormatStore(prefs()).layout.value)
    }

    @Test
    fun layoutIsStoredInTheDisplayFile_whichBackupExcludes() {
        prefs().edit().clear().commit()
        SharedPrefsTimeFormatStore(prefs()).setLayout(SettingsLayout.LIST)
        assertEquals("list", prefs().getString("settings_layout", null))
        assertEquals("trackky_display", SharedPrefsTimeFormatStore.FILE)
    }
}
