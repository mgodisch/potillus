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

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.app.LocaleManagerCompat
import androidx.core.app.ShareCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.godisch.potillus.PotillusApp
import de.godisch.potillus.R
import de.godisch.potillus.domain.AppLock
import de.godisch.potillus.domain.DayResolver
import de.godisch.potillus.domain.model.*
import de.godisch.potillus.l10n.SupportedLocales
import de.godisch.potillus.l10n.fmt0
import de.godisch.potillus.l10n.formattingLocale
import de.godisch.potillus.l10n.localizedContextFor
import de.godisch.potillus.ui.component.*
import de.godisch.potillus.ui.theme.errorColor
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Settings tab, organised into six sections:
 *   1. Personal data    – body weight (used by the BAC estimate)
 *   2. Limits           – daily / weekly gram limits and max drink-days per week
 *   3. Statistics       – day-change time, week start, statistics-start date
 *   4. Backup           – JSON import / export
 *   5. Security         – biometric access lock, screenshot permission
 *   6. Appearance       – theme, language
 *
 * CSV/PDF data export lives on the Statistics screen; only the JSON
 * backup import/export lives here.
 *
 * @param vm The [SettingsViewModel]; defaults to the Activity-scoped instance.
 * @param onBack Invoked when the top-bar Up arrow is tapped (returns to the
 *               screen from which Settings was opened).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    vm: SettingsViewModel = viewModel(),
    onBack: () -> Unit = {},
    /**
     * Runs a biometric prompt to authorise toggling the biometric lock and calls
     * back with the result. Supplied by [MainActivity] via the navigation graph.
     * The default auto-authorises so that `@Preview` and other default callers
     * render without a real prompt.
     */
    onAuthenticate: (onResult: (AppLock.ToggleResult) -> Unit) -> Unit = { it(AppLock.ToggleResult.AUTHORISED) },
) {
    val state by vm.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Per-app locale for the two gram limits (see l10n/NumberFormat.kt).
    val locale = context.formattingLocale()
    val settings = state.settings

    // rememberSaveable so open dialogs and — most importantly — the
    // picked-but-not-yet-confirmed import URI survive a configuration change.
    // `pendingImportUri` is the highest-impact case: a rotation between picking a
    // backup file and choosing REPLACE/MERGE would otherwise drop the URI and
    // silently abort the import. `android.net.Uri` is Parcelable, so the default
    // saver handles it. (The two dropdown-`expanded` flags further below stay plain
    // `remember`: a collapsed menu on recreation is trivially re-openable.)
    var showTimePicker by rememberSaveable { mutableStateOf(false) }
    var showDailyLimit by rememberSaveable { mutableStateOf(false) }
    var showWeeklyLimit by rememberSaveable { mutableStateOf(false) }
    var showMaxDrinkDays by rememberSaveable { mutableStateOf(false) }
    var showWeightInput by rememberSaveable { mutableStateOf(false) }
    var showImportMode by rememberSaveable { mutableStateOf(false) }
    var showStatDatePicker by rememberSaveable { mutableStateOf(false) }
    var pendingImportUri by rememberSaveable { mutableStateOf<android.net.Uri?>(null) }

    // What the NEXT export writes, not a stored preference: on at every open, like
    // iOS' @State in SettingsScreen.swift. It belongs HERE and not inside the
    // backup card's `item { }`: a LazyColumn disposes items that scroll out of
    // view, so a plain `remember` down there would silently flip the switch back
    // on whenever the card left the screen and came back. rememberSaveable for the
    // same reason the dialog flags above use it — a rotation must not change what
    // the Export button is about to write.
    var includeSettingsInExport by rememberSaveable { mutableStateOf(true) }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            pendingImportUri = uri
            showImportMode = true
        }
    }

    // Share the exported file immediately after a successful export.
    // The share chooser is opened once and then cleared so it does not
    // reappear on recomposition.
    //
    // Only the JSON backup export produces a shareTarget on this screen
    // ("application/json" from BackupManager.exportToJson): CSV and PDF export
    // are on the Statistics screen, and the PDF path never writes a file at
    // all — the system print dialog owns saving/sharing there. ACTION_SEND is
    // the right base for a JSON backup (messengers, email, cloud storage —
    // there is no dedicated "JSON viewer" audience).
    val shareTarget = state.shareTarget
    LaunchedEffect(shareTarget) {
        shareTarget ?: return@LaunchedEffect

        val intent = ShareCompat.IntentBuilder(context)
            .setType(shareTarget.mimeType)
            .addStream(shareTarget.uri)
            .setChooserTitle(shareTarget.fileName)
            .createChooserIntent()
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(intent)
        vm.clearShareTarget()
    }

    // A failed preference write is reported here rather than ending the app.
    val snackbarHost = remember { SnackbarHostState() }
    WriteFailureSnackbars(vm.writeFailures, snackbarHost)

    // For the message the biometric-lock switch shows on a device without a screen
    // lock. The switch's callback is no composable, so the text is resolved here.
    val messageScope = rememberCoroutineScope()
    val lockNeedsScreenLock = stringResource(R.string.biometric_needs_screen_lock)

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        // Padded by hand: this screen has no bottom bar to hold the snackbar
        // clear of the system navigation bar (see the LazyColumn below).
        snackbarHost = {
            SnackbarHost(snackbarHost, Modifier.windowInsetsPadding(WindowInsets.navigationBars))
        },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                            tint = MaterialTheme.colorScheme.onPrimary,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    titleContentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            )
        },
    ) { paddingValues ->
        LazyColumn(
            // The Settings screen has no bottom navigation bar (unlike the four
            // main screens), so its content would otherwise scroll underneath the
            // system navigation bar. Add that inset to the bottom padding so the
            // last item (and its spacing) stays fully visible above the gesture/
            // button bar.
            contentPadding = PaddingValues(
                start = 16.dp,
                top = 16.dp,
                end = 16.dp,
                bottom = 16.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxSize().padding(paddingValues),
        ) {
            // ── 1. Personal data (body weight) ──────────────────────
            item { SettingsSectionHeader(stringResource(R.string.personal_data)) }
            item {
                SectionCard {
                    // LAYOUT HARDENING: the label carries the weight so the
                    // fixed-size edit button is measured first and can never be
                    // pushed out of the row by a verbose translation. The sibling
                    // switch rows below use the same pattern.
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.body_weight) + ": " +
                                if (settings.weightKg > 0) "${settings.weightKg.toInt()} kg" else stringResource(R.string.not_set),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { showWeightInput = true }) { Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.change), tint = MaterialTheme.colorScheme.primary) }
                    }
                    // What the weight is for, or what its absence costs. Without
                    // it the field would stand there without a reason to fill it.
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(
                            if (settings.weightKg > 0) R.string.weight_desc else R.string.weight_desc_unset,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    // The way back to "not set", and with it the way to switch the
                    // estimate off: the input dialog accepts no empty value. Same
                    // shape as the button that clears the statistics start below.
                    if (settings.weightKg > 0) {
                        TextButton(
                            onClick = { vm.clearWeight() },
                            modifier = Modifier.align(Alignment.End),
                        ) {
                            Text(stringResource(R.string.weight_clear), color = errorColor())
                        }
                    }
                }
            }

            // ── 2. Limits (always all three at once) ─────────────
            // Daily gram limit AND weekly gram limit AND max drink-days/week are
            // all in force simultaneously; there is no guideline mode or toggle.
            item { SettingsSectionHeader(stringResource(R.string.limits)) }
            item {
                SectionCard {
                    // Daily gram limit
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.daily_limit_grams) + ": ${settings.dailyLimitGrams.fmt0(locale)} g",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { showDailyLimit = true }) { Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.change), tint = MaterialTheme.colorScheme.primary) }
                    }
                    Spacer(Modifier.height(4.dp))
                    // Weekly gram limit
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.weekly_limit_grams) + ": ${settings.weeklyLimitGrams.fmt0(locale)} g",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { showWeeklyLimit = true }) { Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.change), tint = MaterialTheme.colorScheme.primary) }
                    }
                    Spacer(Modifier.height(4.dp))
                    // Max drink days per week
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        // The visible label abbreviates ("Max. Drinking Days/7
                        // Days"), which a screen reader meets as letters and a
                        // slash; spelled out it does not fit beside its value. The
                        // spoken label writes it out. iOS carries the same pair.
                        val spokenDrinkDays = stringResource(
                            R.string.a11y_caption_value,
                            stringResource(R.string.a11y_drink_days_setting),
                            settings.maxDrinkDaysPerWeek.toString(),
                        )
                        Text(
                            stringResource(R.string.drink_days_setting) + ": ${settings.maxDrinkDaysPerWeek}",
                            style = MaterialTheme.typography.bodyMedium,
                            // clearAndSetSemantics, not semantics: the abbreviation
                            // must not reach a reader at all, and this Text has no
                            // children to lose by clearing.
                            modifier = Modifier.weight(1f)
                                .clearAndSetSemantics { contentDescription = spokenDrinkDays },
                        )
                        IconButton(onClick = { showMaxDrinkDays = true }) {
                            Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.change), tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }

            // ── 3. Statistics (day-change time + stats-start date) ────────────────
            item { SettingsSectionHeader(stringResource(R.string.statistics)) }
            item {
                SectionCard {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        // Label and time as ONE node: apart, a reader met the
                        // setting's name and then a bare hour belonging to
                        // nothing. iOS states the same pair in one breath.
                        val spokenDayStart = stringResource(
                            R.string.a11y_caption_value,
                            stringResource(R.string.day_starts_at),
                            stringResource(
                                R.string.day_change_time_value,
                                settings.dayChangeHour,
                                settings.dayChangeMinute,
                            ),
                        )
                        Column(
                            Modifier.weight(1f)
                                .semantics(mergeDescendants = true) { contentDescription = spokenDayStart },
                        ) {
                            // Hidden, not cleared: a parent's contentDescription is
                            // read IN ADDITION to its children, so the row said its
                            // sentence and then the label and time again. Hiding
                            // leaves both Texts findable by `onNodeWithText`.
                            Text(
                                stringResource(R.string.day_starts_at),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.semantics { hideFromAccessibility() },
                            )
                            Text(
                                stringResource(R.string.day_change_time_value, settings.dayChangeHour, settings.dayChangeMinute),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.semantics { hideFromAccessibility() },
                            )
                        }
                        IconButton(onClick = { showTimePicker = true }) { Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.change), tint = MaterialTheme.colorScheme.primary) }
                    }
                    // The rule the setting implies, stated where the setting is,
                    // as on iOS. Without it the hour would stand without the
                    // consequence it has.
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.day_change_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            item {
                SectionCard {
                    Text(
                        stringResource(R.string.stats_from_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Label and date as ONE node, as the day-change row above.
                        // The date is already the long localized style, so the
                        // month reaches a reader as a word rather than as digits.
                        val statsFromLabel = stringResource(R.string.stats_from_label)
                        val spokenStatsFrom = if (settings.statsFromDate.isNotEmpty()) {
                            stringResource(
                                R.string.a11y_caption_value,
                                statsFromLabel,
                                formatStatsDate(settings.statsFromDate),
                            )
                        } else {
                            // With no floor the row shows the label alone, and
                            // says the same: inventing "all history" here would
                            // speak a value the screen does not show.
                            statsFromLabel
                        }
                        Column(
                            Modifier.weight(1f)
                                .semantics(mergeDescendants = true) { contentDescription = spokenStatsFrom },
                        ) {
                            // Hidden for the same reason as the row above.
                            Text(
                                stringResource(R.string.stats_from_label),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.semantics { hideFromAccessibility() },
                            )
                            if (settings.statsFromDate.isNotEmpty()) {
                                Text(
                                    formatStatsDate(settings.statsFromDate),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.semantics { hideFromAccessibility() },
                                )
                            }
                        }
                        IconButton(onClick = { showStatDatePicker = true }) { Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.change), tint = MaterialTheme.colorScheme.primary) }
                    }
                    // Clears the floor, which is the only way back to "count my
                    // whole history". The empty string is a MEANINGFUL stored
                    // value, not an absent one: AppPreferences.toAppSettings maps
                    // a MISSING key to the install date, so a stored "" survives
                    // the next launch instead of falling back to it. iOS writes
                    // the same value from SettingsModel.clearStatsFromDate() and
                    // carries the same label, so both ports read alike.
                    //
                    // Shown only while a floor is set: with none, the button
                    // would offer a state the screen is already in. errorColor(),
                    // matching the Replace choice in the import dialog — the
                    // Material error ROLE for a choice that discards something,
                    // not dangerRedColor(), which this app reserves for the
                    // over-limit reading.
                    if (settings.statsFromDate.isNotEmpty()) {
                        TextButton(
                            onClick = { vm.setStatsFromDate("") },
                            modifier = Modifier.align(Alignment.End),
                        ) {
                            Text(stringResource(R.string.stats_from_clear), color = errorColor())
                        }
                    }
                }
            }

            // ── 4. Backup (JSON import/export) ─────────────────
            item { SettingsSectionHeader(stringResource(R.string.backup_section)) }
            item {
                SectionCard {
                    Text(
                        stringResource(
                            if (includeSettingsInExport) {
                                R.string.backup_desc_with_settings
                            } else {
                                R.string.backup_desc_without_settings
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    // Above the buttons, in reading order: the switch describes the
                    // file the Export button is about to write.
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.backup_include_settings),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        Switch(
                            checked = includeSettingsInExport,
                            onCheckedChange = { includeSettingsInExport = it },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    // Side by side while both words fit, else one below the other:
                    // the Russian words need more than half the width of a 360 dp
                    // display at the default text size already.
                    AdaptiveGrid(columns = 2) {
                        OutlinedButton(onClick = { vm.exportBackup(includeSettingsInExport) }) {
                            Text(stringResource(R.string.backup_export))
                        }
                        OutlinedButton(onClick = { importLauncher.launch("application/json") }) {
                            Text(stringResource(R.string.backup_import))
                        }
                    }
                }
            }

            // ── 5. Security (access lock + screenshots) ──────
            item { SettingsSectionHeader(stringResource(R.string.security)) }
            item {
                SectionCard {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.biometric_lock), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                stringResource(R.string.biometric_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = settings.biometricEnabled,
                            // Toggling the lock — ON or OFF — must be biometrically
                            // authorised. The Switch is a controlled component bound to
                            // settings.biometricEnabled, so when authentication is
                            // cancelled we simply do not persist the change and the
                            // switch snaps back to its previous state on the next
                            // recompose; no manual revert is needed. The new value is
                            // only written via vm.setBiometric on a successful prompt.
                            //
                            // Without a screen lock there is no prompt to cancel: the
                            // switch would just not move, so a message gives the
                            // reason. One already on screen is dismissed first, or
                            // repeated taps would queue the same message.
                            onCheckedChange = { desired ->
                                onAuthenticate { result ->
                                    when (result) {
                                        AppLock.ToggleResult.AUTHORISED -> vm.setBiometric(desired)

                                        AppLock.ToggleResult.DECLINED -> Unit

                                        AppLock.ToggleResult.UNAVAILABLE -> messageScope.launch {
                                            snackbarHost.currentSnackbarData?.dismiss()
                                            snackbarHost.showSnackbar(
                                                message = lockNeedsScreenLock,
                                                duration = SnackbarDuration.Long,
                                            )
                                        }
                                    }
                                }
                            },
                        )
                    }
                }
            }
            item {
                SectionCard {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.allow_screenshots), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                stringResource(R.string.allow_screenshots_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = settings.allowScreenshots,
                            onCheckedChange = { vm.setAllowScreenshots(it) },
                        )
                    }
                }
            }
            // ── 6. Appearance (theme + language) ──────
            item { SettingsSectionHeader(stringResource(R.string.appearance)) }
            item {
                SectionCard {
                    Text(stringResource(R.string.theme_mode), style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThemeMode.entries.forEach { mode ->
                            val labelRes = when (mode) {
                                ThemeMode.SYSTEM -> R.string.theme_system
                                ThemeMode.DAY -> R.string.theme_day
                                ThemeMode.NIGHT -> R.string.theme_night
                            }
                            FilterChip(
                                selected = settings.themeMode == mode,
                                onClick = { vm.setThemeMode(mode) },
                                label = { Text(stringResource(labelRes)) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
            item {
                SectionCard {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.alt_status_symbols), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                stringResource(R.string.alt_status_symbols_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = settings.alternativeStatusSymbols,
                            onCheckedChange = { vm.setAlternativeStatusSymbols(it) },
                        )
                    }
                }
            }
            item {
                SectionCard {
                    Text(stringResource(R.string.language), style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    LanguageDropdown(
                        selected = settings.language,
                        onSelect = { code ->
                            // "(System)" hands the choice back to the platform; see
                            // AppLanguage. Resolved out here, so that the callback
                            // holds a locale list and not the Activity.
                            val applied = if (code.isEmpty()) {
                                PotillusApp.systemAppLocales(context)
                            } else {
                                androidx.core.os.LocaleListCompat.forLanguageTags(code)
                            }
                            // The locale follows only once the tag is stored; see
                            // SettingsViewModel.setLanguage.
                            vm.setLanguage(code) {
                                androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(applied)
                            }
                        },
                    )
                }
            }
        }
    }

    // ── Dialogs ───────────────────────────────────────────────────────────────

    // What an import did, or why it or an export failed. The state lives in the
    // ViewModel, so the message outlasts a rotation and the change of language that
    // a restored backup can bring.
    state.exportStatus?.let { status ->
        MessageDialog(
            title = stringResource(
                when (status) {
                    is ExportStatus.Done -> R.string.import_finished
                    is ExportStatus.Err -> R.string.something_went_wrong
                },
            ),
            message = status.message,
            onDismiss = { vm.clearExportStatus() },
        )
    }
    if (showTimePicker) {
        TimePickerDialog(
            title = stringResource(R.string.day_change_time),
            initialHour = settings.dayChangeHour,
            initialMinute = settings.dayChangeMinute,
            onConfirm = { h, m ->
                vm.setDayChangeTime(h, m)
                showTimePicker = false
            },
            onDismiss = { showTimePicker = false },
        )
    }
    if (showDailyLimit) {
        GramsInputDialog(
            title = stringResource(R.string.daily_limit_grams),
            initial = settings.dailyLimitGrams,
            onConfirm = { v ->
                vm.setDailyLimit(v)
                showDailyLimit = false
            },
            onDismiss = { showDailyLimit = false },
        )
    }
    if (showWeeklyLimit) {
        GramsInputDialog(
            title = stringResource(R.string.weekly_limit_grams),
            initial = settings.weeklyLimitGrams,
            maxValue = 3500.0,
            onConfirm = { v ->
                vm.setWeeklyLimit(v)
                showWeeklyLimit = false
            },
            onDismiss = { showWeeklyLimit = false },
        )
    }
    if (showMaxDrinkDays) {
        // Integer picker 1–7 reuses the existing GramsInputDialog re-purposed as an int input.
        // The value is stored as an integer but GramsInputDialog takes/returns Double –
        // we round to Int on confirm.
        GramsInputDialog(
            title = stringResource(R.string.drink_days_setting),
            initial = settings.maxDrinkDaysPerWeek.toDouble(),
            suffix = "",
            maxValue = 7.0,
            onConfirm = { v ->
                vm.setMaxDrinkDaysPerWeek(v.toInt())
                showMaxDrinkDays = false
            },
            onDismiss = { showMaxDrinkDays = false },
        )
    }
    if (showWeightInput) {
        GramsInputDialog(
            title = stringResource(R.string.body_weight),
            // 0 is the sentinel for "not set" and no weight; the field opens empty.
            initial = settings.weightKg.takeIf { it > 0 },
            suffix = "kg",
            allowDecimal = false,
            onConfirm = { v ->
                vm.setWeightKg(v)
                showWeightInput = false
            },
            onDismiss = { showWeightInput = false },
        )
    }
    if (showStatDatePicker) {
        StatsFromDatePickerDialog(
            initialDateStr = settings.statsFromDate,
            onConfirm = { date ->
                vm.setStatsFromDate(date)
                showStatDatePicker = false
            },
            onDismiss = { showStatDatePicker = false },
        )
    }

    if (showImportMode && pendingImportUri != null) {
        AlertDialog(
            onDismissRequest = {
                showImportMode = false
                pendingImportUri = null
            },
            title = { Text(stringResource(R.string.backup_import)) },
            // States what Replace deletes before the choice is made: the action runs
            // on the first tap and cannot be undone. iOS shows the same text.
            text = { Text(stringResource(R.string.import_mode_desc)) },
            confirmButton = {
                // Primary action: safe merge (non-destructive)
                TextButton(onClick = {
                    // No `!!`: the dialog is only composed while pendingImportUri
                    // is non-null (see the enclosing `if`), but state can change
                    // between recompositions — `?.let` makes the click a no-op
                    // instead of a crash in that window.
                    pendingImportUri?.let { vm.importBackup(it, ImportMode.MERGE) }
                    showImportMode = false
                    pendingImportUri = null
                }) { Text(stringResource(R.string.import_merge)) }
            },
            dismissButton = {
                // Two buttons without a Row around them: the dialog lays its buttons
                // out in a FlowRow and moves the ones that do not fit to the next
                // line, but it can do so only with buttons it receives one by one.
                // It fills the line from the end, so the one named first here,
                // Replace, stands next to Merge and Cancel comes before it.
                //
                // Destructive action: highlighted in red
                TextButton(onClick = {
                    // Same `?.let` guard as the merge button above.
                    pendingImportUri?.let { vm.importBackup(it, ImportMode.REPLACE) }
                    showImportMode = false
                    pendingImportUri = null
                }) { Text(stringResource(R.string.import_replace), color = errorColor()) }
                TextButton(onClick = {
                    showImportMode = false
                    pendingImportUri = null
                }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

/**
 * Formats an ISO-8601 "YYYY-MM-DD" [dateStr] as the locale's LONG date
 * ("28. Juni 2026" / "June 28, 2026"). Falls back to the raw string if
 * parsing fails.
 */
@Composable
private fun formatStatsDate(dateStr: String): String {
    // Per-app locale (not Locale.getDefault()) so the date matches the UI.
    val locale = LocalContext.current.formattingLocale()
    return try {
        val ld = LocalDate.parse(dateStr, DateTimeFormatter.ofPattern("yyyy-MM-dd"))
        // ofLocalizedDate(LONG), not ofPattern("d. MMMM yyyy"): a hardcoded
        // pattern with a locale localizes only the month NAME — the field
        // ORDER and the ". " punctuation would stay German for every
        // language ("28. June 2026" instead of "June 28, 2026"). The
        // localized style takes order, separators AND names from CLDR, as
        // PdfReportBuilder does for its date lines.
        ld.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale))
    } catch (e: Exception) {
        dateStr
    }
}

/**
 * Date picker for the "statistics from" date, constrained to today or earlier.
 *
 * @param initialDateStr Pre-selected date ("YYYY-MM-DD").
 * @param onConfirm      Invoked with the chosen ISO date string.
 * @param onDismiss      Invoked when the dialog is dismissed without a choice.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StatsFromDatePickerDialog(
    initialDateStr: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val initialMillis = remember(initialDateStr) {
        try {
            LocalDate.parse(initialDateStr, DateTimeFormatter.ofPattern("yyyy-MM-dd"))
                .atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        } catch (e: Exception) {
            System.currentTimeMillis()
        }
    }
    // Prevent selecting a future date: the "Statistics From" date must be today
    // or earlier. SelectableDates is a Material 3 API for constraining the
    // calendar.
    //
    // WHY LocalDate.now(DayResolver.clock()) and not LocalDate.now(ZoneOffset.UTC)?
    //   The DatePicker addresses its day CELLS by UTC-midnight epoch millis, but
    //   the day the user perceives as "today" is their LOCAL calendar day. With the
    //   UTC day as the bound, the local today would NOT be selectable east of UTC
    //   (e.g. UTC+9) for up to nine hours after local midnight, and west of UTC the
    //   local TOMORROW would be selectable for the mirror-image window. Deriving
    //   the bound from the local calendar day — read through DayResolver.clock() so
    //   screenshot runs pin it like every other date-relative surface — and
    //   converting THAT day to the picker's UTC-midnight representation makes the
    //   last selectable cell exactly the user's today on every timezone.
    //   ExportDateRangeDialog derives its bound the same way, via the logical today
    //   string.
    val today = remember {
        java.time.LocalDate.now(DayResolver.clock())
            .atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    }
    val pickerState = rememberDatePickerState(
        initialSelectedDateMillis = initialMillis,
        selectableDates = object : androidx.compose.material3.SelectableDates {
            /** Allows only days up to and including today (no future dates). */
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= today
        },
    )

    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                pickerState.selectedDateMillis?.let { ms ->
                    val date = Instant.ofEpochMilli(ms)
                        .atZone(ZoneOffset.UTC)
                        .toLocalDate()
                        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))
                    onConfirm(date)
                }
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    ) {
        // Scrolls for the same reason as the dialogs in Dialogs.kt: the calendar is
        // taller than a phone in landscape.
        DatePicker(state = pickerState, modifier = Modifier.verticalScroll(rememberScrollState()))
    }
}

