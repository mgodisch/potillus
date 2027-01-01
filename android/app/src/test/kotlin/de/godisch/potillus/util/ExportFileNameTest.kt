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
package de.godisch.potillus.util

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.TimeZone

// =============================================================================
// ExportFileNameTest.kt – Unit tests for the names of exported files
// =============================================================================
//
// The moment and the expected report names are those of ReportJobTests.swift, so
// both apps are held to the same names.
// =============================================================================

class ExportFileNameTest {

    private val moment = Instant.parse("2026-06-03T14:30:00Z")

    /** The default zone is process-wide state, so every test puts it back. */
    private val zoneBefore = TimeZone.getDefault()

    @After fun restoreZone() = TimeZone.setDefault(zoneBefore)

    @Test fun `each kind of export has its own prefix and extension`() {
        val utc = ZoneId.of("UTC")
        assertEquals("libellus_potionis_export_20260603_143000.csv", ExportFileName.of("export", "csv", moment, utc))
        assertEquals("libellus_potionis_backup_20260603_143000.json", ExportFileName.of("backup", "json", moment, utc))
        assertEquals("libellus_potionis_report_20260603_143000.pdf", ExportFileName.of("report", "pdf", moment, utc))
    }

    @Test fun `the name shows the wall clock of the given zone`() {
        assertEquals(
            "libellus_potionis_report_20260603_163000.pdf",
            ExportFileName.of("report", "pdf", moment, ZoneId.of("Europe/Berlin")),
        )
    }

    /**
     * The device changes its zone while the app keeps running. The first call matters:
     * it initialises the object, and the zone of that moment must not stick.
     */
    @Test fun `the name follows a change of the device zone`() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"))
        assertEquals("libellus_potionis_report_20260603_163000.pdf", PdfReportBuilder.jobName(moment))
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
        assertEquals("libellus_potionis_report_20260603_103000.pdf", PdfReportBuilder.jobName(moment))
    }
}
