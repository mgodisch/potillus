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
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.app.ShareCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.godisch.potillus.R
import de.godisch.potillus.domain.ChartBucket
import de.godisch.potillus.domain.DayResolver
import de.godisch.potillus.domain.StatsPeriod
import de.godisch.potillus.domain.Trend
import de.godisch.potillus.domain.model.*
import de.godisch.potillus.l10n.fmt0
import de.godisch.potillus.l10n.fmt1
import de.godisch.potillus.l10n.fmtCount
import de.godisch.potillus.l10n.fmtTwoPlaces
import de.godisch.potillus.l10n.formattingLocale
import de.godisch.potillus.ui.component.*
import de.godisch.potillus.ui.theme.dangerTextColor
import de.godisch.potillus.ui.theme.successColor
import de.godisch.potillus.util.WebViewPdfPrinter
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle

/**
 * Statistics tab: KPIs (totals, averages, binge/over-limit days, trends) and
 * charts for the selected [StatsPeriod].
 *
 * @param vm             The [StatsViewModel]; defaults to the Activity-scoped instance.
 * @param onOpenSettings Invoked when the top-bar gear icon is tapped.
 * @param onOpenHelp     Invoked when the overflow-menu Help item is tapped.
 * @param onOpenAbout    Invoked when the overflow-menu About item is tapped.
 * @param onLockApp      Locks the app immediately (overflow-menu "Lock app").
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsScreen(
    vm: StatsViewModel = viewModel(),
    onOpenSettings: () -> Unit = {},
    onOpenHelp: () -> Unit = {},
    onOpenAbout: () -> Unit = {},
    /** Locks the app immediately (overflow-menu "Lock app"). */
    onLockApp: () -> Unit = {},
) {
    val state by vm.uiState.collectAsStateWithLifecycle()
    val exportStatus by vm.exportStatus.collectAsStateWithLifecycle()
    val shareTarget by vm.shareTarget.collectAsStateWithLifecycle()
    val printRequest by vm.printRequest.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Per-app locale for chart axis labels (weekday / month names). Derived from
    // the context so it follows the in-app language, not Locale.getDefault().
    val locale = context.formattingLocale()

    // ENTERING THE SCREEN RETURNS TO THE CURRENT PERIOD, a rotation does not.
    //
    // The offset lives in the ViewModel, which outlives both: it is created in
    // AppNav and survives a configuration change as well as a trip to another
    // screen. So the reset cannot hang off the model's lifetime and needs
    // something that tells the two apart — this marker does. rememberSaveable is
    // restored from the saved state after a rotation (marker present: the same
    // screen, keep the user's place) and starts out false when the composable was
    // discarded and rebuilt, which is what a return from another screen looks like
    // (marker absent: start at today).
    //
    // iOS needs no marker: `onAppear` fires on a tab change and not on a rotation,
    // which does not rebuild the view there.
    var visited by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!visited) {
            vm.resetToCurrentPeriod()
            visited = true
        }
    }

    // Export date-range dialogs (CSV/PDF export lives on the Statistics screen).
    // rememberSaveable so an open dialog survives a configuration change
    // (rotation, theme/language switch). The dialogs read their initial range from
    // `state` (the ViewModel), so no extra state needs saving.
    var showCsvRangeDialog by rememberSaveable { mutableStateOf(false) }
    var showPdfRangeDialog by rememberSaveable { mutableStateOf(false) }

    // An export that produces no file (e.g. no entries in the chosen range) is
    // reported via [exportStatus]. The ERROR stays on screen until the user closes
    // it. The SUCCESS case is deliberately NOT surfaced here: a successful CSV
    // export opens the share sheet and a PDF export opens the system print dialog,
    // so the outcome is already obvious; we only consume the status to clear it.
    LaunchedEffect(exportStatus) {
        if (exportStatus is ExportStatus.Done) vm.clearExportStatus()
    }
    (exportStatus as? ExportStatus.Err)?.let { failure ->
        MessageDialog(
            title = stringResource(R.string.something_went_wrong),
            message = failure.message,
            onDismiss = { vm.clearExportStatus() },
        )
    }

    // Open the share sheet once after a successful CSV export, then clear the
    // target so it does not reappear on recomposition. Only CSV flows through
    // [shareTarget]; the PDF report is handled by the system print dialog (see the
    // printRequest effect below), so no PDF branch is needed here.
    LaunchedEffect(shareTarget) {
        val target = shareTarget ?: return@LaunchedEffect
        val intent = ShareCompat.IntentBuilder(context)
            .setType(target.mimeType)
            .addStream(target.uri)
            .setChooserTitle(target.fileName)
            .createChooserIntent()
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(intent)
        vm.clearShareTarget()
    }

    // Open the system print dialog once a PDF report has been rendered, then clear
    // the request. The user chooses "Save as PDF" (or a printer) and the file's
    // destination there — the print framework owns saving/sharing for PDFs. A device
    // that cannot open the dialog reports back, and the failure appears in the message
    // dialog above.
    LaunchedEffect(printRequest) {
        val req = printRequest ?: return@LaunchedEffect
        WebViewPdfPrinter.print(context, req.html, req.jobName, onFailure = vm::printFailed)
        vm.clearPrintRequest()
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.statistics)) },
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
    ) { paddingValues ->
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            // NO HORIZONTAL DRAG GESTURE for the period. A gesture with no
            // affordance is one that has to be known before it can be found, and
            // it would sit over content — charts, figures, the export menu — where
            // a sideways wobble during vertical scrolling could move the period
            // without the reader asking for it. The arrows are visible, reachable,
            // and say which way they go.
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
        ) {
            // ── Period selector ───────────────────────────────────────────
            item {
                // Three equal chips, or one below the other when a word needs more
                // than a third of the width (large text, small display).
                AdaptiveGrid(columns = StatsPeriod.entries.size) {
                    StatsPeriod.entries.forEach { p ->
                        val labelRes = when (p) {
                            StatsPeriod.WEEK -> R.string.week
                            StatsPeriod.MONTH -> R.string.month
                            StatsPeriod.YEAR -> R.string.year
                        }
                        FilterChip(
                            selected = state.period == p,
                            onClick = { vm.setPeriod(p) },
                            label = { Text(stringResource(labelRes)) },
                        )
                    }
                }
            }

            // ── Which period, and the arrows that move it ─────────────────
            //
            // OUTSIDE ANY CARD, between the period chips and the first card: the
            // arrows govern every figure and every chart on the screen, and a
            // control that lives in one card reads as belonging to that card. Up
            // here it sits with the chips, which are the other control over the
            // whole screen, and iOS has the same two rows above its sections.
            item {
                // WHICH period is on screen. Without this the offset would be
                // invisible: three steps back, figures for some month, and no
                // way to tell which. The dates are the window's own, so they
                // already carry the statistics floor and — in the current
                // period — end today rather than at the month's end.
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Each arrow points the way it travels: back towards the past
                    // on the left, forward towards today on the right.
                    IconButton(
                        onClick = { vm.shiftPeriod(1) },
                        enabled = state.canGoEarlier,
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_prev_period),
                        )
                    }
                    // The label shows the dash and speaks the word: `contentDescription`
                    // replaces what TalkBack reads without touching what is drawn.
                    // The joining happens HERE because `stringResource` is composable
                    // and reads the resource the way Compose wants it read.
                    val spokenDays = periodSpokenDays(state.periodFrom, state.periodTo, locale)
                    val spokenRange = when (spokenDays.size) {
                        0 -> ""

                        1 -> spokenDays[0]

                        else -> stringResource(
                            R.string.a11y_period_range,
                            spokenDays[0],
                            spokenDays[1],
                        )
                    }
                    Text(
                        periodRangeLabel(state.periodFrom, state.periodTo, locale),
                        style = MaterialTheme.typography.titleSmall,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f)
                            .semantics { contentDescription = spokenRange },
                    )
                    IconButton(
                        onClick = { vm.shiftPeriod(-1) },
                        enabled = state.canGoLater,
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = stringResource(R.string.cd_next_period),
                        )
                    }
                }
            }

            // ── Bar chart ─────────────────────────────────────────────────
            item {
                SectionCard {
                    val labelFn: (ChartBucket) -> String = { b ->
                        val d = LocalDate.parse(b.labelDate, DayResolver.DATE_FORMATTER)
                        when (state.period) {
                            StatsPeriod.WEEK -> d.dayOfWeek.getDisplayName(TextStyle.SHORT, locale)

                            // The day of the month.
                            StatsPeriod.MONTH -> b.labelDate.substring(8)

                            // YEAR uses one bucket per calendar month, so the
                            // month name of the bucket's first day is the bar's
                            // natural label (one label per month).
                            StatsPeriod.YEAR -> d.month.getDisplayName(TextStyle.SHORT, locale)
                        }
                    }
                    val isYear = state.period == StatsPeriod.YEAR
                    // One sentence per bar. Two phrasings, because a bar means two
                    // different things: in WEEK and MONTH it is a DAY and its figure
                    // is that day's total; in YEAR it is a MONTH and the figure is a
                    // mean over its days. A dry day states its nought rather than
                    // falling silent, so a reader does not take it for a gap.
                    // The long date style, as the period line and the calendar use:
                    // an abbreviated month reaches a reader as letters.
                    val spokenDayFmt = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)
                        .withLocale(locale)
                    val spokenBuckets = state.chartBuckets.map { bucket ->
                        val value = bucket.avgPerDay.fmt1(locale)
                        val spokenDate = runCatching {
                            LocalDate.parse(bucket.labelDate, DayResolver.DATE_FORMATTER)
                        }.getOrNull()
                        if (isYear) {
                            val month = spokenDate?.let {
                                "${it.month.getDisplayName(TextStyle.FULL_STANDALONE, locale)} ${it.year}"
                            } ?: labelFn(bucket)
                            stringResource(R.string.a11y_bucket_average, month, value)
                        } else {
                            val day = spokenDate?.format(spokenDayFmt) ?: labelFn(bucket)
                            stringResource(R.string.a11y_caption_grams, day, value)
                        }
                    }
                    AlcoholBarChart(
                        buckets = state.chartBuckets,
                        limitGrams = state.limitInfo.limitGrams,
                        labelFn = labelFn,
                        // No daily-limit line in the YEAR view: its monthly
                        // per-day averages are not compared against a daily limit.
                        showLimitLine = !isYear,
                        // Print the per-day average above every bar on the sparse
                        // axes the user asked for: WEEK (the day's grams) and YEAR
                        // (the month's grams-per-day). The dense ~30-bar MONTH
                        // view stays unlabelled to avoid clutter.
                        showBarValues = state.period == StatsPeriod.WEEK || isYear,
                        spoken = spokenBuckets,
                    )
                }
            }

            // ── Key metrics ───────────────────────────────────────────────
            item {
                SectionCard(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatRow(
                        stringResource(R.string.total_period),
                        "${state.totalGrams.fmt1(locale)} g",
                        spoken = stringResource(
                            R.string.a11y_caption_grams,
                            stringResource(R.string.total_period),
                            state.totalGrams.fmt1(locale),
                        ),
                    )
                    HorizontalDivider()
                    StatRow(
                        stringResource(R.string.avg_per_day),
                        if (state.hasCountedDays) "${state.avgPerDay.fmt1(locale)} g" else "–",
                        spoken = averageSpoken(R.string.avg_per_day, state.avgPerDay.takeIf { state.hasCountedDays }, locale),
                    )
                    HorizontalDivider()
                    StatRow(
                        stringResource(R.string.avg_per_drink_day),
                        if (state.hasDrinkDays) "${state.avgPerDrinkDay.fmt1(locale)} g" else "–",
                        spoken = averageSpoken(R.string.avg_per_drink_day, state.avgPerDrinkDay.takeIf { state.hasDrinkDays }, locale),
                    )
                    HorizontalDivider()
                    StatRow(
                        stringResource(R.string.days_over_daily_limit),
                        state.daysOverDailyLimit.fmtCount(locale),
                        spoken = stringResource(
                            R.string.a11y_caption_value,
                            stringResource(R.string.days_over_daily_limit),
                            state.daysOverDailyLimit.fmtCount(locale),
                        ),
                        // Over-limit statistics share the saturated danger red
                        // used by delete icons and traffic-light bullets, instead
                        // of the softer Material `error` colour, so every "over
                        // limit" cue in the app looks identical.
                        valueColor = if (state.daysOverDailyLimit > 0) dangerTextColor() else successColor(),
                    )
                    HorizontalDivider()
                    StatRow(
                        stringResource(R.string.days_over_weekly_limit),
                        state.daysOverWeeklyLimit.fmtCount(locale),
                        spoken = stringResource(
                            R.string.a11y_caption_value,
                            stringResource(R.string.days_over_weekly_limit),
                            state.daysOverWeeklyLimit.fmtCount(locale),
                        ),
                        valueColor = if (state.daysOverWeeklyLimit > 0) dangerTextColor() else successColor(),
                    )
                    HorizontalDivider()
                    StatRow(
                        stringResource(R.string.days_over_drink_day_limit),
                        state.daysOverDrinkDayLimit.fmtCount(locale),
                        spoken = stringResource(
                            R.string.a11y_caption_value,
                            stringResource(R.string.days_over_drink_day_limit),
                            state.daysOverDrinkDayLimit.fmtCount(locale),
                        ),
                        valueColor = if (state.daysOverDrinkDayLimit > 0) dangerTextColor() else successColor(),
                    )
                    HorizontalDivider()
                    StatRow(
                        stringResource(R.string.abstinent_days),
                        state.abstinentDays.fmtCount(locale),
                        spoken = stringResource(
                            R.string.a11y_caption_value,
                            stringResource(R.string.abstinent_days),
                            state.abstinentDays.fmtCount(locale),
                        ),
                        valueColor = if (state.abstinentDays > 0) successColor() else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            // ── Streaks & trend ───────────────────────────────────────────
            item {
                SectionCard(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionTitle(stringResource(R.string.streak_trend))
                    HorizontalDivider()
                    StatRow(
                        stringResource(R.string.current_streak),
                        pluralStringResource(R.plurals.days, state.currentStreak, state.currentStreak.fmtCount(locale)),
                        spoken = stringResource(
                            R.string.a11y_caption_value,
                            stringResource(R.string.current_streak),
                            pluralStringResource(R.plurals.days, state.currentStreak, state.currentStreak.fmtCount(locale)),
                        ),
                        valueColor = if (state.currentStreak > 0) successColor() else MaterialTheme.colorScheme.onSurface,
                    )
                    HorizontalDivider()
                    StatRow(
                        stringResource(R.string.longest_streak),
                        pluralStringResource(R.plurals.days, state.longestStreak, state.longestStreak.fmtCount(locale)),
                        spoken = stringResource(
                            R.string.a11y_caption_value,
                            stringResource(R.string.longest_streak),
                            pluralStringResource(R.plurals.days, state.longestStreak, state.longestStreak.fmtCount(locale)),
                        ),
                        // Coloured like the current streak above: green for an
                        // achievement, plain at nought, never red.
                        valueColor = if (state.longestStreak > 0) successColor() else MaterialTheme.colorScheme.onSurface,
                    )
                    // Hidden, not zeroed, as on iOS: without a previous period there
                    // is nothing to compare against.
                    if (state.hasBaseline) {
                        HorizontalDivider()
                        // `null` after a dry period: the arrow then stands alone,
                        // because a rise from zero has no percentage.
                        val percent = state.trendPercent?.fmtTwoPlaces(locale)
                        val trendText = when (state.trend) {
                            Trend.UP -> if (percent != null) "+$percent % ↑" else "↑"
                            Trend.DOWN -> if (percent != null) "$percent % ↓" else "↓"
                            Trend.FLAT -> "–"
                        }
                        // Three things the visible value cannot do when read aloud:
                        // "ggü." arrives as spelled-out letters, "%" as a sign, and the
                        // arrow repeats what the number's sign already says. The spoken
                        // form writes the label out, says the word for percent, and
                        // drops the arrow — the same three decisions iOS makes here.
                        // FLAT draws a dash and speaks its nought, because "no change"
                        // is a figure, not an absence. The absence is a period without
                        // a day that counts yet: same dash, and the spoken form says so.
                        val trendSpoken = stringResource(
                            R.string.a11y_caption_value,
                            stringResource(R.string.a11y_trend_vs_prev),
                            when {
                                !state.hasCountedDays -> stringResource(R.string.no_data)
                                state.trend == Trend.FLAT -> stringResource(R.string.a11y_percent, 0.0.fmt0(locale))
                                percent == null -> stringResource(R.string.a11y_trend_from_zero)
                                state.trend == Trend.UP -> stringResource(R.string.a11y_percent, "+$percent")
                                else -> stringResource(R.string.a11y_percent, percent)
                            },
                        )
                        StatRow(
                            stringResource(R.string.trend_vs_prev),
                            trendText,
                            spoken = trendSpoken,
                            valueColor = when (state.trend) {
                                // A rising per-day average is a "bad" signal, shown in
                                // the same saturated danger red as the over-limit stats.
                                Trend.UP -> dangerTextColor()

                                Trend.DOWN -> successColor()

                                Trend.FLAT -> MaterialTheme.colorScheme.onSurface
                            },
                        )
                    }
                }
            }

            // ── Time-of-day (hour) bar chart ──────────────────────────────
            // Placed above the weekday chart and the category donut. Shown only
            // when at least one hour has consumption in the selected period.
            if (state.hourBucketAverages.any { it > 0.0 }) {
                item {
                    SectionCard {
                        SectionTitle(stringResource(R.string.stats_time_of_day))
                        Spacer(Modifier.height(12.dp))
                        // Resolved here, in composable context, and handed over as
                        // finished text: the chart takes a list, not a lambda.
                        val hourSpoken = state.hourBucketAverages.mapIndexed { b, v ->
                            hourBucketSpoken(b, v, locale)
                        }
                        ValueBarChart(
                            // Eight 3-hour buckets; average grams/day printed above.
                            values = state.hourBucketAverages,
                            // The START HOUR, two digits, as iOS labels it: "00",
                            // "03" … "21". The range form "0–3" needed twice the
                            // width for the same information, and eight of them
                            // crowded the axis on a narrow screen. The bucket's
                            // span stays in the screen-reader text below.
                            labelFor = { b -> "%02d".format(b * 3) },
                            showValues = true,
                            chartLabel = stringResource(R.string.stats_time_of_day),
                            // The axis shows the start hour; the sentence states
                            // the whole three-hour span, which is what the bar
                            // actually covers.
                            spoken = hourSpoken,
                        )
                    }
                }
            }

            // ── Weekday profile bar chart ─────────────────────────────────
            // Sits between the hour chart and the category donut. Shown only when
            // at least one weekday occurred as a drink day in the period.
            if (state.weekdayAverages.any { it != null }) {
                item {
                    SectionCard {
                        SectionTitle(stringResource(R.string.stats_weekday))
                        Spacer(Modifier.height(12.dp))
                        // Short weekday names for the axis, in the same rotated
                        // order as the values (locale's first weekday first).
                        val weekdayLabels = state.weekdayOrder.map { iso ->
                            DayOfWeek.of(iso)
                                .getDisplayName(TextStyle.SHORT, locale).take(2)
                        }
                        // The same days written out, for the spoken form. The axis
                        // has room for two letters; a reader has room for the word.
                        val weekdaySpoken = state.weekdayOrder.mapIndexed { i, iso ->
                            // `null`: no such weekday has counted yet, so there is
                            // no average to speak of. The slot stays empty, too.
                            val average = state.weekdayAverages.getOrNull(i)
                            val weekday = DayOfWeek.of(iso).getDisplayName(TextStyle.FULL_STANDALONE, locale)
                            if (average != null) {
                                stringResource(R.string.a11y_caption_grams, weekday, average.fmt1(locale))
                            } else {
                                stringResource(R.string.a11y_caption_value, weekday, stringResource(R.string.no_data))
                            }
                        }
                        ValueBarChart(
                            // null (no such weekday counted) → 0.0 ⇒ empty slot.
                            values = state.weekdayAverages.map { it ?: 0.0 },
                            labelFor = { i -> weekdayLabels.getOrElse(i) { "" } },
                            showValues = true,
                            chartLabel = stringResource(R.string.stats_weekday),
                            // The full weekday name, not the two-letter axis form:
                            // "Di" and "Fr" reach a reader as "dei" and "Frau".
                            spoken = weekdaySpoken,
                        )
                    }
                }
            }

            // ── Category breakdown donut chart ────────────────────────────
            if (state.categoryBreakdown.isNotEmpty()) {
                item {
                    SectionCard {
                        SectionTitle(stringResource(R.string.stats_category_breakdown))
                        Spacer(Modifier.height(12.dp))
                        CategoryDonutChart(data = state.categoryBreakdown)
                    }
                }
            }

            // ── Data export (CSV / PDF) ───────────────────────────────────
            // Sits at the bottom of the
            // statistics content; a button opens a date-range dialog, then a
            // share sheet once the file has been written.
            item {
                SectionCard {
                    SectionTitle(stringResource(R.string.export))
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.export_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { showCsvRangeDialog = true }, modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.export_csv))
                        }
                        OutlinedButton(onClick = { showPdfRangeDialog = true }, modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.export_pdf))
                        }
                    }
                }
            }
        }
    }

    // ── Export date-range dialogs ──────────────────────────────────────────
    // `today` may be empty until the stats flow's first emission; fall back to
    // a calendar date so the pickers always receive a valid initial value.
    //
    // The fallback reads the clock through DayResolver.clock() (not a bare
    // LocalDate.now()) so it honours the screenshot clock override, matching the
    // app-wide rule that every date-relative surface derives "today" from
    // DayResolver (see DayResolver.clock). The fallback matters only to a dialog
    // OPENED inside that pre-emission instant: rememberDateRangePickerState in
    // ExportDateRangeDialog reads its initial values once, so a picker seeded
    // then keeps the raw calendar date even after the flow emits. Around the
    // day-change hour that seed can sit one day past the logical today — a
    // nuance confined to that window, which iOS closes by deriving the logical
    // today from the freshly loaded settings (StatsScreenExport.beginExport;
    // this composable has no loaded settings in hand, which is why the raw
    // calendar date stands in here).
    val exportToday = state.today.ifEmpty { LocalDate.now(DayResolver.clock()).toString() }
    // The offered range starts at the configured statistics floor. Without a
    // floor it starts at the first day the visible period covers
    // (state.periodFrom), so the dialog proposes the period on screen instead
    // of the single day `exportToday` would make of it — matching the iOS
    // pre-fill in StatsScreenExport.beginExport. `exportToday` remains the last
    // fallback for the instant before the stats flow's first emission, when
    // periodFrom is still the seed's empty string. A floor still to come cannot
    // open the range: it would lie behind the last selectable day.
    val exportFrom = minOf(state.statsFromDate.ifEmpty { state.periodFrom.ifEmpty { exportToday } }, exportToday)
    if (showCsvRangeDialog) {
        ExportDateRangeDialog(
            initialFrom = exportFrom,
            initialTo = exportToday,
            onConfirm = { from, to ->
                vm.exportCsv(from, to)
                showCsvRangeDialog = false
            },
            onDismiss = { showCsvRangeDialog = false },
        )
    }
    if (showPdfRangeDialog) {
        ExportDateRangeDialog(
            initialFrom = exportFrom,
            initialTo = exportToday,
            onConfirm = { from, to ->
                vm.exportPdf(from, to)
                showPdfRangeDialog = false
            },
            onDismiss = { showPdfRangeDialog = false },
        )
    }
}