/** Renders a small primary-coloured section title in the settings list. @param title Section label. */
@Composable
private fun SettingsSectionHeader(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        // heading(): without it TalkBack read a bare line of text and then the
        // LazyColumn's own count ("Personal data, in list, 16 items"), which says
        // nothing about structure. Marked as a heading it announces "heading" and
        // becomes a stop for heading-by-heading navigation, as on iOS.
        modifier = Modifier.padding(vertical = 4.dp).semantics { heading() },
    )
}

/**
 * Numeric input dialog used for gram-based limits and body weight.
 *
 * Confirmation is disabled until the parsed value lies in [[minValue], [maxValue]].
 *
 * @param title        Dialog title.
 * @param initial      Pre-filled value, or `null` for an empty field.
 * @param suffix       Unit suffix shown after the field (default "g").
 * @param allowDecimal Whether one decimal place is permitted.
 * @param minValue     Inclusive lower bound for a valid value.
 * @param maxValue     Inclusive upper bound for a valid value.
 * @param onConfirm    Invoked with the validated value.
 * @param onDismiss    Invoked when the dialog is cancelled.
 */
@Composable
private fun GramsInputDialog(
    title: String,
    initial: Double?,
    suffix: String = "g",
    allowDecimal: Boolean = false,
    minValue: Double = 1.0,
    maxValue: Double = 500.0,
    onConfirm: (Double) -> Unit,
    onDismiss: () -> Unit,
) {
    // rememberSaveable so a half-typed value survives a configuration
    // change while the dialog is open (the dialog's visibility flag is also saved).
    //
    // The initial text is formatted with Locale.ROOT (a '.' decimal separator) ON
    // PURPOSE — NOT the per-app locale. The field is parsed back with
    // text.toDoubleOrNull(), which only accepts '.'; formatting the initial value
    // with a comma-decimal locale (e.g. de-DE) would yield "19,6", which
    // toDoubleOrNull() rejects, opening the dialog already in an error state with
    // Save disabled. ROOT keeps the value round-trip-safe (see l10n/NumberFormat.kt
    // for the read-only-display counterpart that DOES follow the per-app locale).
    var text by rememberSaveable {
        mutableStateOf(
            when {
                initial == null -> ""
                allowDecimal -> String.format(java.util.Locale.ROOT, "%.1f", initial)
                else -> initial.toInt().toString()
            },
        )
    }
    val parsed = text.toDoubleOrNull()
    val inRange = parsed != null && parsed in minValue..maxValue
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = {
                    text = if (allowDecimal) {
                        it.filter { c -> c.isDigit() || c == '.' || c == ',' }.replace(',', '.')
                    } else {
                        it.filter { c -> c.isDigit() }
                    }
                },
                suffix = { Text(suffix) },
                isError = text.isNotEmpty() && !inRange,
                keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(
                onClick = { parsed?.let { onConfirm(it) } },
                enabled = inRange,
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * Language selector backed by [SupportedLocales.ALL] (single source of truth).
 *
 * @param selected Currently selected BCP-47 tag.
 * @param onSelect Invoked with the chosen BCP-47 tag.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LanguageDropdown(selected: String, onSelect: (String) -> Unit) {
    // Language list is sourced from SupportedLocales.ALL (de.godisch.potillus.l10n).
    // To add a language: follow the four-step guide in SupportedLocales.kt.
    // Do NOT add entries here directly — the list is the single source of truth. The
    // empty tag means "follow the system language" — the app default. It is offered
    // as the first entry, "(System)", so a user can return to it after choosing a
    // fixed language. The remaining entries come from SupportedLocales.ALL.
    //
    // Its label is resolved against the SYSTEM locale, not the per-app one, for
    // the reason the other entries are autonyms: whoever needs the way back has
    // set the app to a language they cannot read, and a label in that same
    // language does not offer one. LocalContext carries the per-app locale (see
    // LocaleSupport.kt), so the string is fetched from a context re-localized to
    // the system list — LocaleManagerCompat.getSystemLocales reports it while
    // ignoring the app override, which AppCompatDelegate.getApplicationLocales
    // would return instead.
    val context = LocalContext.current
    val systemLabel = remember(context) {
        context.localizedContextFor(LocaleManagerCompat.getSystemLocales(context))
            .getString(R.string.language_system)
    }
    val languages = listOf("" to systemLabel) + SupportedLocales.ALL.map { it.tag to it.autonym }
    val currentLabel = languages.find { it.first == selected }?.second ?: systemLabel
    var expanded by remember { mutableStateOf(false) }

    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = currentLabel,
            onValueChange = {},
            readOnly = true,
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            languages.forEach { (code, label) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = {
                        onSelect(code)
                        expanded = false
                    },
                    // The check mark below is decorative; the SELECTED state is what
                    // TalkBack needs, and it reads it from this property — iOS's
                    // Picker announces its selection natively.
                    modifier = Modifier.semantics { this.selected = code == selected },
                    trailingIcon = if (code == selected) {
                        (
                            {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            )
                    } else {
                        null
                    },
                )
            }
        }
    }
}
