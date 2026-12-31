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

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.VisibleForTesting
import java.io.IOException

// =============================================================================
// DownloadsFile.kt – writing an export into the Downloads folder
// =============================================================================
//
// WHY ONE FUNCTION FOR BOTH EXPORTS
//   The CSV export and the JSON backup end the same way: create an entry in the
//   MediaStore, write the bytes into it, and take the entry back if that fails.
//   What can go wrong is the same as well, so the answer to it is written once.
//
// EVERY EXCEPTION IS A FAILED EXPORT
//   A full disk throws an [IOException], but that is not the whole list. The
//   MediaStore is another process, and it reports its own troubles through the
//   call: an [IllegalStateException] for an entry it cannot make unique, an
//   [IllegalArgumentException] for a folder it does not accept, a
//   [SecurityException] on a device whose policy forbids the write. Any of these
//   would end the app if it escaped, and the user would learn nothing. The import
//   answers in the same way, see [BackupManager.orCouldNotRead].
//
// AN UNFINISHED FILE IS TAKEN BACK
//   A half-written or empty file in Downloads looks like a backup and is none. So
//   the entry is deleted before the failure is reported.
// =============================================================================

/** Writes a finished document into the Downloads folder. */
object DownloadsFile {

    /**
     * Creates [fileName] in Downloads and writes [content] into it.
     *
     * No file-system permission is needed: MediaStore hands out the entry
     * (Android 10+). Blocking; call it on an I/O dispatcher.
     *
     * @param context  Context for ContentResolver access.
     * @param fileName Name the user sees; MediaStore appends a number if it is taken.
     * @param mimeType Type of the document, also used for the share intent.
     * @param content  The complete document.
     * @return The created file, or the reason why there is none. In that case no
     *         file is left behind.
     */
    @AndroidIoBound
    fun write(context: Context, fileName: String, mimeType: String, content: ByteArray): Result<ExportResult> {
        val resolver = context.contentResolver
        return createAndFill(
            create = { createEntry(resolver, fileName, mimeType) },
            fill = { uri -> fillEntry(resolver, uri, content) },
            discard = { uri -> resolver.delete(uri, null, null) },
        ).map { uri -> ExportResult(fileName, uri, mimeType) }
    }

    // The two steps are functions of their own rather than the lambdas themselves:
    // [AndroidIoBound] keeps code that needs a device out of the coverage figure,
    // and it covers the function it stands on, not a lambda inside it.

    /** Asks the MediaStore for a new entry in Downloads; `null` if it declines. */
    @AndroidIoBound
    private fun createEntry(resolver: ContentResolver, fileName: String, mimeType: String): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }
        return resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
    }

    /** Writes [content] into the entry [uri]. */
    @AndroidIoBound
    private fun fillEntry(resolver: ContentResolver, uri: Uri, content: ByteArray) {
        // A null stream is a FAILURE, not a success with no content: skipping the
        // write would leave an EMPTY file in Downloads while the app reports a
        // successful export.
        val stream = resolver.openOutputStream(uri)
            ?: throw IOException("The Downloads entry provided no output stream")
        stream.use { it.write(content) }
    }

    /**
     * Creates an entry, fills it, and discards it again if that fails.
     *
     * Apart from [write] and free of Android types, so a JVM test can drive the
     * order of the steps and every way out of them.
     *
     * @param create  Makes the entry, or returns `null` if it was refused.
     * @param fill    Writes the content into the entry.
     * @param discard Removes an entry that could not be filled. If that fails too,
     *                the first failure is the one reported, because it names the
     *                cause; the second is attached to it.
     * @return The filled entry, or whatever the steps threw.
     */
    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    internal fun <T : Any> createAndFill(
        create: () -> T?,
        fill: (T) -> Unit,
        discard: (T) -> Unit,
    ): Result<T> {
        val entry = try {
            create() ?: throw IOException("MediaStore declined to create the Downloads entry")
        } catch (e: Exception) {
            return Result.failure(e)
        }
        return try {
            fill(entry)
            Result.success(entry)
        } catch (e: Exception) {
            try {
                discard(entry)
            } catch (discardFailure: Exception) {
                e.addSuppressed(discardFailure)
            }
            Result.failure(e)
        }
    }
}
