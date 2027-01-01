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

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

// =============================================================================
// ExportFileName.kt – One naming scheme for every file the app exports
// =============================================================================
//
// WHY A SHARED BUILDER?
//   The CSV export, the JSON backup and the PDF report carry the same kind of
//   name: a prefix, the wall-clock time of the export, an extension. The iOS app
//   writes the same names, so a folder that holds files of both apps sorts by
//   time.
// =============================================================================

/** Builds names such as `libellus_potionis_export_20260603_143000.csv`. */
object ExportFileName {

    /**
     * Digits only, from the year down to the second: names sort by time, and no
     * language changes them.
     *
     * The formatter carries NO zone. It lives as long as the process, and a zone
     * attached to it would be the one of the app start: after a flight, every file
     * would be stamped with the time at the place of departure. [of] therefore
     * supplies the zone with each call.
     */
    private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")

    /**
     * Returns the file name for one export.
     *
     * @param kind      What the file holds: "export", "backup" or "report".
     * @param extension The file extension without its dot.
     * @param now       The moment of the export. The caller passes it in, so a file
     *                  that also states its time inside uses the same value twice.
     * @param zone      The zone whose wall clock the name shows. The default is
     *                  evaluated on every call and follows the device.
     */
    fun of(
        kind: String,
        extension: String,
        now: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String = "libellus_potionis_${kind}_${STAMP.format(now.atZone(zone))}.$extension"
}
