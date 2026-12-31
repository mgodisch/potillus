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
package de.godisch.potillus.data.prefs

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import de.godisch.potillus.data.security.KeystoreSecretStore
import de.godisch.potillus.domain.DayResolver
import de.godisch.potillus.domain.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.withContext
import okio.Buffer
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.time.ZoneId

// =============================================================================
// AppPreferences.kt – Persistent user settings via encrypted Jetpack DataStore
// =============================================================================
//
// WHY DataStore INSTEAD OF SharedPreferences?
//   SharedPreferences has several known issues:
//     - apply() can block the main thread on ANR under pressure
//     - Not type-safe (getString/getInt – wrong key → wrong type at runtime)
//     - Not Flow-aware (requires listeners / callbacks)
//   DataStore (Preferences) fixes all three: it is coroutine-based, type-safe
//   via typed keys, and exposes a Flow<Preferences> for reactive collection.
//
// WHY ENCRYPTED?
//   DataStore writes a Protobuf file to the app's private storage. On a rooted
//   device or via ADB with USB debugging enabled, that file can be read in
//   plain text. This app stores health-sensitive data (body weight and
//   alcohol-limit preferences) so application-level encryption is appropriate
//   on top of Android's mandatory File-Based Encryption (FBE).
//
// ENCRYPTION APPROACH – AES-256-GCM via EncryptedPreferencesSerializer:
//   Rather than replacing DataStore with EncryptedSharedPreferences (which
//   loses the Flow API) or using a third-party library, we inject a custom
//   Serializer<Preferences> that encrypts the file bytes before writing and
//   decrypts them after reading. DataStore's own atomicity guarantees
//   (temp-file + rename) are fully preserved.
//
//   The AES-256-GCM key lives in the Android Keystore under the alias
//   "potillus_prefs_key". The on-disk format is:
//     [12-byte IV] || [AES-256-GCM ciphertext + 16-byte authentication tag]
//   A fresh IV is generated for every write, so ciphertexts are never repeated.
//
// KEY TYPES:
//   intPreferencesKey / doublePreferencesKey / booleanPreferencesKey / stringPreferencesKey
//   Each key is strongly typed – type mismatches cause compile errors, not crashes.
//
// ATOMICITY:
//   DataStore guarantees that each call to edit{} is atomic: either all writes
//   in a lambda succeed, or none are applied. This is important for
//   setDayChangeTime(), which writes two keys (hour + minute) together.
// =============================================================================

/**
 * DataStore [Serializer] that wraps [PreferencesSerializer] with AES-256-GCM.
 *
 * The symmetric key is generated once in the Android Keystore under [keyAlias]
 * and never leaves it — TEE-backed on the minSdk-30 device population; it is
 * deliberately NOT StrongBox-backed (see [KeystoreSecretStore] for why). Each
 * [writeTo] call generates a fresh 12-byte
 * IV; the on-disk format is `[IV (12 bytes)] || [GCM ciphertext + 16-byte tag]`.
 *
 * WHY wrap [PreferencesSerializer] instead of encrypting individual values?
 *   Field-level encryption would require changing every read/write call-site in
 *   [AppPreferences]. Wrapping the serializer encrypts the whole file atomically
 *   with zero changes to the business-logic layer, and DataStore's own atomicity
 *   guarantees (temp-file + rename) are preserved.
 *
 * WHY not use [androidx.security.crypto.EncryptedSharedPreferences]?
 *   EncryptedSharedPreferences is synchronous and requires a [callbackFlow]
 *   wrapper to replicate the DataStore Flow contract. That adds complexity and
 *   reasoning overhead without any security benefit over this approach.
 *
 * WHY [ReplaceFileCorruptionHandler] in the caller?
 *   If the file cannot be decrypted for good (e.g. the Keystore key was lost in an
 *   OS update), we replace it with empty preferences rather than crashing. The user
 *   loses their settings but the app stays functional. A Keystore that merely does
 *   not answer never gets there, see [readFrom].
 *
 * @param keyAlias  Keystore alias under which the AES-256-GCM key is stored.
 *                  A stable, app-private alias dedicated to the preferences key.
 */
