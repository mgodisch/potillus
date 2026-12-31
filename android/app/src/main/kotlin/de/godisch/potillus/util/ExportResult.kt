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

import android.net.Uri

// =============================================================================
// ExportResult.kt – Return type shared by all export functions
// =============================================================================
//
// WHY A SHARED RETURN TYPE?
//   CsvExporter and BackupManager both write a file to the MediaStore Downloads
//   folder (see DownloadsFile.kt) and then offer it for sharing via an Intent. By returning the same
//   [ExportResult] type, their callers can handle both cases with identical code
//   (no if/when on the type).
//
//   NOTE: the PDF report does not flow through [ExportResult]. It is rendered to
//   HTML (PdfReportBuilder) and handed to the system print dialog
//   (WebViewPdfPrinter), which owns saving and sharing the PDF itself.
//
// MediaStore vs FileProvider:
//   On Android 10+, apps should write shared files to MediaStore (via
//   ContentResolver.insert + openOutputStream) rather than directly to
//   file paths. MediaStore returns a content:// URI that can be safely
//   shared with other apps via FLAG_GRANT_READ_URI_PERMISSION.
//   The [uri] field carries this content:// URI.
// =============================================================================

/**
 * Returned by every export function on success.
 *
 * On failure the exporters return the cause as a failed [Result], and the
 * ViewModel shows an error message from string resources.
 *
 * @param fileName  Human-readable name of the created file
 *                  (e.g. "libellus_potionis_export_20250526_143000.csv"). Shown in the
 *                  share-sheet title.
 * @param uri       MediaStore `content://` URI of the created file.
 *                  Used to build the share [android.content.Intent] with
 *                  [android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION].
 * @param mimeType  MIME type string for the share intent
 *                  (e.g. "text/csv", "application/pdf", "application/json").
 */
@AndroidIoBound
data class ExportResult(
    val fileName: String,
    val uri: Uri,
    val mimeType: String,
)
