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
package de.godisch.potillus.ui.screen

// =============================================================================
// SettingsViewModel.kt – Settings, exports and backup import
// =============================================================================
//
// RESPONSIBILITIES:
//   - Reads and writes all user preferences via [IAppPreferences]; a failed
//     write is reported through [SettingsViewModel.writeFailures].
//   - Orchestrates CSV, PDF, and JSON export (delegates I/O to the util layer).
//   - Runs backup import in REPLACE or MERGE mode via [IBackupRepository].
//   - Exposes [SettingsUiState] with export/share status for the screen.
//
// WHY ViewModel (not AndroidViewModel)?
//   This is a plain ViewModel, not an AndroidViewModel: string resolution is
//   injected via [StringProvider] instead of calling getString() on a Context,
//   which keeps the ViewModel framework-agnostic and unit-testable without
//   Robolectric.
//
//   The Application context for export I/O is injected as [appContext] too, so
//   no Context parameter is needed on any export/import call-site.
//
// BackupRepository:
//   The database transaction that spans entries + drinks is owned by
//   [IBackupRepository], not inlined here, so this ViewModel holds no
//   AppDatabase reference.
//
// See ViewModels.kt (package overview) for the shared Flow → StateFlow
// pattern, @Immutable contract, manual-DI rationale, and Log-guard rule.
// =============================================================================

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.runtime.Immutable
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.godisch.potillus.BuildConfig
import de.godisch.potillus.PotillusApp
import de.godisch.potillus.R
import de.godisch.potillus.data.prefs.IAppPreferences
import de.godisch.potillus.data.repository.BackupDayChange
import de.godisch.potillus.data.repository.IBackupRepository
import de.godisch.potillus.data.repository.IDrinkRepository
import de.godisch.potillus.data.repository.IEntryRepository
import de.godisch.potillus.data.repository.ImportStats
import de.godisch.potillus.domain.model.*
import de.godisch.potillus.l10n.fmtCount
import de.godisch.potillus.l10n.formattingLocale
import de.godisch.potillus.l10n.perAppLocalizedContext
import de.godisch.potillus.util.AndroidIoBound
import de.godisch.potillus.util.BackupManager
import de.godisch.potillus.util.ExportResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Functional interface for Android string resource resolution.
 *
 * WHY inject this instead of extending [AndroidViewModel]?
 *   [AndroidViewModel] carries an [Application] and forces subclasses to
 *   declare it in the constructor, which leaks the Android framework into
 *   unit tests. By injecting a [StringProvider] lambda the ViewModel stays
 *   framework-agnostic: production code passes `app::getString`; tests pass
 *   a lambda that returns the resource ID as a string (sufficient for
 *   asserting which error message was set).
 */
fun interface StringProvider {
    /**
     * Resolves the string resource [id], formatting it with [args] if it
     * contains placeholders.
     *
     * @param id   Android string resource id.
     * @param args Optional format arguments for `%s` / `%d` placeholders.
     * @return The resolved (and formatted) localised string.
     */
    operator fun invoke(@StringRes id: Int, vararg args: Any): String
}

enum class ImportMode { REPLACE, MERGE }

/**
 * Outcome of an export or import, for the Settings and the Statistics screen.
 *
 * The message is already localised (built from string resources in the ViewModel)
 * so the UI can display it without needing the original string resource ID.
 *
 * WHY a sealed class instead of a single String?
 *   Callers can use `when (status)` to treat the two differently: an [Err] is
 *   always put in front of the user, a [Done] only where nothing else shows that
 *   it worked. Using a typed hierarchy is more robust than an ad-hoc boolean flag.
 */
sealed class ExportStatus {
    abstract val message: String

    data class Done(override val message: String) : ExportStatus()
    data class Err(override val message: String) : ExportStatus()
}

@Immutable
data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
    val exportStatus: ExportStatus? = null,
    /** Non-null when an export has succeeded and the file should be shared immediately. */
    val shareTarget: ExportResult? = null,
)