private class EncryptedPreferencesSerializer(
    keyAlias: String,
    override val defaultValue: Preferences = emptyPreferences(),
) : Serializer<Preferences> {

    /**
     * Keystore-backed AES-256-GCM envelope helper. All cipher and key
     * handling lives in [KeystoreSecretStore]; this serializer only bridges
     * between DataStore's stream API and that helper.
     */
    private val store = KeystoreSecretStore(keyAlias)

    // WHY two different I/O types here?
    //   DataStoreFactory.create() requires Serializer<T>, whose interface uses
    //   Java InputStream / OutputStream (our public contract below).
    //   PreferencesSerializer internally uses Okio BufferedSource / BufferedSink
    //   (changed in DataStore 1.1.0). We bridge between the two via okio.Buffer,
    //   which implements both BufferedSource and BufferedSink and can be
    //   constructed from a plain ByteArray.

    /**
     * Decrypts the DataStore backing file and deserialises it to [Preferences].
     *
     * On-disk layout is `[12-byte IV] || [AES-256-GCM ciphertext + tag]`. An empty
     * file (first run) yields [defaultValue]. A file that cannot be decrypted, now
     * or later, is surfaced as a [CorruptionException] so the configured
     * [ReplaceFileCorruptionHandler] can reset it instead of crashing the app.
     *
     * If the Keystore does not work at the moment, [KeystoreSecretStore.open] throws
     * an [IOException] of its own. It passes through here unchanged: the file stays as
     * it is, and [retryWhileUnreadable] and [firstOrNullIfUnreadable] treat it like
     * any other file that cannot be read now.
     *
     * @param input The encrypted backing-file stream.
     * @return The decrypted preferences snapshot.
     */
    override suspend fun readFrom(input: InputStream): Preferences {
        val bytes = withContext(Dispatchers.IO) { input.readBytes() }
        if (bytes.isEmpty()) return defaultValue
        return try {
            // Decrypt the [IV || ciphertext+tag] envelope via the shared helper.
            val plaintext = withContext(Dispatchers.Default) { store.open(bytes) }
            // Bridge: wrap plain bytes in an Okio Buffer so PreferencesSerializer
            // can read them via its BufferedSource-based API.
            PreferencesSerializer.readFrom(Buffer().apply { write(plaintext) })
        } catch (e: GeneralSecurityException) {
            throw CorruptionException("Preferences file could not be decrypted", e)
        }
    }

    /**
     * Serialises [t] and writes it to [output] encrypted with AES-256-GCM.
     *
     * A fresh 12-byte IV is generated for every write (so identical preferences
     * never produce identical ciphertext) and prepended to the output:
     * `[IV] || [ciphertext + tag]`.
     *
     * @param t      The preferences snapshot to persist.
     * @param output The backing-file output stream.
     */
    override suspend fun writeTo(t: Preferences, output: OutputStream) {
        // Bridge: let PreferencesSerializer write into an in-memory Okio Buffer,
        // then extract the raw bytes for encryption.
        val plainBuf = Buffer()
        PreferencesSerializer.writeTo(t, plainBuf)
        val plaintext = plainBuf.readByteArray()

        // Seal: the helper generates a fresh IV per call and returns IV || ciphertext+tag.
        val sealed = withContext(Dispatchers.Default) { store.seal(plaintext) }

        // Write the envelope to the DataStore backing file (Java OutputStream).
        withContext(Dispatchers.IO) { output.write(sealed) }
    }
}

// NOTE: there is no Context extension delegate for the DataStore. The encrypted
// DataStore is private to AppPreferences and created there, using
// DataStoreFactory.create() + EncryptedPreferencesSerializer.

/**
 * Pause between two attempts to read an unreadable settings file, see
 * [retryWhileUnreadable]. Long enough not to keep the storage busy, short enough
 * that the screens follow soon after the file is readable.
 */
@VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
internal const val READ_RETRY_MS = 2_000L