/**
 * A single label/value statistics row (label left, value right).
 *
 * @param label      Row caption.
 * @param value      Formatted value text.
 * @param valueColor Optional colour for the value (e.g. red for over-limit).
 */
@Composable
private fun StatRow(
    label: String,
    value: String,
    /**
     * What TalkBack says instead of the two Texts below.
     *
     * The row draws a label and a figure side by side, which a screen reader
     * meets as two separate stops: "Total in Period", swipe, "123.4 g" — a
     * figure with nothing to attach it to, and a unit read as a letter. One
     * sentence puts them back together and writes the unit out.
     */
    spoken: String,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    // Layout hardening: give the LABEL the flexible width and pin the VALUE to a
    // single, unbroken line. Without a weight both Texts are measured at their
    // intrinsic width; a long label (seen with some translations, e.g. the French
    // "Moyenne par jour de consommation") would then eat the row and squeeze the
    // value into a sliver, where it would wrap character by character into a
    // vertical stack. With the label weighted, the non-weighted value is measured
    // first at its natural width and the label wraps into the space that remains —
    // so the value can never stack, in any locale, whatever the label length. The
    // start padding keeps a gap; the value stays right-aligned because the weighted
    // label fills the rest of the row.
    Row(
        Modifier.fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = spoken },
    ) {
        // MERGE PLUS hideFromAccessibility, as the limit bars in Components.kt do:
        // a parent's contentDescription is read IN ADDITION to what its children
        // contribute, so without this the row announced its sentence and then the
        // label and figure over again. Hiding — not clearing — keeps both Texts in
        // the unmerged tree, where `onNodeWithText` can still find them.
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f).semantics { hideFromAccessibility() },
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = valueColor,
            softWrap = false,
            maxLines = 1,
            modifier = Modifier.padding(start = 12.dp).semantics { hideFromAccessibility() },
        )
    }
}

