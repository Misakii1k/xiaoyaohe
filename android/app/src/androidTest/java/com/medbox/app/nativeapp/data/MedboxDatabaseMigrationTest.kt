package com.medbox.app.nativeapp.data

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MedboxDatabaseMigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        MedboxDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory()
    )

    @Test
    fun migrate1To2PreservesActiveSoftDeletedAndUnknownExtraFields() {
        val dbName = "medbox-migration-1-2-test.db"
        helper.createDatabase(dbName, 1).apply {
            // Insert one active medication with unknown extra JSON and one soft-deleted medication
            execSQL(
                """
                INSERT INTO medications (
                    id, name, dosage_text, amount_per_dose, dose_quantity, dose_unit, dose_source_text,
                    dose_review_required, dose_migration_suggestion_json, slots_json, meal_rels_json,
                    meal_rels_by_slot_json, days_of_week_json, reminder_mode, inventory_json,
                    expiry_local_date, expiry_source_timestamp, identity_json, pre_deduction_json,
                    last_pre_deducted_at, notes, deleted, created_at, updated_at, extra_json
                ) VALUES (
                    'med-active', '二甲双胍缓释片', '0.5g', '1片', 1.0, '片', '1片',
                    0, NULL, '["morning"]', '["after"]', NULL, '[]', 'strong',
                    '{"remaining":28.0,"unit":"片"}', '2027-06-30', NULL, NULL, NULL,
                    NULL, '餐后服用', 0, 1700000000000, 1700000000000, '{"legacyFlag":"keep-me","v":42}'
                )
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO medications (
                    id, name, dosage_text, amount_per_dose, dose_quantity, dose_unit, dose_source_text,
                    dose_review_required, dose_migration_suggestion_json, slots_json, meal_rels_json,
                    meal_rels_by_slot_json, days_of_week_json, reminder_mode, inventory_json,
                    expiry_local_date, expiry_source_timestamp, identity_json, pre_deduction_json,
                    last_pre_deducted_at, notes, deleted, created_at, updated_at, extra_json
                ) VALUES (
                    'med-deleted', '历史停用药', '10mg', '1粒', 1.0, '粒', '1粒',
                    0, NULL, '["bedtime"]', '[]', NULL, '[]', 'strong',
                    NULL, NULL, NULL, NULL, NULL,
                    NULL, '', 1, 1690000000000, 1695000000000, '{"archivedReason":"completed"}'
                )
                """.trimIndent()
            )
            close()
        }

        val migratedDb = helper.runMigrationsAndValidate(dbName, 2, true, MedboxDatabase.MIGRATION_1_2)

        // Verify idempotency: running MIGRATION_1_2 again must not fail or lose data
        MedboxDatabase.MIGRATION_1_2.migrate(migratedDb)

        migratedDb.query("SELECT id, name, deleted, expiry_local_date, extra_json FROM medications ORDER BY id ASC").use { cursor ->
            assertEquals(2, cursor.count)
            assertTrue(cursor.moveToFirst())
            assertEquals("med-active", cursor.getString(0))
            assertEquals("二甲双胍缓释片", cursor.getString(1))
            assertEquals(0, cursor.getInt(2))
            assertEquals("2027-06-30", cursor.getString(3))
            assertEquals("""{"legacyFlag":"keep-me","v":42}""", cursor.getString(4))

            assertTrue(cursor.moveToNext())
            assertEquals("med-deleted", cursor.getString(0))
            assertEquals(1, cursor.getInt(2))
            assertEquals("""{"archivedReason":"completed"}""", cursor.getString(4))
        }

        // Verify new migration_audits table works in v2
        migratedDb.execSQL(
            """
            INSERT INTO migration_audits (
                migration_id, source_version, started_at, completed_at, status,
                counts_json, digest_sha256, error_stage, error_message, retryable
            ) VALUES (
                'mig-test-1', '1.4.3', 1700000001000, 1700000002000, 'migration_complete',
                '{"meds":2}', 'abc123', NULL, NULL, 0
            )
            """.trimIndent()
        )
        migratedDb.query("SELECT status, counts_json FROM migration_audits WHERE migration_id = 'mig-test-1'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("migration_complete", c.getString(0))
            assertEquals("""{"meds":2}""", c.getString(1))
        }
        migratedDb.close()
    }
}