/**
 * Wraps a raw DataStore [Preferences] stream so a transient read [IOException]
 * leads to another attempt instead of propagating to every collector.
 *
 * WHY THIS IS NEEDED (and why the corruption handler is not enough):
 *   Two distinct failure modes can occur while reading the encrypted DataStore,
 *   and they are recovered in two different places:
 *     - A lasting *decryption / parse* failure (e.g. the Keystore key was lost in
 *       an OS update) is raised by the serializer as a [CorruptionException] and
 *       repaired by the [ReplaceFileCorruptionHandler] configured on the
 *       DataStore, which resets the backing file to empty preferences.
 *     - A *transient* read failure — a plain [IOException] surfaced on the
 *       `dataStore.data` flow (e.g. a momentarily unreadable file, or a Keystore
 *       that does not answer) — is NOT a
 *       corruption, so the corruption handler never sees it. Left unhandled it
 *       would propagate to every collector, including the ones that
 *       `MainActivity.onCreate` and `PotillusApp.onCreate` start, and crash the
 *       app. Everything but an [IOException] is rethrown: it is a genuine bug and
 *       must stay loud.
 *
 * WHY NOT EMIT THE DEFAULTS, as the Jetpack DataStore guidance suggests? Because
 *   nobody could tell them from settings the user chose. The biometric lock is off
 *   by default, so an unreadable file would open the diary of a user who had set a
 *   lock, and the logical days would be derived anew under a day-change time that
 *   is not theirs. Emitting nothing is the honest answer. DataStore reads the file
 *   afresh for every new collection as long as no read has succeeded, so
 *   collecting again is all a retry takes; after the first success it serves the
 *   settings from memory, and this function has nothing left to do.
 *
 * Pure and Android-free: it only transforms a [Flow], so it is unit-testable on
 * the JVM without a device or a [Context] (see `AppPreferencesIoSafetyTest`).
 *
 * `internal` + [VisibleForTesting] so the test source set can call it directly;
 * within this file it is used by `settingsFlow`.
 *
 * @param source The raw `dataStore.data` stream (or any [Preferences] flow).
 * @return The same stream, collected again after [READ_RETRY_MS] whenever it
 *               fails with an [IOException]; other exceptions are rethrown.
 */
@VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
internal fun retryWhileUnreadable(source: Flow<Preferences>): Flow<Preferences> = source.retryWhen { cause, _ ->
    val unreadable = cause is IOException
    if (unreadable) delay(READ_RETRY_MS)
    unreadable
}

/**
 * The first snapshot of [source], or `null` if reading it fails with an
 * [IOException]. The one-shot counterpart of [retryWhileUnreadable], for
 * [IAppPreferences.readOrNull]; Android-free for the same reason.
 */
@VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
internal suspend fun firstOrNullIfUnreadable(source: Flow<Preferences>): Preferences? = try {
    source.first()
} catch (e: IOException) {
    null
}

/**
 * Reads a raw DataStore snapshot as [AppSettings], filling absent keys with the
 * defaults declared on [AppSettings] itself.
 *
 * DERIVED, NOT REPEATED. Every fallback below reads its value from one
 * [AppSettings] instance rather than restating a literal. Two lists of defaults
 * drift apart unnoticed, and a fresh install then gets values no one has
 * chosen. A literal here cannot diverge from the data class because there is no
 * literal here.
 *
 * A NEW FIELD CANNOT REINTRODUCE THE BUG. `defaultsAreTheDataClassDefaults` in
 * AppPreferencesDefaultsTest asserts that an EMPTY snapshot maps to
 * `AppSettings()` as a whole value, so any field added with a hand-written
 * fallback fails that test the moment it disagrees.
 *
 * THE ONE DELIBERATE EXCEPTION is [AppSettings.statsFromDate]: a fresh install
 * counts statistics from the day it was installed on rather than from the data
 * class's empty-string sentinel. That day is the LOGICAL one, under the day-change
 * time of this same snapshot. Someone who installs the app at one in the morning
 * and logs the evening's drinks files them under the day before, and a start date
 * on the calendar day would leave exactly those entries out.
 *
 * @param installMillis When the app was installed, Unix timestamp in milliseconds.
 *        Passed in because it comes from the package manager, which this pure
 *        function must not reach for.
 * @param zone The zone the installation time is read in; the device zone in
 *        production.
 */