/**
 * An average and its caption as TalkBack says them: "Average per day: 12.3 grams of
 * alcohol", or the words for "no data" where [grams] is `null`.
 *
 * `null` stands for an average with nothing to divide by. The screen draws a dash
 * there, and a dash is read out as a dash or as nothing.
 *
 * @param caption The string resource of the row's label.
 */
@Composable
private fun averageSpoken(@StringRes caption: Int, grams: Double?, locale: java.util.Locale): String =
    if (grams != null) {
        stringResource(R.string.a11y_caption_grams, stringResource(caption), grams.fmt1(locale))
    } else {
        stringResource(R.string.a11y_caption_value, stringResource(caption), stringResource(R.string.no_data))
    }

/**
 * "0 to 3 hours: 0.5 grams of alcohol" for one three-hour bucket.
 *
 * Composable because `stringResource` is: the caller sits inside a chart's
 * parameter list, and reading the resource any other way is what Compose's own
 * lint forbids.
 *
 * The bucket index is turned into its two boundary hours here rather than at the
 * call site, so the axis label and the sentence cannot disagree about which hours
 * a bar covers.
 */
@Composable
private fun hourBucketSpoken(bucket: Int, average: Double, locale: java.util.Locale): String =
    stringResource(
        R.string.a11y_hour_bucket,
        (bucket * 3).toString(),
        ((bucket + 1) * 3).toString(),
        average.fmt1(locale),
    )

