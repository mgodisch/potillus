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

/**
 * The project's GPLv3 notice, as a backup file carries it.
 *
 * Single source of truth so the wording matches the header carried by every
 * source file and the backup iOS writes (`test-vectors/gpl-notice.json`). The
 * text is kept in English on purpose: it is a legal notice, not UI chrome, so it
 * is NOT a translatable string resource (and therefore does not affect the
 * per-locale `strings.xml` parity checked by `LocaleSyncTest`).
 *
 * WHERE THE EXPORTS CARRY A NOTICE
 *   - Backup: [HEADER_LINES] is embedded as a JSON `_comment` array by
 *     [BackupManager.exportToJson]. JSON has no comment syntax, so a dedicated,
 *     parser-ignored field is the faithful equivalent of a non-evaluated
 *     comment: the importer reads only the known keys and skips `_comment`.
 *   - PDF report: [PdfReportBuilder] writes a line of its own into the footer of
 *     the second page. It names the app and Android versions beside the license,
 *     so it is composed there and not taken from here.
 *   - CSV: intentionally none. CSV has no portable comment convention, and a
 *     leading `#`/comment line would surface as a spurious data row in spreadsheet
 *     importers, defeating the machine-readable purpose of the format.
 */
object GplNotice {

    /**
     * The license header as individual lines (no comment markers), ready to be
     * stored as a JSON array. Blank entries reproduce the paragraph breaks of
     * the canonical header.
     */
    val HEADER_LINES: List<String> = listOf(
        "Libellus Potionis - Privacy-Friendly Alcohol Tracker",
        "Copyright (c) 2026-2027 Martin A. Godisch <martin@godisch.de>",
        "",
        "This program is free software: you can redistribute it and/or modify it",
        "under the terms of the GNU General Public License as published by the",
        "Free Software Foundation, either version 3 of the License, or (at your",
        "option) any later version.",
        "",
        "This program is distributed in the hope that it will be useful, but",
        "WITHOUT ANY WARRANTY; without even the implied warranty of",
        "MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General",
        "Public License for more details.",
        "",
        "You should have received a copy of the GNU General Public License along",
        "with this program. If not, see <https://www.gnu.org/licenses/>.",
    )
}