internal fun Preferences.toAppSettings(
    installMillis: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): AppSettings {
    val defaults = AppSettings()
    val dayChangeHour = this[AppPreferences.KEY_DAY_HOUR] ?: defaults.dayChangeHour
    val dayChangeMinute = this[AppPreferences.KEY_DAY_MINUTE] ?: defaults.dayChangeMinute
    return AppSettings(
        themeMode = runCatching { ThemeMode.valueOf(this[AppPreferences.KEY_THEME] ?: "") }
            .getOrDefault(defaults.themeMode),
        dayChangeHour = dayChangeHour,
        dayChangeMinute = dayChangeMinute,
        dailyLimitGrams = this[AppPreferences.KEY_DAILY_LIMIT]
            ?.let { AppSettings.wholeNumber(it, AppSettings.MAX_DAILY_LIMIT) } ?: defaults.dailyLimitGrams,
        weeklyLimitGrams = this[AppPreferences.KEY_WEEKLY_LIMIT]
            ?.let { AppSettings.wholeNumber(it, AppSettings.MAX_WEEKLY_LIMIT) } ?: defaults.weeklyLimitGrams,
        maxDrinkDaysPerWeek = this[AppPreferences.KEY_MAX_DRINK_DAYS] ?: defaults.maxDrinkDaysPerWeek,
        biometricEnabled = this[AppPreferences.KEY_BIOMETRIC] ?: defaults.biometricEnabled,
        allowScreenshots = this[AppPreferences.KEY_ALLOW_SCREENSHOTS] ?: defaults.allowScreenshots,
        alternativeStatusSymbols = this[AppPreferences.KEY_ALT_STATUS_SYMBOLS]
            ?: defaults.alternativeStatusSymbols,
        language = this[AppPreferences.KEY_LANGUAGE] ?: defaults.language,
        weightKg = this[AppPreferences.KEY_WEIGHT_KG]
            ?.let { AppSettings.wholeNumber(it, AppSettings.MAX_WEIGHT_KG) } ?: defaults.weightKg,
        statsFromDate = this[AppPreferences.KEY_STATS_FROM] ?: DayResolver.resolve(
            timestampMillis = installMillis,
            utcOffsetSeconds = DayResolver.utcOffsetSeconds(installMillis, zone),
            changeHour = dayChangeHour,
            changeMinute = dayChangeMinute,
        ),
    )
}

/**
 * Writes the derived statistics start into a store that holds none, so that it stays
 * the day it is.
 *
 * [toAppSettings] derives that day in the device's zone. The zone changes when the
 * user travels, and a start read anew every time would move with it: an installation
 * late in the evening in Berlin falls on the next day in Tokyo, and the first
 * evening's drinks would leave every statistic. A key that is present is left alone,
 * also when it holds "" (the whole history), because that is the user's choice.
 *
 * @param installMillis See [toAppSettings].
 * @param zone See [toAppSettings].
 */
internal fun MutablePreferences.settleStatsFrom(
    installMillis: Long,
    zone: ZoneId = ZoneId.systemDefault(),
) {
    if (this[AppPreferences.KEY_STATS_FROM] == null) {
        this[AppPreferences.KEY_STATS_FROM] = toAppSettings(installMillis, zone).statsFromDate
    }
}

/** Whether a raw snapshot says that the app was locked from the menu; absent means no. */
internal fun Preferences.isLockedByHand(): Boolean = this[AppPreferences.KEY_LOCKED_BY_HAND] ?: false

/**
 * Reads and writes all user preferences via an encrypted Jetpack DataStore.
 *
 * Exposes a single [settingsFlow] that combines all keys into an [AppSettings]
 * snapshot so ViewModels need only one `collect` call to react to any change.
 *
 * The backing file is encrypted with AES-256-GCM via [EncryptedPreferencesSerializer];
 * the key is held in the Android Keystore under [PREFS_KEY_ALIAS].
 *
 * @param context  Application context (must outlive the DataStore instance).
 */
class AppPreferences(private val context: Context) : IAppPreferences {

    companion object {
        // ── Android Keystore alias ────────────────────────────────────────────
        // The app-private Android Keystore alias for the preferences encryption key.
        private const val PREFS_KEY_ALIAS = "potillus_prefs_key"

        // ── Typed preference keys ─────────────────────────────────────────────
        // The string argument is the key name in the underlying protobuf file.
        // Do NOT change existing key names after release – it would lose users'
        // current settings silently.
        //
        // WHY internal (not private)?
        //   internal visibility makes these keys accessible to the test source
        //   set of the same Gradle module, so unit tests can verify that the
        //   correct key name is used. They are NOT part of the IAppPreferences
        //   interface; callers always go through the typed set*/get* functions.
        internal val KEY_THEME = stringPreferencesKey("theme_mode")
        internal val KEY_DAY_HOUR = intPreferencesKey("day_change_hour")
        internal val KEY_DAY_MINUTE = intPreferencesKey("day_change_minute")

        // KEY_DAILY_LIMIT keeps the key name "custom_limit_grams", under which
        // existing installations store their daily limit.
        internal val KEY_DAILY_LIMIT = doublePreferencesKey("custom_limit_grams")
        internal val KEY_WEEKLY_LIMIT = doublePreferencesKey("weekly_limit_grams")

        // KEY_MAX_DRINK_DAYS keeps the stored key name "custom_max_drink_days" for
        // the same reason.
        internal val KEY_MAX_DRINK_DAYS = intPreferencesKey("custom_max_drink_days")
        internal val KEY_BIOMETRIC = booleanPreferencesKey("biometric_lock")
        internal val KEY_ALLOW_SCREENSHOTS = booleanPreferencesKey("allow_screenshots")
        internal val KEY_ALT_STATUS_SYMBOLS = booleanPreferencesKey("alt_status_symbols")
        internal val KEY_LANGUAGE = stringPreferencesKey("language")
        internal val KEY_WEIGHT_KG = doublePreferencesKey("weight_kg")
        internal val KEY_STATS_FROM = stringPreferencesKey("stats_from_date")

        // No setting but a state, and therefore not part of toAppSettings; see
        // IAppPreferences.isLockedByHand.
        internal val KEY_LOCKED_BY_HAND = booleanPreferencesKey("locked_by_hand")

        // RETIRED KEY NAMES, not to be used again: "gender", "limit_mode",
        // "weekly_gram_mode", "week_start_day" and "info_dialog_shown_year". An
        // existing DataStore file may still hold values under them, which
        // settingsFlow ignores.
    }

