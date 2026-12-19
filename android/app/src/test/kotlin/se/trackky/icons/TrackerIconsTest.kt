package se.trackky.icons

import android.content.Context
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.data.DefaultTrackersCallback
import se.trackky.data.TrackerColors
import se.trackky.data.TrackerRules

@RunWith(RobolectricTestRunner::class)
class TrackerIconsTest {
    private val serverRule = Regex("[a-z0-9_]{1,64}")

    @Test
    fun allowList_hasAReasonableSize_andUniqueServerSafeKeys() {
        val keys = TrackerIcons.all.map { it.key }
        assertTrue("size=${keys.size}", keys.size in 40..80)
        assertEquals(keys.size, keys.toSet().size)
        assertTrue(keys.all { serverRule.matches(it) })
        assertTrue(TrackerIcons.all.all { it.label.isNotBlank() })
    }

    @Test
    fun everyIconHasABundledVectorThatLoads() {
        val context: Context = ApplicationProvider.getApplicationContext()
        TrackerIcons.all.forEach { icon ->
            assertNotNull(icon.key, ContextCompat.getDrawable(context, icon.drawable))
        }
        assertNotNull(ContextCompat.getDrawable(context, TrackerIcons.FALLBACK_DRAWABLE))
    }

    @Test
    fun unknownKeys_fallBackSafely() {
        assertEquals(TrackerIcons.FALLBACK_DRAWABLE, TrackerIcons.drawableFor("does_not_exist"))
        assertEquals(TrackerIcons.FALLBACK_DRAWABLE, TrackerIcons.drawableFor(""))
        assertFalse(TrackerIcons.isAllowed("does_not_exist"))
        assertFalse(TrackerIcons.isAllowed("Coffee"))
        assertFalse(TrackerIcons.isAllowed("a".repeat(65)))
        assertTrue(TrackerIcons.isAllowed("coffee"))
    }

    @Test
    fun search_matchesKeyLabelAndKeywords_caseInsensitively_andAllWords() {
        assertEquals(TrackerIcons.all, TrackerIcons.search("  "))
        assertTrue(TrackerIcons.search("COFFEE").any { it.key == "coffee" })
        assertTrue(TrackerIcons.search("alcohol").map { it.key }.containsAll(listOf("wine_bar", "local_bar", "liquor")))
        assertEquals(listOf("sports_bar"), TrackerIcons.search("beer pub").map { it.key })
        assertTrue(TrackerIcons.search("zzzz").isEmpty())
    }

    @Test
    fun defaultTrackers_useAllowListedIconsAndPaletteColors() {
        DefaultTrackersCallback.DEFAULT_TRACKERS.forEach {
            assertTrue(it.icon, TrackerIcons.isAllowed(it.icon))
            assertTrue(TrackerColors.palette.contains(it.color))
            assertEquals(null, TrackerRules.iconError(it.icon))
        }
    }
}