class SettingsViewModel(
    private val getString: StringProvider,
    /**
     * Application context, used solely for MediaStore and ContentResolver access
     * during CSV, PDF, and backup export/import operations.
     *
     * WHY applicationContext and not Activity context?
     *   A ViewModel must not hold a reference to an Activity or Fragment context.
     *   Activities are destroyed and re-created on configuration changes (rotation,
     *   language switch), and a ViewModel outlives them. Holding an Activity context
     *   would prevent the garbage collector from reclaiming it → memory leak.
     *
     *   The [Application] context (and any context obtained via
     *   [Context.getApplicationContext]) is safe because it is a singleton that
     *   lives for the entire process lifetime – exactly as long as the ViewModel's
     *   ViewModelStore. It does not hold a reference to any UI component.
     *
     *   The caller ([MainActivity.MainContent]) passes `app.applicationContext`
     *   explicitly, which makes the decision visible at the injection site rather
     *   than buried inside the ViewModel.
     */
    private val appContext: Context,
    private val prefs: IAppPreferences,
    private val entryRepo: IEntryRepository,
    private val drinkRepo: IDrinkRepository,
    private val backupRepo: IBackupRepository,
    /**
     * Whether the device can satisfy the biometric lock right now (a strong
     * biometric or a device credential is enrolled). Consulted ONLY when a
     * REPLACE import carries `biometricEnabled = true`: the lock fails closed
     * (see MainActivity, STARTUP SEQUENCE 2b), so arming it on a device that
     * cannot authenticate would lock the user out on the next start. The
     * factory passes `BiometricManager`; tests pass a constant.
     */
    private val deviceCanAuthenticate: () -> Boolean,
) : ViewModel() {

    companion object {
        private const val TAG = "SettingsViewModel"
    }

    /**
     * The preference setters below run through this, so a failed write reaches
     * the screen as [writeFailures] instead of ending the process (see
     * `WriteFailures.kt`). The backup export and import do not use it: they
     * report through [ExportStatus].
     */
    private val writes = WriteFailures()

    /** One technical reason per failed preference write; the screen shows a snackbar. */
    val writeFailures: SharedFlow<String> = writes.events

    private val _exportStatus = MutableStateFlow<ExportStatus?>(null)
    private val _shareTarget = MutableStateFlow<ExportResult?>(null)

    val uiState: StateFlow<SettingsUiState> = combine(
        prefs.settingsFlow,
        _exportStatus,
        _shareTarget,
    ) { settings, status, share ->
        SettingsUiState(settings, status, share)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

    // ── Preference setters ────────────────────────────────────────────────────
    // Each setter is a thin, fire-and-forget delegate to IAppPreferences, launched
    // on viewModelScope so the suspend write runs off the caller's thread and is
    // cancelled automatically when the ViewModel is cleared. A write that fails is
    // reported by [writes]. Value clamping (e.g. weight / limit ranges) lives in
    // AppPreferences, not here, so every call-site (UI, tests, future callers)
    // shares the same validation.

    /** Persists the selected [ThemeMode] (light / dark / follow system). */
    fun setThemeMode(m: ThemeMode) = writes.launch(viewModelScope) { prefs.setTheme(m) }

    /** Persists the day-change time (hour [h], minute [m]) atomically. */
    fun setDayChangeTime(h: Int, m: Int) = writes.launch(viewModelScope) { prefs.setDayChangeTime(h, m) }

    /** Persists the daily pure-alcohol limit in grams [g] (clamped in AppPreferences). */
    fun setDailyLimit(g: Double) = writes.launch(viewModelScope) { prefs.setDailyLimit(g) }

    /** Persists the weekly pure-alcohol limit in grams [g] (clamped in AppPreferences). */
    fun setWeeklyLimit(g: Double) = writes.launch(viewModelScope) { prefs.setWeeklyLimit(g) }

    /** Persists the maximum number of drink days per week [days] (1–7). */
    fun setMaxDrinkDaysPerWeek(days: Int) = writes.launch(viewModelScope) { prefs.setMaxDrinkDaysPerWeek(days) }

    /** Enables/disables the biometric app lock. */
    fun setBiometric(v: Boolean) = writes.launch(viewModelScope) { prefs.setBiometric(v) }

    /** Clears or re-sets FLAG_SECURE to allow/block screenshots and screen recordings. */
    fun setAllowScreenshots(v: Boolean) = writes.launch(viewModelScope) { prefs.setAllowScreenshots(v) }

    /** Enables/disables the glyph style of the traffic-light capacity indicator. */
    fun setAlternativeStatusSymbols(v: Boolean) = writes.launch(viewModelScope) { prefs.setAlternativeStatusSymbols(v) }

    /**
     * Persists the UI language BCP-47 tag [lang] (empty = follow system), then
     * runs [onStored].
     *
     * The app locale lives in a second store, AppCompat's own, and the two must
     * name the same language. The screen therefore switches the locale in
     * [onStored] rather than beside this call: a failed write leaves both on the
     * old language, and since the switch recreates the Activity, holding it back
     * also keeps the screen that reports the failure alive.
     *
     * @param onStored Runs on the main thread after the tag is stored, and not at
     *                 all when the write fails. It may outlive the composition
     *                 that passed it, so it must not hold an Activity.
     */
    fun setLanguage(lang: String, onStored: () -> Unit) = writes.launch(viewModelScope) {
        prefs.setLanguage(lang)
        onStored()
    }

    /** Persists the user's body weight in kilograms [kg] (clamped in AppPreferences). */
    fun setWeightKg(kg: Double) = writes.launch(viewModelScope) { prefs.setWeightKg(kg) }

    /** Removes the body weight; the blood-alcohol estimate disappears with it. */
    fun clearWeight() = writes.launch(viewModelScope) { prefs.clearWeight() }

    /** Persists the statistics start date [date] ("YYYY-MM-DD"). */
    fun setStatsFromDate(date: String) = writes.launch(viewModelScope) { prefs.setStatsFromDate(date) }

    /** Clears the outcome of an export or import after the user has read it. */
    fun clearExportStatus() {
        _exportStatus.value = null
    }

    /** Clears the pending share target after the share sheet has been launched. */
    fun clearShareTarget() {
        _shareTarget.value = null
    }

    // NOTE: CSV and PDF export live in StatsViewModel — data export now
    // lives on the Statistics screen, next to the statistics it exports. The JSON
    // backup export/import below stays here, as it concerns the whole data set
    // rather than the statistics view.

    /**
     * Exports all drinks and entries to a JSON backup file in shared storage and,
     * on success, sets [shareTarget] so the screen can offer a share sheet. That
     * sheet names the file and is the report of the success; [exportStatus] is
     * set only if the export failed.
     *
     * @param includeSettings When false, the file carries drinks and entries only
     *        and the `settings` key is left out, so importing it elsewhere leaves
     *        that device's preferences — body weight included — as they are.
     */
    @AndroidIoBound
    fun exportBackup(includeSettings: Boolean = true) {
        viewModelScope.launch {
            val entries = entryRepo.getAll()
            val drinks = drinkRepo.drinks.first()
            // The preferences live in a separate DataStore, so the backup only
            // captures them if we read a snapshot here and hand it to the writer.
            // Without this the exported JSON would omit every user setting.
            val settings = if (includeSettings) prefs.settingsFlow.first() else null
            val written = withContext(Dispatchers.IO) {
                BackupManager.exportToJson(appContext, drinks, entries, settings)
            }.getOrNull()
            if (written != null) {
                _shareTarget.value = written
            } else {
                _exportStatus.value = ExportStatus.Err(str(R.string.backup_failed))
            }
        }
    }

    /**
     * Imports a JSON backup from [uri] using the given [mode].
     *
     * Parsing/validation errors are mapped to a localised message; everything
     * between the parse and the message — the rows, the settings restore, the
     * re-derivation of the logical day — is [applyImport]. Updates
     * [exportStatus] with a success or error message.
     *
     * SETTINGS RESTORE: for [ImportMode.REPLACE] (a full restore) the backup's
     * preferences are applied via [applyImportedSettings]; for [ImportMode.MERGE]
     * the local preferences are kept untouched. A pre-v3 backup carries no
     * settings ([BackupManager.ImportResult.settings] is `null`) and changes
     * nothing in either mode.
     *
     * @param uri  The content URI the user picked.
     * @param mode REPLACE (wipe then import) or MERGE (add, skipping duplicates).
     */
    @AndroidIoBound
    fun importBackup(uri: Uri, mode: ImportMode) {
        viewModelScope.launch {
            // Reading the file (ContentResolver query + up to MAX_BACKUP_BYTES of
            // stream I/O) and parsing the JSON are blocking, potentially heavy
            // operations. viewModelScope dispatches on Dispatchers.Main.immediate,
            // so they MUST be moved off the main thread to avoid an ANR on large
            // backups — mirroring exportBackup() above, which already wraps its
            // I/O in withContext(Dispatchers.IO).
            val result = withContext(Dispatchers.IO) {
                BackupManager.importFromJson(appContext, uri)
            }
            if (result.error != null) {
                _exportStatus.value = ExportStatus.Err(localiseImportError(result.error))
                return@launch
            }

            try {
                val (stats, lockDropped) = applyImport(result, mode)

                val summary = if (mode == ImportMode.REPLACE) {
                    quantityStr(R.plurals.import_success_replace, stats.imported)
                } else {
                    quantityStr(R.plurals.import_success_merge, stats.imported, stats.skipped)
                }
                // The one restored setting that was NOT applied gets a sentence of
                // its own: silently dropping it would leave the user believing the
                // backup's lock is on.
                _exportStatus.value = ExportStatus.Done(
                    if (lockDropped) summary + "\n" + str(R.string.import_lock_not_restored) else summary,
                )

                // Keep the framework per-app locale in lock-step with the restored
                // language preference, exactly as the Settings language picker
                // does. Writing only the DataStore side (in applyImportedSettings)
                // would desynchronise the two, because AppCompatDelegate persists
                // its own locale independently — and PotillusApp.reconcileLanguage
                // would then settle the difference in favour of the language before
                // the import. setApplicationLocales recreates the Activity and must
                // run on Main; the success state above lives in this ViewModel
                // (which outlives the Activity), so it survives the recreation. The
                // call sits in this framework-aware wrapper — not in the
                // unit-tested applyImport — so that helper stays pure. The same
                // question applyImport asked, asked again here rather than handed
                // back: a third value in its result would exist for this one line
                // only.
                //
                // "(System)" is a language choice as well and gets the locales the
                // picker applies for it. A backup that says nothing about the
                // language leaves both stores alone.
                val restored = result.settings?.takeIf { mode == ImportMode.REPLACE }
                val restoredLocales = when {
                    restored == null -> null
                    restored.language.isNotEmpty() -> LocaleListCompat.forLanguageTags(restored.language)
                    result.explicitlyEmpty.language -> PotillusApp.systemAppLocales(appContext)
                    else -> null
                }
                if (restoredLocales != null) {
                    withContext(Dispatchers.Main) {
                        AppCompatDelegate.setApplicationLocales(restoredLocales)
                    }
                }
            } catch (e: Exception) {
                if (BuildConfig.DEBUG) Log.e(TAG, "importBackup: unexpected error", e)
                _exportStatus.value = ExportStatus.Err(str(R.string.import_error_read, "$e"))
            }
        }
    }

    /**
     * Writes a parsed backup into the database and the preferences, and puts
     * the derived logical day back in force over the rows that came in.
     *
     * The part of [importBackup] that does not need a `Context`: the parse
     * before it and the message after it do, so they stay in the caller, and
     * this helper can run against the fakes on the JVM. It returns what the
     * caller needs to phrase the outcome — the counts, and whether the backup
     * asked for the lock and did not get it.
     *
     * THREE STEPS, IN THIS ORDER:
     *
     *  1. THE ROWS. The transaction that spans entries + drinks is owned by
     *     [backupRepo], keeping this ViewModel free of AppDatabase. The day-change
     *     boundary handed in is the one the file's dates were derived under: the
     *     file's own when it carries a settings block, this device's otherwise.
     *     Only the repair of pre-0.85.0 calendar entries uses it; the days
     *     themselves are re-derived in step 3. Read from the flow rather than
     *     from the UI state, for the reason TodayViewModel.addEntry spells out:
     *     the state holds the defaults until the first emission.
     *
     *  2. THE SETTINGS. Restored from the backup only for a full REPLACE; MERGE
     *     deliberately keeps the local settings (see the SETTINGS RESTORE note in
     *     BackupManager). A pre-v3 backup has `result.settings == null` and
     *     changes nothing in either mode.
     *
     *  3. THE DAYS. The import inserts rows without deriving their day and
     *     invalidates the key in `logical_day_key` (see the header of
     *     BackupRepository). The realignment is run here and not left to the
     *     collector in PotillusApp: that one waits for a settings emission, which
     *     does not come from a MERGE, from a REPLACE without a settings block, or
     *     from a REPLACE whose block matches what is stored — DataStore skips a
     *     write that changes nothing and emits nothing for it. The imported rows
     *     would keep the file's days until the next start, wrong by a day
     *     wherever the file was written under another boundary. It runs under the
     *     settings in force AFTER step 2, which is why it comes last. The
     *     collector finds the key current afterwards and does nothing.
     *
     *     A failure in step 3 is not an import failure: the rows are in and the
     *     key still says "not derived", so the collector retries on the next
     *     emission, exactly as PotillusApp.keepLogicalDaysAligned reasons for its
     *     own run. Reporting it as an error would tell the user the import
     *     failed when it did not. `CancellationException` is not a failure and
     *     is rethrown.
     *
     * @param result The parsed backup; [BackupManager.ImportResult.error] must be
     *               `null`, which [importBackup] has checked.
     * @param mode   REPLACE (wipe then import) or MERGE (add, skipping duplicates).
     * @return The import counts, and `true` in the second position when the
     *         backup's lock was asked for and NOT applied.
     */
    @VisibleForTesting
    internal suspend fun applyImport(result: BackupManager.ImportResult, mode: ImportMode): Pair<ImportStats, Boolean> {
        val local = prefs.settingsFlow.first()
        val dayChange = BackupDayChange(
            hour = result.settings?.dayChangeHour ?: local.dayChangeHour,
            minute = result.settings?.dayChangeMinute ?: local.dayChangeMinute,
        )
        val stats = when (mode) {
            ImportMode.REPLACE -> backupRepo.importReplace(result.drinks, result.entries, dayChange)
            ImportMode.MERGE -> backupRepo.importMerge(result.drinks, result.entries, dayChange)
        }

        val restored = result.settings?.takeIf { mode == ImportMode.REPLACE }
        val lockDropped = restored != null &&
            !applyImportedSettings(restored, result.explicitlyEmpty, canAuthenticate = deviceCanAuthenticate())

        try {
            entryRepo.realignDays(prefs.settingsFlow.first())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (BuildConfig.DEBUG) Log.w(TAG, "applyImport: realignDays failed; the next settings emission retries", e)
        }
        return stats to lockDropped
    }

    /**
     * Applies a restored [settings] snapshot to the persistent preferences.
     *
     * Called from [applyImport] on a REPLACE import. Kept as a small, pure
     * (framework-free) helper so it can be unit-tested against a fake
     * [IAppPreferences] without an Android runtime — the one framework side
     * effect a language change needs (AppCompatDelegate) stays in the caller.
     *
     * An empty value is written back only where it is a choice:
     *  - `language == ""` ("(System)") and `statsFromDate == ""` (the whole
     *    history) are settings the user can pick, so a REPLACE restores them like
     *    any other. [explicitlyEmpty] confirms that the backup states them; when
     *    it does not, the key was missing or unusable, and the local value stays.
     *  - `weightKg == 0.0` (not set) is NOT written back, because
     *    [IAppPreferences.setWeightKg] clamps to ≥ 1 kg and would otherwise turn
     *    "unknown weight" into a bogus 1 kg body mass that feeds the BAC maths.
     *
     * All remaining values are written unconditionally; the setters re-clamp
     * every numeric range, so this is idempotent and safe even for a backup that
     * was hand-edited slightly out of range. One exception: `biometricEnabled =
     * true` is applied only when [canAuthenticate] — the lock fails closed, so
     * arming it on a device without a credential would lock the user out at the
     * next start. iOS applies the same rule.
     *
     * @param settings        The validated preferences parsed from the backup.
     * @param explicitlyEmpty Which empty values in [settings] the backup states.
     * @param canAuthenticate Whether the device can satisfy the lock right now.
     * @return `false` when the backup asked for the lock and it was NOT applied,
     *         so the caller can tell the user; `true` otherwise.
     */
    @VisibleForTesting
    internal suspend fun applyImportedSettings(
        settings: AppSettings,
        explicitlyEmpty: BackupManager.ExplicitlyEmpty,
        canAuthenticate: Boolean,
    ): Boolean {
        prefs.setTheme(settings.themeMode)
        prefs.setDayChangeTime(settings.dayChangeHour, settings.dayChangeMinute)
        prefs.setDailyLimit(settings.dailyLimitGrams)
        prefs.setWeeklyLimit(settings.weeklyLimitGrams)
        prefs.setMaxDrinkDaysPerWeek(settings.maxDrinkDaysPerWeek)
        val lockApplied = !settings.biometricEnabled || canAuthenticate
        prefs.setBiometric(settings.biometricEnabled && canAuthenticate)
        prefs.setAllowScreenshots(settings.allowScreenshots)
        prefs.setAlternativeStatusSymbols(settings.alternativeStatusSymbols)
        if (settings.language.isNotEmpty() || explicitlyEmpty.language) prefs.setLanguage(settings.language)
        if (settings.weightKg > 0.0) prefs.setWeightKg(settings.weightKg)
        if (settings.statsFromDate.isNotEmpty() || explicitlyEmpty.statsFromDate) {
            prefs.setStatsFromDate(settings.statsFromDate)
        }
        return lockApplied
    }

    /** Resolves string resource [id] formatted with [args] via the injected [StringProvider]. */
    private fun str(@StringRes id: Int, vararg args: Any): String = getString(id, *args)

    /**
     * Resolves plural resource [id] for [quantity], filled with [quantity] itself
     * and then [more], each as a figure of the app language ("1.500").
     *
     * Resolves through [perAppLocalizedContext] rather than the raw
     * [appContext]: on API 30–32 the Application context keeps the SYSTEM
     * locale (AppCompat's per-app-language back-port only localizes Activity
     * contexts), so a raw `appContext.resources` lookup would pick the wrong
     * language — and, for languages with richer plural rules than the system
     * one, potentially the wrong CLDR plural form. The wrapper is applied per
     * call so a runtime language switch is always reflected. [quantity] selects
     * the CLDR plural form. For messages with two numbers (e.g.
     * import_success_merge) that is the FIRST count, the only one that governs an
     * inflected word in the en/de sources.
     */
    private fun quantityStr(@PluralsRes id: Int, quantity: Int, vararg more: Int): String {
        val context = appContext.perAppLocalizedContext()
        val locale = context.formattingLocale()
        val figures = listOf(quantity, *more.toTypedArray()).map { it.fmtCount(locale) }
        return context.resources.getQuantityString(id, quantity, *figures.toTypedArray())
    }

    /** Maps a [BackupManager.ImportError] to a localised, user-facing message. */
    private fun localiseImportError(error: BackupManager.ImportError): String = when (error) {
        is BackupManager.ImportError.CouldNotRead -> str(R.string.import_error_could_not_read)
        is BackupManager.ImportError.FileEmpty -> str(R.string.import_error_empty)
        is BackupManager.ImportError.InvalidJson -> str(R.string.import_error_invalid_json)
        is BackupManager.ImportError.FileTooLarge -> str(R.string.import_error_file_too_large, error.maxBytes / 1_024 / 1_024)
        is BackupManager.ImportError.VersionTooHigh -> str(R.string.import_error_version_too_high, error.found, error.max)
        is BackupManager.ImportError.ReadError -> str(R.string.import_error_read, error.detail ?: "")
    }
}