    /**
     * The encrypted DataStore instance.
     *
     * WHY [DataStoreFactory.create] instead of the [preferencesDataStore] delegate?
     *   The delegate creates a plain-text DataStore. [DataStoreFactory.create]
     *   lets us inject [EncryptedPreferencesSerializer], which encrypts the file
     *   bytes before they hit the filesystem. All DataStore guarantees (atomicity
     *   via temp-file + rename, single-writer coroutine, Flow reactivity) are
     *   fully preserved.
     *
     * [ReplaceFileCorruptionHandler]: if decryption throws a [CorruptionException]
     *   (e.g. after an OS update that lost the Keystore key), the file is
     *   replaced with empty preferences rather than crashing the app.
     *
     * KNOWN RESIDUAL — THE LOCK FAILS OPEN HERE. This handler answers with the
     *   defaults, and the default of `biometricEnabled` is `false`: after the loss
     *   of the Keystore key the app starts unlocked. The stored choice is gone for
     *   good at that point, so keeping the diary closed would lock its owner out
     *   with no way back, and a prompt would surprise a user who never chose a
     *   lock. iOS behaves alike (`PreferencesStore`, "unusable"); SECURITY.md
     *   states the limit. A file that merely cannot be read NOW is a different
     *   case and keeps the app closed, see [retryWhileUnreadable] and [readOrNull].
     *
     * [preferencesDataStoreFile] produces
     *   `files/datastore/potillus_settings.preferences_pb`, the path the
     *   [preferencesDataStore] delegate would use as well.
     */
    private val dataStore: DataStore<Preferences> = DataStoreFactory.create(
        serializer = EncryptedPreferencesSerializer(keyAlias = PREFS_KEY_ALIAS),
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        produceFile = { context.preferencesDataStoreFile("potillus_settings") },
    )

    /**
     * When this app installation was first created on the device, as a Unix
     * timestamp in milliseconds.
     *
     * That is [PackageManager.getPackageInfo.firstInstallTime], the time when the APK
     * was first installed (not updated). Falls back to the current time if the
     * package info is unavailable for any reason.
     *
     * KOTLIN "by lazy":
     *   The value is computed on first access and then cached for the lifetime
     *   of this AppPreferences instance. Thread-safe by default.
     *
     * [toAppSettings] derives the default of [AppSettings.statsFromDate] from it
     * when the user has not explicitly set a statistics start date.
     */
    private val installMillis: Long by lazy {
        try {
            context.packageManager.getPackageInfo(context.packageName, 0).firstInstallTime
        } catch (e: Exception) {
            System.currentTimeMillis()
        }
    }

    /**
     * Reactive stream of all settings as a single [AppSettings] snapshot.
     *
     * DataStore emits a new value whenever any key changes. The [map] operator
     * converts the raw [androidx.datastore.preferences.core.Preferences] map
     * into a typed [AppSettings] object.
     *
     * The mapping itself is [toAppSettings], a pure function so the first-run
     * defaults can be asserted from a plain JVM test. Absent keys take their value
     * from [AppSettings] rather than from a literal restated here; the one
     * deliberate exception is [AppSettings.statsFromDate], which is derived from
     * [installMillis] so statistics start on the day of the installation until the
     * user picks another. [settleStatsFrom] stores that day at the first start.
     *
     * While the file cannot be read, the stream emits nothing and tries again
     * ([retryWhileUnreadable]), so a momentary read fault neither crashes a
     * collector nor hands it settings the user did not choose.
     */
    override val settingsFlow: Flow<AppSettings> =
        retryWhileUnreadable(dataStore.data).map { it.toAppSettings(installMillis) }