/**
 * "1 Jul 2026 – 30 Jul 2026", in the in-app locale.
 *
 * Both dates come from the window, so the label states what the figures below
 * actually cover: the floor is already applied, and the current period ends today
 * rather than on the period's last day. A range of one day collapses to that day,
 * and so does a range whose start is still to come: with a statistics start later
 * than today no figure covers anything yet, and the label names the day it begins.
 *
 * The dash is spelled out rather than taken from a string resource: an en dash
 * between two dates LOOKS the same in every locale this app ships, and the dates
 * themselves are formatted by [DateTimeFormatter.ofLocalizedDate], which is what
 * carries the locale's order and separators. It does not READ the same — see
 * [periodSpokenDays], whose days TalkBack is given.
 */
private fun periodRangeLabel(from: String, to: String, locale: java.util.Locale): String {
    if (from.isEmpty() || to.isEmpty()) return ""
    val fmt = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
    val start = runCatching { LocalDate.parse(from, DayResolver.DATE_FORMATTER).format(fmt) }
        .getOrElse { return "" }
    if (from >= to) return start
    val end = runCatching { LocalDate.parse(to, DayResolver.DATE_FORMATTER).format(fmt) }
        .getOrElse { return "" }
    return "$start \u2013 $end"
}

/**
 * The window's days in the long date style: two of them, or one when the window
 * covers a single day or is still to come, or none when there is nothing to state.
 *
 * The JOINING is left to the caller, which is a composable and can therefore use
 * `stringResource`. Handing a `Context` down here instead would read the resource
 * through `LocalContext`, which Compose's own lint forbids: a `Context` read that
 * way is not invalidated when the configuration changes, so the sentence could
 * survive a language switch that every other string on the screen follows.
 *
 * A screen reader reads the en dash of [periodRangeLabel] as a dash or as nothing
 * at all, which leaves two loose dates where a span was meant: "1 August 2026
 * 22 August 2026". The joining word states the relation. The long style is what
 * iOS speaks here too, so a user switching platforms hears the same sentence.
 */
private fun periodSpokenDays(from: String, to: String, locale: java.util.Locale): List<String> {
    if (from.isEmpty() || to.isEmpty()) return emptyList()
    val fmt = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale)
    val start = runCatching { LocalDate.parse(from, DayResolver.DATE_FORMATTER).format(fmt) }
        .getOrElse { return emptyList() }
    if (from >= to) return listOf(start)
    val end = runCatching { LocalDate.parse(to, DayResolver.DATE_FORMATTER).format(fmt) }
        .getOrElse { return emptyList() }
    return listOf(start, end)
}
