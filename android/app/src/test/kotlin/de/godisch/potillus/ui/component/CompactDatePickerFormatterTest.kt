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
 *
 * UNIT TEST — what the export dialog writes above its calendar
 *
 * The dates shown there are the app's compact ones, the spoken ones are Material's.
 */
package de.godisch.potillus.ui.component

import androidx.compose.material3.CalendarLocale
import androidx.compose.material3.DatePickerFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale

/**
 * Verifies [CompactDatePickerFormatter].
 *
 * Material's own formatter asks Android for its patterns, which a JVM test cannot
 * do. A stand-in takes its place and answers with a word that names the request.
 */
class CompactDatePickerFormatterTest {

    private val material = object : DatePickerFormatter {
        override fun formatMonthYear(monthMillis: Long?, locale: CalendarLocale): String? = "month"

        override fun formatDate(dateMillis: Long?, locale: CalendarLocale, forContentDescription: Boolean): String? =
            if (dateMillis == null) null else "spoken=$forContentDescription"
    }

    private val formatter = CompactDatePickerFormatter(material)

    /** Midnight UTC, which is how the picker hands over a day. */
    private val firstOfJune = LocalDate.of(2026, 6, 1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    @Test fun `the shown date is the compact one`() {
        assertEquals("01.06.2026", formatter.formatDate(firstOfJune, Locale.GERMAN))
    }

    @Test fun `the spoken date stays Material's`() {
        assertEquals(
            "spoken=true",
            formatter.formatDate(firstOfJune, Locale.GERMAN, forContentDescription = true),
        )
    }

    @Test fun `the month above the calendar stays Material's`() {
        assertEquals("month", formatter.formatMonthYear(firstOfJune, Locale.GERMAN))
    }

    /** `null` tells Material to show its placeholder. */
    @Test fun `without a selection there is no date`() {
        assertNull(formatter.formatDate(null, Locale.GERMAN))
    }
}
