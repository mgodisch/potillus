/* vim: set et ts=4:
 * =============================================================================
 * Libellus Potionis - Privacy-Friendly Alcohol Tracker
 * Copyright (c) 2026-2027 Martin A. Godisch <martin@godisch.de>
 * =============================================================================
 *
 * This program is free software: you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free Software
 * Foundation, either version 3 of the License, or (at your option) any later
 * version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 * FOR A PARTICULAR PURPOSE.  See the GNU General Public License for more
 * details.
 *
 * You should have received a copy of the GNU General Public License along with
 * this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * In addition, as permitted by section 7 of the GNU General Public License,
 * this program may carry additional permissions; any such permissions that
 * apply to it are stated in the accompanying COPYING.md file.
 *
 * =============================================================================
 */
package de.godisch.potillus.data.repository

// =============================================================================
// BackupRepositoryInstrumentedTest.kt — backup-import FK-collision regression test
// =============================================================================
//
// WHY INSTRUMENTED (androidTest) AND NOT A PLAIN JVM UNIT TEST?
//   The bug this test guards against is a SQLite FOREIGN KEY violation
//   during a REPLACE import. It can only surface against a real Room/SQLite
//   engine that enforces foreign keys — the JVM `FakeBackupRepository` used by
//   the pure-JVM BackupRepositoryTest has no FK enforcement and therefore cannot
//   reproduce it. We use an in-memory Room database (no application-level encryption is
//   involved — the FK constraint is independent of storage), which keeps the test fast
//   and self-contained while still exercising the real DAO/transaction path.
//
// WHAT THIS GUARDS AGAINST
//   An importReplace() that captures the drinks' name→id map BEFORE deleting the
//   user drinks maps a backup drink whose name matches a deleted user drink to
//   that drink's OLD id instead of re-inserting it. The backup entry then
//   references a missing parent row and trips the entries→drinks FK (RESTRICT)
//   constraint, rolling back the entire import. REPLACE therefore looks nothing up
//   by name: it inserts every backup drink after the deletes and maps to the ids
//   of those rows.
//
// HOW TO RUN
//   ./gradlew connectedDebugAndroidTest   (or `make device-tests-android`)
//   Requires a connected device/emulator (API 30+). Not executed in a headless
//   CI without a device.
// =============================================================================

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.godisch.potillus.data.db.AppDatabase
import de.godisch.potillus.data.db.dao.DrinkDao
import de.godisch.potillus.data.db.dao.EntryDao
import de.godisch.potillus.data.db.entity.DrinkEntity
import de.godisch.potillus.data.db.entity.EntryEntity
import de.godisch.potillus.domain.model.ConsumptionEntry
import de.godisch.potillus.domain.model.DrinkCategory
import de.godisch.potillus.domain.model.DrinkDefinition
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BackupRepositoryInstrumentedTest {

    private lateinit var db: AppDatabase
    private lateinit var drinkDao: DrinkDao
    private lateinit var entryDao: EntryDao
    private lateinit var repo: BackupRepository

    /**
     * Builds a fresh in-memory [AppDatabase] (schema v2, FK enforcement on) for
     * each test. We bypass [AppDatabase.getInstance] on purpose so the test uses a
     * plain database without the singleton/clean-up machinery and
     * without the preset pre-population callback — the test seeds its own rows.
     */
    @Before
    fun setUp() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).build()
        drinkDao = db.drinkDao()
        entryDao = db.entryDao()
        repo = BackupRepository(entryDao, drinkDao, db.logicalDayKeyDao(), db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    /**
     * A REPLACE import of a backup whose drink name collides with an existing
     * **user-created** drink must succeed (relinking the entry to a freshly
     * inserted drink), not fail with a foreign-key violation.
     *
     * Before the fix this threw `SQLiteConstraintException` and rolled the whole
     * import back; the assertions below would never be reached.
     */
    @Test
    fun importReplace_relinksEntryWhenBackupDrinkNameCollidesWithDeletedUserDrink() = runBlocking {
        // ── Local state: one preset + one user-created drink with the SAME name
        //    that the backup will also contain ("Mojito"). ─────────────────────
        drinkDao.insert(
            DrinkEntity(name = "Lager", volumeMl = 500, alcoholPercent = 5.0, isPreset = true, category = "BEER"),
        )
        val localMojitoId = drinkDao.insert(
            DrinkEntity(name = "Mojito", volumeMl = 200, alcoholPercent = 10.0, isPreset = false, category = "LONGDRINK"),
        )
        // A pre-existing local entry (will be wiped by the REPLACE import).
        entryDao.insert(
            EntryEntity(
                drinkId = localMojitoId,
                drinkName = "Mojito",
                volumeMl = 200,
                alcoholPercent = 10.0,
                gramsAlcohol = 15.78,
                timestampMillis = 500L,
                logicalDate = "2024-12-31",
                note = "",
                utcOffsetSeconds = 0,
            ),
        )

        // ── Backup payload: the same "Mojito" drink (its backup id is irrelevant
        //    once remapped) plus one entry that references it. ──────────────────
        val backupDrinks = listOf(
            DrinkDefinition(
                id = 99,
                name = "Mojito",
                volumeMl = 200,
                alcoholPercent = 10.0,
                isPreset = false,
                category = DrinkCategory.LONGDRINK,
            ),
        )
        val backupEntries = listOf(
            ConsumptionEntry(
                id = 0, drinkId = 99, drinkName = "Mojito", volumeMl = 200, alcoholPercent = 10.0,
                gramsAlcohol = 15.78, timestampMillis = 1_000L, logicalDate = "2025-01-01", note = "",
                utcOffsetSeconds = 0,
            ),
        )

        // ── Act: this must NOT throw an FK constraint exception. ───────────────
        val stats = repo.importReplace(backupDrinks, backupEntries, BackupDayChange(hour = 4, minute = 0))

        // ── Assert: the entry was imported and points at a real drink row. ─────
        assertEquals("one backup entry should be imported", 1, stats.imported)
        assertEquals("REPLACE never skips", 0, stats.skipped)

        val entries = entryDao.getAll()
        assertEquals("exactly the backup entry should remain", 1, entries.size)

        val relinkedDrink = drinkDao.getById(entries.first().drinkId)
        assertNotNull("the entry's drinkId must reference an existing drink", relinkedDrink)
        assertEquals("Mojito", relinkedDrink!!.name)
    }

    /**
     * After a REPLACE import the drink catalogue must equal the backup's drink
     * list EXACTLY.
     *
     * On a fresh install (or after "clear storage") the pre-population callback
     * seeds the full preset set. Left in place, those presets would show up
     * ALONGSIDE the backup's drinks instead of being replaced. REPLACE wipes
     * every drink — presets included — before re-inserting the backup, so:
     *   - a preset the backup does NOT contain ("Lager" here) is dropped, and
     *   - a preset the backup DOES contain ("Pils") is recreated with its
     *     `isPreset` flag intact.
     */
    @Test
    fun importReplace_replacesPresetsToMatchTheBackupExactly() = runBlocking {
        // ── Local state mimicking a fresh install: two seeded presets. ─────────
        drinkDao.insert(
            DrinkEntity(name = "Lager", volumeMl = 500, alcoholPercent = 5.0, isPreset = true, category = "BEER"),
        )
        drinkDao.insert(
            DrinkEntity(name = "Pils", volumeMl = 500, alcoholPercent = 4.8, isPreset = true, category = "BEER"),
        )

        // ── Backup payload: one of the presets ("Pils") plus one custom drink. ─
        val backupDrinks = listOf(
            DrinkDefinition(
                id = 1,
                name = "Pils",
                volumeMl = 500,
                alcoholPercent = 4.8,
                isPreset = true,
                category = DrinkCategory.BEER,
            ),
            DrinkDefinition(
                id = 2,
                name = "Cider",
                volumeMl = 330,
                alcoholPercent = 4.5,
                isPreset = false,
                category = DrinkCategory.OTHER,
            ),
        )

        repo.importReplace(backupDrinks, backupEntries = emptyList(), dayChange = BackupDayChange(hour = 4, minute = 0))

        // ── Assert: exactly the backup's drinks remain; "Lager" is gone. ───────
        val remaining = drinkDao.getAllOnce()
        assertEquals(
            "catalogue must equal the backup exactly",
            setOf("Pils", "Cider"),
            remaining.map { it.name }.toSet(),
        )
        val pils = remaining.first { it.name == "Pils" }
        assertEquals("a preset in the backup keeps its isPreset flag", true, pils.isPreset)
    }

    /**
     * Two drinks may share a name, for instance a small and a large "Pils". A
     * REPLACE brings back both, and each entry points at the one it was logged
     * with.
     */
    @Test
    fun importReplace_keepsDrinksThatShareAName() = runBlocking {
        val small = SHOT.copy(id = 1, name = "Pils", volumeMl = 330, alcoholPercent = 4.9, category = DrinkCategory.BEER)
        val large = small.copy(id = 2, volumeMl = 500)
        val backupEntries = listOf(
            shotAt(1_000L).copy(drinkId = small.id, drinkName = small.name),
            shotAt(2_000L).copy(drinkId = large.id, drinkName = large.name),
        )

        repo.importReplace(listOf(small, large), backupEntries, FOUR_AM)

        assertEquals(listOf(330, 500), drinkDao.getAllOnce().map { it.volumeMl }.sorted())
        val volumeOfEntry = entryDao.getAll().sortedBy { it.timestampMillis }
            .map { checkNotNull(drinkDao.getById(it.drinkId)).volumeMl }
        assertEquals("each entry keeps its own drink", listOf(330, 500), volumeOfEntry)
    }

    /**
     * The same for a MERGE, and the reason it matters: the duplicate check runs on
     * (timestamp, drink), so entries that change their drink on the way in are not
     * recognised the next time. Merging a file twice, or merging a device's own
     * backup into it, adds nothing.
     */
    @Test
    fun importMerge_keepsDrinksThatShareANameAndRecognisesTheirEntries() = runBlocking {
        val small = SHOT.copy(id = 1, name = "Pils", volumeMl = 330, alcoholPercent = 4.9, category = DrinkCategory.BEER)
        val large = small.copy(id = 2, volumeMl = 500)
        val backupEntries = listOf(
            shotAt(1_000L).copy(drinkId = small.id, drinkName = small.name),
            shotAt(2_000L).copy(drinkId = large.id, drinkName = large.name),
            shotAt(3_000L).copy(drinkId = large.id, drinkName = large.name),
        )

        val first = repo.importMerge(listOf(small, large), backupEntries, FOUR_AM)
        assertEquals("every entry is new", 3, first.imported)
        assertEquals(listOf(330, 500), drinkDao.getAllOnce().map { it.volumeMl }.sorted())
        val volumeOfEntry = entryDao.getAll().sortedBy { it.timestampMillis }
            .map { checkNotNull(drinkDao.getById(it.drinkId)).volumeMl }
        assertEquals("each entry keeps its own drink", listOf(330, 500, 500), volumeOfEntry)

        val second = repo.importMerge(listOf(small, large), backupEntries, FOUR_AM)
        assertEquals("the second merge adds nothing", 0, second.imported)
        assertEquals(3, second.skipped)
        assertEquals("nor a drink", 2, drinkDao.getAllOnce().size)
    }

    /**
     * A drink whose volume the user changed after the backup is still the same one:
     * the name finds it, and the backup's entries match the ones already here.
     */
    @Test
    fun importMerge_findsADrinkTheUserHasChangedSince() = runBlocking {
        repo.importMerge(listOf(SHOT), listOf(shotAt(60_000L)), FOUR_AM)
        val local = drinkDao.getAllOnce().single()
        drinkDao.update(local.copy(volumeMl = 20))

        val stats = repo.importMerge(listOf(SHOT), listOf(shotAt(60_000L)), FOUR_AM)

        assertEquals(0, stats.imported)
        assertEquals("no second drink", listOf(20), drinkDao.getAllOnce().map { it.volumeMl })
    }

    /**
     * A MERGE keeps two servings that share a (timestamp, drink) pair.
     *
     * The entry sheet records readings at minute precision, so two shots logged
     * in the same minute are two rows with one pair. Asking "does the pair
     * exist?" after each insert would skip the second shot against the first
     * one the same import has just written — even into an empty database.
     */
    @Test
    fun importMerge_keepsTwoServingsLoggedInTheSameMinute() = runBlocking {
        val stats = repo.importMerge(listOf(SHOT), listOf(shotAt(60_000L), shotAt(60_000L)), FOUR_AM)

        assertEquals("both servings are new", 2, stats.imported)
        assertEquals("nothing is a duplicate", 0, stats.skipped)
        assertEquals(2, entryDao.getAll().size)
    }

    /**
     * Counterpart to the test above: the counted check still makes a repeated
     * MERGE of the same file a no-op, and a file with MORE servings of a pair than
     * the device adds exactly the difference.
     */
    @Test
    fun importMerge_addsOnlyTheServingsTheDeviceLacks() = runBlocking {
        repo.importMerge(listOf(SHOT), listOf(shotAt(60_000L)), FOUR_AM)

        val again = repo.importMerge(listOf(SHOT), listOf(shotAt(60_000L), shotAt(60_000L)), FOUR_AM)
        assertEquals("one serving was already there", 1, again.imported)
        assertEquals(1, again.skipped)

        val third = repo.importMerge(listOf(SHOT), listOf(shotAt(60_000L), shotAt(60_000L)), FOUR_AM)
        assertEquals("a repeated merge adds nothing", 0, third.imported)
        assertEquals(2, third.skipped)
        assertEquals(2, entryDao.getAll().size)
    }

    private companion object {
        /** A day-change time for tests in which it plays no part. */
        val FOUR_AM = BackupDayChange(hour = 4, minute = 0)

        /** One backup drink; its id is the file's own and is remapped on import. */
        val SHOT = DrinkDefinition(
            id = 7,
            name = "Vodka Shot",
            volumeMl = 40,
            alcoholPercent = 40.0,
            category = DrinkCategory.SPIRITS,
        )

        /** One serving of [SHOT] at [timestampMillis], UTC, as the backup file holds it. */
        fun shotAt(timestampMillis: Long) = ConsumptionEntry(
            drinkId = SHOT.id,
            drinkName = SHOT.name,
            volumeMl = SHOT.volumeMl,
            alcoholPercent = SHOT.alcoholPercent,
            gramsAlcohol = 12.6,
            timestampMillis = timestampMillis,
            logicalDate = "1969-12-31",
            utcOffsetSeconds = 0,
        )
    }
}