    override suspend fun readOrNull(): AppSettings? =
        firstOrNullIfUnreadable(dataStore.data)?.toAppSettings(installMillis)

    override suspend fun isLockedByHand(): Boolean? =
        firstOrNullIfUnreadable(dataStore.data)?.isLockedByHand()

    // ── Write functions ───────────────────────────────────────────────────────
    // Each function calls save{} which wraps DataStore's edit{} for a single key.
    // All are suspend functions – they must be called from a coroutine. A failed
    // write throws, so a ViewModel launches them through `WriteFailures`.
    //
    // These one-line overrides intentionally carry no KDoc of their own —
    // each inherits its contract documentation from the corresponding member of
    // [IAppPreferences] (Dokka renders inherited KDoc on overrides). The only
    // behaviour added here over the contract is range clamping, shown inline via
    // coerceIn(...) or as the upper bound handed to AppSettings.wholeNumber.

    override suspend fun setTheme(mode: ThemeMode) = save { it[KEY_THEME] = mode.name }
    override suspend fun setDailyLimit(g: Double) =
        save { it[KEY_DAILY_LIMIT] = AppSettings.wholeNumber(g, AppSettings.MAX_DAILY_LIMIT) }
    override suspend fun setWeeklyLimit(g: Double) =
        save { it[KEY_WEEKLY_LIMIT] = AppSettings.wholeNumber(g, AppSettings.MAX_WEEKLY_LIMIT) }
    override suspend fun setBiometric(v: Boolean) = save { it[KEY_BIOMETRIC] = v }
    override suspend fun setLockedByHand(v: Boolean) = save { it[KEY_LOCKED_BY_HAND] = v }
    override suspend fun setAllowScreenshots(v: Boolean) = save { it[KEY_ALLOW_SCREENSHOTS] = v }
    override suspend fun setAlternativeStatusSymbols(v: Boolean) = save { it[KEY_ALT_STATUS_SYMBOLS] = v }
    override suspend fun setLanguage(lang: String) = save { it[KEY_LANGUAGE] = lang }
    override suspend fun setWeightKg(kg: Double) =
        save { it[KEY_WEIGHT_KG] = AppSettings.wholeNumber(kg, AppSettings.MAX_WEIGHT_KG) }
    override suspend fun clearWeight() = save { it.remove(KEY_WEIGHT_KG) }
    override suspend fun setMaxDrinkDaysPerWeek(days: Int) = save { it[KEY_MAX_DRINK_DAYS] = days.coerceIn(1, 7) }

    /**
     * Writes day-change hour and minute in a single atomic transaction.
     *
     * DataStore's [edit] lambda is atomic: either both keys are written, or
     * neither is. This prevents the app from ever reading a state where the
     * hour has been updated but the minute has not (or vice versa), which
     * could temporarily assign a drink to the wrong logical date.
     *
     * Values are clamped to the valid clock ranges, like in every other setter of
     * this class: range clamping lives in AppPreferences, so every call-site shares
     * the same validation. The only caller is the Material TimePicker, which cannot
     * produce out-of-range values; the clamp protects the invariant against other
     * callers.
     *
     * @param hour    New day-change hour (0–23); out-of-range values are clamped.
     * @param minute  New day-change minute (0–59); out-of-range values are clamped.
     */
    override suspend fun setDayChangeTime(hour: Int, minute: Int) = save {
        it[KEY_DAY_HOUR] = hour.coerceIn(0, 23)
        it[KEY_DAY_MINUTE] = minute.coerceIn(0, 59)
    }

    /**
     * Persists the statistics start date.
     *
     * @param date  ISO-8601 date string ("YYYY-MM-DD").
     */
    override suspend fun setStatsFromDate(date: String) = save { it[KEY_STATS_FROM] = date }

    override suspend fun settleStatsFrom() = save { it.settleStatsFrom(installMillis) }

    /** Thin wrapper around [DataStore.edit] to reduce boilerplate in the setXxx functions. */
    private suspend fun save(block: (MutablePreferences) -> Unit) {
        dataStore.edit(block)
    }
}
