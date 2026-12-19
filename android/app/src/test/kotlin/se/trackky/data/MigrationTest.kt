package se.trackky.data

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Room validates each exported schema (app/schemas) against the entities. Add a migration step here
 * with every schema version bump; with only version 1 this proves the exported schema is usable.
 */
@RunWith(RobolectricTestRunner::class)
class MigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), TrackkyDatabase::class.java)

    @Test
    fun version1_schemaIsValid_andReopens() {
        helper.createDatabase("migration-test.db", 1).close()
        helper.runMigrationsAndValidate("migration-test.db", 1, true).close()
    }
}
