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

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.godisch.potillus.R
import de.godisch.potillus.domain.DayResolver
import de.godisch.potillus.domain.EntryDayOrigin
import de.godisch.potillus.domain.EntryEdit
import de.godisch.potillus.domain.Trend
import de.godisch.potillus.domain.model.*
import de.godisch.potillus.l10n.fmt0
import de.godisch.potillus.l10n.fmt1
import de.godisch.potillus.l10n.fmtCount
import de.godisch.potillus.l10n.formattingLocale
import de.godisch.potillus.ui.component.*
import de.godisch.potillus.ui.theme.dangerTextColor
import de.godisch.potillus.ui.theme.successColor

/**
 * Today tab: the current logical day's entries, running gram total / limit
 * progress and estimated BAC, with quick add/edit/delete actions.
 *
 * @param vm             The [TodayViewModel]; defaults to the Activity-scoped instance.
 * @param onOpenSettings Invoked when the top-bar gear icon is tapped.
 * @param onOpenHelp     Invoked when the overflow-menu Help item is tapped.
 * @param onOpenAbout    Invoked when the overflow-menu About item is tapped.
 * @param onLockApp      Locks the app immediately (overflow-menu "Lock app").
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TodayScreen(
    vm: TodayViewModel = viewModel(),
    onOpenSettings: () -> Unit = {},
    onOpenHelp: () -> Unit = {},
    onOpenAbout: () -> Unit = {},
    /** Locks the app immediately (overflow-menu "Lock app"). */
    onLockApp: () -> Unit = {},
) {
    val state by vm.uiState.collectAsStateWithLifecycle()
    val drinks by vm.drinks.collectAsStateWithLifecycle()
    val lastUsedDrink by vm.lastUsedDrink.collectAsStateWithLifecycle()

    // Per-app locale for number formatting (grams, BAC, limits), so the decimal
    // separator matches the in-app language rather than the system locale — see
    // l10n/NumberFormat.kt.
    val locale = LocalContext.current.formattingLocale()

    // these stay plain `remember` on purpose. `showAdd` is coupled to
    // `preSelectedDrink` (a domain DrinkDefinition, intentionally NOT Parcelable),
    // so saving `showAdd` alone would reopen the add dialog after a configuration
    // change with a lost pre-selection. Keeping all four un-saved means they reset
    // together — the dialog simply closes on recreation, with no inconsistent state.
    var showAdd by remember { mutableStateOf(false) }
    var preSelectedDrink by remember { mutableStateOf<DrinkDefinition?>(null) }
    var editEntry by remember { mutableStateOf<ConsumptionEntry?>(null) }
    var deleteEntry by remember { mutableStateOf<ConsumptionEntry?>(null) }
    // A failed save, edit or delete is reported here rather than ending the app.
    val snackbarHost = remember { SnackbarHostState() }
    WriteFailureSnackbars(vm.writeFailures, snackbarHost)

    // Capacity snapshot for traffic-light indicators in AddEditEntryDialog
    val capacity = DrinkCapacity(
        todayGrams = state.totalGrams,
        dailyLimitGrams = state.limitInfo.limitGrams,
        weeklyTotalGrams = state.weeklyTotalGrams,
        weeklyLimitGrams = state.limitInfo.weeklyLimitGrams,
        drinkDaysThisWeek = state.drinkDaysThisWeek,
        maxDrinkDaysPerWeek = state.limitInfo.maxDrinkDaysPerWeek,
    )

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbarHost) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.today)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    titleContentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                actions = {
                    AppOverflowMenu(
                        onOpenSettings = onOpenSettings,
                        onOpenHelp = onOpenHelp,
                        onOpenAbout = onOpenAbout,
                        onLockApp = onLockApp,
                        tint = MaterialTheme.colorScheme.onPrimary,
                    )
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    preSelectedDrink = lastUsedDrink
                    showAdd = true
                },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                Icon(Icons.Default.Add, contentDescription = stringResource(R.string.add_entry))
            }
        },
    ) { paddingValues ->
        LazyColumn(
            // Room to scroll the last row clear of the floating button; see
            // FabListBottomPadding for why Scaffold's own padding is not enough.
            contentPadding = PaddingValues(
                start = 16.dp,
                top = 16.dp,
                end = 16.dp,
                bottom = FabListBottomPadding,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize().padding(paddingValues),
        ) {
            // ── Daily summary card ────────────────────────────────────────────
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        // WHAT THE LEFT HALF OF THE CARD SHOWS.
                        //   Someone who has set out to abstain is served better by
                        //   the length of the run than by a gram total that reads
                        //   0.0 every day. So while an abstinence streak is running,
                        //   the left caption and headline switch to it; the moment a
                        //   drink is logged the streak is 0 and the gram total is
                        //   back, until a full dry day has been completed again.
                        //
                        //   `currentAbstinence > 0` is the only condition needed:
                        //   DayResolver.computeCurrentAbstinence returns 0 as soon as
                        //   today holds alcohol, so a positive value already implies
                        //   today stands at 0.0 g. Testing the grams here as well
                        //   would add a second, redundant source for one decision.
                        val showAbstinence = state.currentAbstinence > 0
                        // TWO BLOCKS, each a caption over its figure: today on the
                        // left, "Ø <month>" (the current month's per-day average)
                        // on the right.
                        //
                        // LAYOUT HARDENING: a FlowRow, so the right block moves
                        // below the left one when the two do not fit side by side.
                        // That is the case at large text and on a small display,
                        // and there a Row would have to take the missing width
                        // from one of them: "12 days" would become "12 d…", and in
                        // Greek, whose unit is long (el "γρ./ημέρα"), the gram
                        // total would be cut. Caption and figure sit in ONE block,
                        // because a break between two rows of captions and figures
                        // would separate what belongs together.
                        //
                        // TALKBACK: both captions are silent HERE and are spoken
                        // with their figures below them. The pairing is what
                        // carries the meaning; a reader met four nodes, of which
                        // "Ø August" and a bare "19,7" then "g" say nothing on
                        // their own. Empty semantics rather than a repeated
                        // sentence, so nothing is announced twice.
                        val spokenTotal = if (showAbstinence) {
                            stringResource(
                                R.string.a11y_caption_value,
                                stringResource(R.string.current_streak),
                                pluralStringResource(R.plurals.days, state.currentAbstinence, state.currentAbstinence.fmtCount(locale)),
                            )
                        } else {
                            stringResource(
                                R.string.a11y_caption_grams,
                                stringResource(R.string.total_today),
                                state.totalGrams.fmt1(locale),
                            )
                        }
                        // Without a day that counts there is no average: the figure
                        // is a dash, and the sentence says so in words.
                        val spokenAverage = if (state.monthHasCountedDays) {
                            stringResource(
                                R.string.a11y_average_per_day,
                                state.currentMonthLabel,
                                state.monthlyAvgPerDay.fmt1(locale),
                            )
                        } else {
                            stringResource(
                                R.string.a11y_caption_value,
                                stringResource(R.string.avg_of_month, state.currentMonthLabel),
                                stringResource(R.string.no_data),
                            )
                        }
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            // The padding is the smallest gap between the two blocks.
                            Column(Modifier.padding(end = 8.dp)) {
                                Text(
                                    stringResource(
                                        if (showAbstinence) R.string.current_streak else R.string.total_today,
                                    ),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.semantics { hideFromAccessibility() },
                                )
                                Spacer(Modifier.height(4.dp))
                                Row(
                                    verticalAlignment = Alignment.Bottom,
                                    modifier = Modifier
                                        .semantics(mergeDescendants = true) { contentDescription = spokenTotal },
                                ) {
                                    if (showAbstinence) {
                                        // Count and noun in ONE headline string, not a
                                        // figure with a small unit beside it like the
                                        // grams: the plural form depends on the count in
                                        // most of the shipped languages (pl has four, ru
                                        // three, ja none), so the two cannot be separated
                                        // without inflecting the noun by hand. The
                                        // catalogue does it correctly for every locale.
                                        Text(
                                            pluralStringResource(
                                                R.plurals.days,
                                                state.currentAbstinence,
                                                state.currentAbstinence.fmtCount(locale),
                                            ),
                                            style = MaterialTheme.typography.headlineLarge,
                                            color = successColor(),
                                            modifier = Modifier.semantics { hideFromAccessibility() },
                                        )
                                    } else {
                                        Text(
                                            state.totalGrams.fmt1(locale),
                                            style = MaterialTheme.typography.headlineLarge,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            softWrap = false,
                                            maxLines = 1,
                                            modifier = Modifier.semantics { hideFromAccessibility() },
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            "g",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(bottom = 4.dp)
                                                .semantics { hideFromAccessibility() },
                                        )
                                    }
                                }
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    stringResource(R.string.avg_of_month, state.currentMonthLabel),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.semantics { hideFromAccessibility() },
                                )
                                Spacer(Modifier.height(4.dp))
                                // The trend arrow inside is silent as a consequence:
                                // it repeats the direction of a figure the sentence has
                                // just given, and iOS leaves it unspoken too.
                                Row(
                                    verticalAlignment = Alignment.Bottom,
                                    modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = spokenAverage },
                                ) {
                                    Text(
                                        if (state.monthHasCountedDays) state.monthlyAvgPerDay.fmt1(locale) else "–",
                                        style = MaterialTheme.typography.headlineLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.semantics { hideFromAccessibility() },
                                    )
                                    if (state.monthHasCountedDays) {
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            stringResource(R.string.grams_per_day),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(bottom = 4.dp)
                                                .semantics { hideFromAccessibility() },
                                        )
                                    }
                                    // Trend vs. the average from the statistics start to
                                    // the end of last month: ↓ green = fewer grams/day,
                                    // ↑ red = more. Nothing when equal (at 0.1 g) or when
                                    // there is nothing to compare (Trend.FLAT). Same
                                    // convention as the Statistics screen's month trend.
                                    if (state.monthTrend != Trend.FLAT) {
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            if (state.monthTrend == Trend.DOWN) "↓" else "↑",
                                            // Same text style as the "g/day" label beside it
                                            // (bodyMedium) so the arrow shares its baseline and
                                            // size; only the weight differs. Using a larger style
                                            // here (e.g. titleMedium) misaligns the glyph because
                                            // Alignment.Bottom aligns bounding boxes, not baselines.
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = if (state.monthTrend == Trend.DOWN) {
                                                successColor()
                                            } else {
                                                dangerTextColor()
                                            },
                                            modifier = Modifier.padding(bottom = 4.dp)
                                                .semantics { hideFromAccessibility() },
                                        )
                                    }
                                }
                            }
                        }
                        // A little extra breathing room (~half a line) between the
                        // headline figures and the limit bars below.
                        Spacer(Modifier.height(16.dp))
                        // Three progress bars, one per active limit:
                        //   1. Daily gram limit   – today's grams vs. daily limit.
                        //   2. Weekly gram limit  – this week's grams vs. weekly limit.
                        //   3. Drink days         – distinct drink days vs. max per week.
                        LimitBar(
                            totalGrams = state.totalGrams,
                            limitGrams = state.limitInfo.limitGrams,
                            caption = stringResource(
                                R.string.limit_caption_day,
                                state.limitInfo.limitGrams.fmt0(locale),
                            ),
                            // The visible caption is "20 g/day", which a reader
                            // meets as letters and a slash; spoken it is the plain
                            // word for the window the limit covers.
                            spokenCaption = stringResource(R.string.today),
                        )
                        Spacer(Modifier.height(10.dp))
                        LimitBar(
                            totalGrams = state.weeklyTotalGrams,
                            limitGrams = state.limitInfo.weeklyLimitGrams,
                            caption = stringResource(
                                R.string.limit_caption_week,
                                state.limitInfo.weeklyLimitGrams.fmt0(locale),
                            ),
                            leftSuffix = if (state.weeklyRangeLabel.isNotEmpty()) "(${state.weeklyRangeLabel})" else "",
                            // The date range stays visible and unspoken: read out on
                            // every pass it buries the two figures the row is for,
                            // and the calendar states the same window navigably.
                            spokenCaption = stringResource(R.string.week),
                        )
                        // Drink-days bar: distinct drink days this week vs. the max.
                        Spacer(Modifier.height(10.dp))
                        DrinkDaysBar(
                            drinkDays = state.drinkDaysThisWeek,
                            maxDrinkDays = state.limitInfo.maxDrinkDaysPerWeek,
                            weekLabel = state.weeklyRangeLabel,
                        )
                        // BAC estimate (Widmark formula) – only shown when weight is configured
                        state.bacPermille?.let { bac ->
                            Spacer(Modifier.height(10.dp))
                            HorizontalDivider(color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.2f))
                            Spacer(Modifier.height(8.dp))
                            val spokenBac = stringResource(
                                R.string.a11y_caption_permille,
                                stringResource(R.string.bac_estimate),
                                bac.fmt1(locale),
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                // Caption and figure as one sentence: the per-mille
                                // sign is spelled out letter by letter by TalkBack
                                // ("p e r m i l"), so the pair states the word.
                                Column(
                                    Modifier.weight(1f)
                                        .semantics(mergeDescendants = true) { contentDescription = spokenBac },
                                ) {
                                    Text(
                                        stringResource(R.string.bac_estimate),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.semantics { hideFromAccessibility() },
                                    )
                                    Text(
                                        "${bac.fmt1(locale)} ‰",
                                        modifier = Modifier.semantics { hideFromAccessibility() },
                                        style = MaterialTheme.typography.titleLarge,
                                        // One colour for every level. A green or amber
                                        // figure would read as "fit to drive", which
                                        // the estimate cannot tell, and the legal limit
                                        // differs between countries.
                                        color = dangerTextColor(),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // ── Favourites quick bar ──────────────────────────────────────────
            if (state.favorites.isNotEmpty()) {
                item {
                    FavoriteQuickBar(
                        favorites = state.favorites,
                        onSelect = { drink ->
                            preSelectedDrink = drink
                            showAdd = true
                        },
                    )
                }
            }

            item {
                Text(
                    stringResource(R.string.entries_today),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            if (state.entries.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.no_entries_today),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                    )
                }
            } else {
                // Stable Room id as key — same rationale as the calendar's entry
                // list: deletions remove one keyed row instead of rebinding all.
                items(state.entries, key = { it.id }) { entry ->
                    EntryListItem(
                        entry = entry,
                        onEdit = { editEntry = entry },
                        onDelete = { deleteEntry = entry },
                    )
                }
            }
        }
    }

    if (showAdd) {
        AddEditEntryDialog(
            entry = null,
            drinks = drinks,
            preSelectedDrink = preSelectedDrink,
            capacity = capacity,
            useStatusSymbols = state.settings.alternativeStatusSymbols,
            logicalDay = DayResolver.today(state.settings.dayChangeHour, state.settings.dayChangeMinute),
            origin = EntryDayOrigin.NOW,
            dayChangeHour = state.settings.dayChangeHour,
            dayChangeMinute = state.settings.dayChangeMinute,
            onSave = { drink, vol, ts, _, note ->
                vm.addEntry(drink, vol, ts, note)
                showAdd = false
                preSelectedDrink = null
            },
            onDismiss = {
                showAdd = false
                preSelectedDrink = null
            },
        )
    }
    editEntry?.let { entry ->
        // No `capacity`, as in the calendar's edit dialog: today's figures already
        // contain this entry, and the dot would count it a second time.
        AddEditEntryDialog(
            entry = entry,
            drinks = drinks,
            logicalDay = entry.logicalDate,
            origin = EntryDayOrigin.EDIT,
            dayChangeHour = state.settings.dayChangeHour,
            dayChangeMinute = state.settings.dayChangeMinute,
            onSave = { drink, vol, ts, offset, note ->
                // The frame comes from the dialog, which knows whether the user
                // moved the date: a corrected time keeps the frame the reading
                // was taken in, a new date is read in this one. EntryEdit keeps
                // the recorded snapshot and timestamp where the user changed
                // neither drink nor reading.
                vm.updateEntry(EntryEdit.apply(entry, drink, vol, ts, offset, note))
                editEntry = null
            },
            onDismiss = { editEntry = null },
        )
    }
    deleteEntry?.let { entry ->
        AlertDialog(
            onDismissRequest = { deleteEntry = null },
            title = { Text(stringResource(R.string.delete)) },
            text = { Text(stringResource(R.string.delete_confirm, entry.drinkName)) },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteEntry(entry)
                    deleteEntry = null
                }) {
                    Text(stringResource(R.string.delete), color = dangerTextColor())
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteEntry = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}
