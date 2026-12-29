/* vim: set et ts=4:
 * =============================================================================
 * Libellus Potionis - Privacy-Friendly Alcohol Tracker
 * Copyright (c) 2026 Martin A. Godisch <martin@godisch.de>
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
package de.godisch.potillus.ui.component

// =============================================================================
// ChartComponents.kt – Custom Compose Canvas charts
// =============================================================================
//
// WHY CUSTOM CANVAS INSTEAD OF A CHART LIBRARY?
//   Third-party chart libraries (MPAndroidChart, Vico, etc.) add significant
//   APK size and pull in transitive dependencies. For the two simple charts
//   this app needs (bar chart, donut chart) a few dozen lines of Canvas drawing
//   code is leaner, fully customisable, and avoids version-compatibility issues.
//
// COMPOSE CANVAS DRAWING COORDINATE SYSTEM:
//   (0, 0) is the top-left corner. x increases to the right; y increases downward.
//   Bars are drawn from the bottom of the canvas upward, so:
//     barTop    = chartH − barH
//     barBottom = chartH         (implicit; barH is the height)
//
// CAPTURING COMPOSABLE COLORS BEFORE CANVAS SCOPE:
//   MaterialTheme.colorScheme.* and custom theme helpers (warningColor(),
//   dangerRedColor()) are @Composable and cannot be called inside a Canvas{}
//   lambda (which is a DrawScope, not a composable context). They must be
//   captured in local variables in the enclosing @Composable function before
//   entering Canvas.
//
// THE BAR CHARTS RUN FROM LEFT TO RIGHT IN EVERY LAYOUT DIRECTION:
//   The Canvas coordinates above know no layout direction, while a Row turns its
//   children round when the direction is right-to-left. That is the case today on
//   a phone set to Arabic or Hebrew: the texts are English, the layout is mirrored.
//   Everything laid out beside the bars, that is the axis labels and the focus
//   stops, is therefore placed with absolute positions. Otherwise Monday's label
//   would stand below Sunday's bar.
// =============================================================================

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.godisch.potillus.R
import de.godisch.potillus.domain.AlcoholCalculator
import de.godisch.potillus.domain.ChartBucket
import de.godisch.potillus.domain.ReportChart
import de.godisch.potillus.domain.model.DrinkCategory
import de.godisch.potillus.l10n.fmt0
import de.godisch.potillus.l10n.fmt1
import de.godisch.potillus.l10n.formattingLocale
import de.godisch.potillus.ui.theme.dangerRedColor
import de.godisch.potillus.ui.theme.successColor
import kotlin.math.roundToInt

// ════════════════════════════════════════════════════════════════════════════
// BAR CHART
// ════════════════════════════════════════════════════════════════════════════

/**
 * Draws a vertical bar chart of consumption over a real time axis, with an
 * optional dashed daily-limit line, optional per-bar value labels, and explicit
 * markers for abstinent buckets.
 *
 * Each bar is one [ChartBucket]: a day, a calendar week, or a calendar month,
 * depending on the caller's chosen granularity (e.g. the on-screen YEAR view
 * uses one bar per month, ≤ 12 bars; the PDF export of a year-long span uses
 * one bar per week, ~52 bars). Because the series is gap-free (every day in the
 * period is represented, even those with no entries), the x-axis is a proper
 * time axis rather than a list of drink days.
 *
 * Layout:
 * - A bar's height is proportional to [ChartBucket.avgPerDay] (the per-day
 *   average) relative to the chart's [maxVal]. For DAILY buckets (WEEK / MONTH
 *   views) this is the day's grams; for MONTHLY buckets (YEAR view) it is the
 *   month's grams averaged over its calendar days, keeping every view on the
 *   same "grams per day" scale.
 * - Abstinent buckets ([ChartBucket.isAbstinent], i.e. a completed 0 g period)
 *   carry NO bar; instead a small green tick is drawn at the baseline so
 *   "recorded, nothing consumed" is visually distinct from a near-zero bar or
 *   from missing data.
 * - The still-in-progress current day/period is a THIRD case: zero grams so far
 *   but not yet a completed period, so it is neither abstinent nor a bar. It is
 *   drawn as an empty slot (no tick, no bar) and only resolves to a bar (a drink
 *   is logged) or a tick (the period closes dry) once the day-change time passes.
 * - When [showLimitLine] is true, a horizontal dashed line marks the daily
 *   [limitGrams] threshold and bars whose value exceeds it are coloured red.
 *   The YEAR view sets this false: its monthly per-day averages are not compared
 *   against a daily limit, so no line is drawn and no bar is reddened.
 * - When [showBarValues] is true, each non-abstinent bar's per-day average is
 *   printed just above it, commercially rounded to a whole number (no unit, to
 *   save horizontal space). Bar heights then reserve extra headroom so the
 *   topmost label is not clipped. Intended for sparse axes only (WEEK = 7 bars,
 *   YEAR ≤ 12 bars); the ~30-bar MONTH view leaves it off to avoid clutter.
 * - Axis labels are THINNED for dense charts (see below); [labelFn] formats one
 *   bucket into a short, locale-specific label.
 *
 * Colour coding:
 * - avg ≤ limit → [MaterialTheme.colorScheme.primary] (app's accent colour)
 * - avg > limit → [dangerRedColor] (only when [showLimitLine]; the saturated
 *   red shared with delete icons and traffic-light bullets, so all "danger"
 *   reds match)
 * - Limit line  → [dangerRedColor] (red dashed)
 * - Abstinent tick → [successColor] (green)
 *
 * LABEL THINNING:
 *   With up to ~53 buckets one label per bar is unreadable. For ≤ 12 buckets
 *   every bar is labelled and aligned to its column; for more, a small evenly
 *   spaced subset is shown (axis context rather than per-bar precision).
 *
 * SCALE:
 *   `maxVal = max(highestBarAvg, limitGrams?) × headroom` — the limit is only
 *   folded in when [showLimitLine]; headroom is 15 % normally and 30 % when
 *   [showBarValues] so a value label above the tallest bar stays in view.
 *
 * @param buckets       Continuous, chronological bucket series (see [ChartBucketing]).
 * @param limitGrams    Daily limit threshold for the dashed line and bar colouring.
 * @param labelFn       Formats one [ChartBucket] into a short axis label, e.g. "Mo",
 *                      "1." or "Jan". Provided by the screen so the chart stays
 *                      locale-agnostic.
 * @param modifier      Optional layout modifier.
 * @param showLimitLine Draw the daily-limit line and redden over-limit bars.
 * @param showBarValues Print each non-abstinent bar's per-day average (rounded
 *                      to a whole number) above it.
 */
@Composable
fun AlcoholBarChart(
    buckets: List<ChartBucket>,
    limitGrams: Double,
    labelFn: (ChartBucket) -> String,
    modifier: Modifier = Modifier,
    showLimitLine: Boolean = true,
    showBarValues: Boolean = false,
    /**
     * One sentence per bar, in the order of [buckets] — or `null` to fall back to
     * a single description for the whole canvas.
     *
     * A LIST, not a lambda: the sentences are built from string resources, and
     * `stringResource` is composable. The screen builds them because only it knows
     * whether a bar is a DAY (its figure is that day's total) or a MONTH (a mean
     * over the month's days) — one phrasing cannot serve both.
     */
    spoken: List<String>? = null,
) {
    if (buckets.isEmpty()) {
        Box(modifier.height(180.dp), contentAlignment = Alignment.Center) {
            Text(
                stringResource(R.string.no_data),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    // Capture theme colors before entering Canvas (see file header note).
    // Bar height/colour are driven by the per-day average. The limit only enters
    // the scale when it is actually drawn; showBarValues adds headroom so the
    // value labels above the tallest bars are not clipped.
    val headroom = if (showBarValues) 1.30 else 1.15
    val maxBar = buckets.maxOf { it.avgPerDay }
    val maxVal = (if (showLimitLine) maxOf(maxBar, limitGrams) else maxBar)
        .times(headroom).coerceAtLeast(0.001)
    val barColor = MaterialTheme.colorScheme.primary
    // Daily-limit line in the saturated danger red (was amber) so it reads as a
    // "do not cross" threshold and matches the over-limit bar colour.
    val limitColor = dangerRedColor()
    // Over-limit bars use the saturated danger red (same hue as delete icons /
    // traffic-light bullets) rather than the softer Material `error` colour, so
    // every "over limit" cue in the app shares one consistent red.
    val overColor = dangerRedColor()
    val tickColor = successColor()
    // Resolved here (not inside the Canvas DrawScope, which cannot read theme).
    val valueArgb = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    // Per-app locale for the on-bar value labels, captured before the Canvas
    // (a DrawScope cannot read Compose composition locals) so the decimal
    // separator follows the in-app language, not the system locale.
    val locale = LocalContext.current.formattingLocale()

    // Text alternative for assistive technology (WCAG 1.1.1): a bar chart drawn
    // on a bare Canvas is otherwise invisible to a screen reader. We summarise
    // what the chart plots and attach it as the semantics contentDescription so
    // TalkBack announces something meaningful. (No bucket count in the text: a
    // "%d periods" phrasing trips Android lint's PluralsCandidate check, and the
    // exact number adds little for a screen-reader summary.)
    val chartDescription = stringResource(R.string.chart_desc_value_bars)

    Box(modifier) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(200.dp)
                .padding(top = 8.dp, bottom = 24.dp)
                .then(
                    if (spoken != null) {
                        Modifier.semantics { hideFromAccessibility() }
                    } else {
                        Modifier.semantics { contentDescription = chartDescription }
                    },
                ),
        ) {
            val chartH = size.height
            val chartW = size.width
            // Each bar occupies an equal horizontal slice (spacing = chartW / numBars).
            // The actual bar width is 60 % of the slice to leave gaps between bars.
            // coerceAtLeast(2f) keeps a hairline bar visible even with ~53 weekly bars.
            val spacing = chartW / buckets.size
            val barW = (spacing * 0.6f).coerceAtLeast(2f)

            // Paint for the per-bar value labels (grams), centred above each bar.
            // Null when labels are disabled, so the loop below skips drawing them.
            val valuePaint = if (showBarValues) {
                android.graphics.Paint().apply {
                    isAntiAlias = true
                    color = valueArgb
                    textAlign = android.graphics.Paint.Align.CENTER
                    textSize = 9.sp.toPx()
                }
            } else {
                null
            }

            // Dashed horizontal daily-limit line — only when meaningful. The YEAR
            // view shows monthly totals with no daily-limit reference, so it passes
            // showLimitLine = false and no line is drawn.
            if (showLimitLine) {
                val limitY = chartH - (limitGrams / maxVal * chartH).toFloat()
                drawLine(
                    color = limitColor,
                    start = Offset(0f, limitY),
                    end = Offset(chartW, limitY),
                    strokeWidth = 2.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f)),
                )
            }

            buckets.forEachIndexed { i, bucket ->
                val centerX = i * spacing + spacing / 2f
                if (bucket.isAbstinent) {
                    // Green tick at the baseline: two short strokes forming a check.
                    // Sized to the slice so it stays visible but never overlaps neighbours.
                    val s = (spacing * 0.30f).coerceIn(2.dp.toPx(), 5.dp.toPx())
                    val baseY = chartH - 1.dp.toPx()
                    val w = 1.5.dp.toPx()
                    drawLine(
                        tickColor,
                        Offset(centerX - s, baseY - s * 0.5f),
                        Offset(centerX - s * 0.25f, baseY),
                        strokeWidth = w,
                    )
                    drawLine(
                        tickColor,
                        Offset(centerX - s * 0.25f, baseY),
                        Offset(centerX + s, baseY - s),
                        strokeWidth = w,
                    )
                } else if (bucket.avgPerDay > 0.0) {
                    // Bar value: the bucket's per-day average (day grams for DAILY
                    // buckets, the month's grams-per-day for the YEAR view).
                    val value = bucket.avgPerDay
                    // barH: height in pixels; coerceAtLeast(2f) makes even 0.x-gram bars visible
                    val barH = (value / maxVal * chartH).toFloat().coerceAtLeast(2f)
                    val left = centerX - barW / 2f
                    // Over-limit red only applies when a daily-limit line is shown.
                    val color = if (showLimitLine && AlcoholCalculator.isOverLimit(value, limitGrams)) overColor else barColor
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(left, chartH - barH),
                        size = Size(barW, barH),
                        cornerRadius = CornerRadius(3.dp.toPx()),
                    )
                    // Value label just above the bar: per-day average, commercially
                    // rounded to a whole number (HALF_UP via %.0f; values are ≥ 0) and
                    // printed without a unit to keep it narrow.
                    valuePaint?.let { p ->
                        drawContext.canvas.nativeCanvas.drawText(
                            value.fmt0(locale),
                            centerX,
                            chartH - barH - 2.dp.toPx(),
                            p,
                        )
                    }
                }
                // else: a non-abstinent bucket with a zero average is the still-in-
                // progress current day/period (superposition). It is neither a finished
                // abstinent bucket (no tick) nor a real consumption bar (no bar), so it
                // is left as an empty slot until it resolves — a drink is logged (bar)
                // or the day-change time passes with the period dry (tick). This pairs
                // with ChartBucketing.bucketize, which withholds isAbstinent from any
                // bucket that still holds the open day.
            }
        }

        // ONE FOCUS STOP PER BAR, laid over the canvas — see ValueBarChart for
        // why the columns take their width from weight(1f) rather than from a
        // second copy of the DrawScope's arithmetic.
        if (spoken != null) {
            Row(Modifier.matchParentSize(), horizontalArrangement = Arrangement.Absolute.Left) {
                buckets.indices.forEach { i ->
                    val sentence = spoken.getOrElse(i) { "" }
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .semantics { contentDescription = sentence },
                    )
                }
            }
        }
    }

    // X-axis labels. For a short series, a label below its bar (BarAxisLabels
    // leaves some out when they would touch); for a dense series, a handful of
    // evenly spaced labels for axis context.
    //
    // Hidden on EACH Text when the bars speak: a Text keeps its own semantics
    // whatever sits around it, and the thinned axis reaches a reader as loose
    // fragments — "01", "06" — after the bars have already said the dates in
    // full. Visible it stays; it is useful to an eye.
    if (buckets.size <= 12) {
        BarAxisLabels(labels = buckets.map(labelFn), silent = spoken != null)
    } else {
        // ~6 evenly spaced samples (first … last). Not column-aligned, but
        // readable. The choice is the domain's (ReportChart.labelIndices, pinned
        // by test-vectors/report-chart.json), shared with iOS and the report.
        val sampled = ReportChart.labelIndices(buckets.size, ReportChart.SCREEN_AXIS_LABELS)
            .map { buckets[it] }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Absolute.SpaceBetween) {
            sampled.forEach { bucket ->
                Text(
                    text = labelFn(bucket),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = if (spoken != null) {
                        Modifier.semantics { hideFromAccessibility() }
                    } else {
                        Modifier
                    },
                )
            }
        }
    }
}

// ════════════════════════════════════════════════════════════════════════════
// SIMPLE VALUE BAR CHART  (weekday profile · hour-of-day profile)
// ════════════════════════════════════════════════════════════════════════════

/**
 * A lightweight vertical bar chart for a fixed list of [values] with optional
 * per-bar labels. Used on the Statistics screen for the hour-of-day profile
 * (24 bars) and the weekday profile (7 bars), mirroring the same two charts in
 * the PDF report.
 *
 * Unlike [AlcoholBarChart] this chart has NO time axis, NO daily-limit line and
 * NO abstinence ticks. It simply maps each value to a bar whose height is
 * proportional to the largest value in the list. A value ≤ 0 draws NO bar, which
 * is how an empty slot is shown — an hour with no consumption, or a weekday that
 * never occurred as a drink day.
 *
 * Theme colours are captured before the [Canvas] block, because the Canvas lambda
 * is a DrawScope (not a composable scope) and cannot call @Composable helpers
 * (see this file's header note).
 *
 * @param values   One value per bar, in display order. ≤ 0 ⇒ empty slot (no bar).
 * @param labelFor Axis label for a bar index, or "" to leave it blank — used to
 *                 thin the dense 24-hour axis down to every few hours.
 * @param showValues When true, each non-empty bar gets its value printed just
 *                 above it (one decimal). Bar heights then reserve headroom so the
 *                 topmost label is not clipped.
 * @param modifier Optional layout modifier.
 * @param chartLabel Optional caller-supplied name for the chart (e.g. "Time of
 *                 day"), used as the screen-reader text alternative (WCAG 1.1.1)
 *                 since this generic chart has no inherent meaning of its own.
 *                 When null, a neutral "bar chart with N bars" summary is used.
 */
@Composable
fun ValueBarChart(
    values: List<Double>,
    labelFor: (Int) -> String,
    modifier: Modifier = Modifier,
    showValues: Boolean = false,
    chartLabel: String? = null,
    /**
     * One sentence per bar, in the order of [values] — or `null` to leave the
     * chart with a single description for the whole canvas.
     *
     * A LIST, not a lambda: the sentences are built from string resources, and
     * `stringResource` is composable. A plain `(Int) -> String` would be called
     * from inside a parameter list, where it is not, and the caller would have to
     * reach for a Context instead — which is what Compose's own lint forbids.
     * Resolved at the call site, they arrive here as finished text.
     *
     * A single description was all the canvas could offer, and it named the
     * picture rather than its content: "Time of Day", one stop, and the figures
     * out of reach. The axis labels made it worse, arriving as their own stops —
     * "00", "03" — because two digits are what the axis has room for, and a
     * reader gets them as digits.
     */
    spoken: List<String>? = null,
) {
    if (values.isEmpty() || values.all { it <= 0.0 }) {
        Box(modifier.height(140.dp), contentAlignment = Alignment.Center) {
            Text(
                stringResource(R.string.no_data),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    // coerceAtLeast(0.001): avoids division by zero in the height calculation.
    val maxVal = (values.maxOrNull() ?: 0.0).coerceAtLeast(0.001)
    val barColor = MaterialTheme.colorScheme.primary
    // Resolved here (not inside the Canvas DrawScope, which cannot read theme).
    val valueArgb = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    // With value labels, scale bars against a 25%-taller reference so the label
    // above the tallest bar stays inside the canvas.
    val heightRef = if (showValues) maxVal * 1.25 else maxVal
    // Per-app locale for the on-bar value labels, captured before the Canvas (see
    // AlcoholBarChart for the same DrawScope/composition-local rationale).
    val locale = LocalContext.current.formattingLocale()

    // Text alternative for assistive technology (WCAG 1.1.1). Prefer the caller's
    // label (which knows what the bars mean); otherwise fall back to a neutral
    // generic name. (No bar count in the fallback: "%d bars" trips Android lint's
    // PluralsCandidate check.) With [spoken] the per-bar sentences carry the
    // alternative instead, and this describes nothing a reader has to hear.
    val chartDescription = chartLabel ?: stringResource(R.string.chart_desc_value_bars)

    Box(modifier) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(150.dp)
                .padding(top = 8.dp, bottom = 4.dp)
                .then(
                    if (spoken != null) {
                        Modifier.semantics { hideFromAccessibility() }
                    } else {
                        Modifier.semantics { contentDescription = chartDescription }
                    },
                ),
        ) {
            val chartH = size.height
            val chartW = size.width
            val spacing = chartW / values.size
            // 70% of a slice as bar width works for both the 7-bar weekday chart and
            // the 24-bar hour chart; coerceAtLeast(2f) keeps thin hour bars visible.
            val barW = (spacing * 0.7f).coerceAtLeast(2f)

            val valuePaint = if (showValues) {
                android.graphics.Paint().apply {
                    isAntiAlias = true
                    color = valueArgb
                    textAlign = android.graphics.Paint.Align.CENTER
                    textSize = 10.sp.toPx()
                }
            } else {
                null
            }

            values.forEachIndexed { i, v ->
                if (v <= 0.0) return@forEachIndexed
                // barH proportional to the tallest bar; coerceAtLeast(2f) keeps a tiny
                // but non-zero value visible.
                val barH = (v / heightRef * chartH).toFloat().coerceAtLeast(2f)
                val centerX = i * spacing + spacing / 2f
                val barTop = chartH - barH
                drawRoundRect(
                    color = barColor,
                    topLeft = Offset(centerX - barW / 2f, barTop),
                    size = Size(barW, barH),
                    cornerRadius = CornerRadius(3.dp.toPx()),
                )
                // Value just above the bar (one decimal), if requested.
                valuePaint?.let { p ->
                    drawContext.canvas.nativeCanvas.drawText(
                        v.fmt1(locale),
                        centerX,
                        barTop - 2.dp.toPx(),
                        p,
                    )
                }
            }
        }

        // ONE FOCUS STOP PER COLUMN, laid over the canvas.
        //
        // The bars are painted, not composed, so there is no node to focus. These
        // empty Boxes supply one — and they take their width from `weight(1f)`,
        // the same division the DrawScope makes with `chartW / values.size`, so
        // the geometry has a single source. Recomputing the bar rectangles out
        // here to match them exactly would give it two, and the second would drift
        // the first time the drawing changes.
        //
        // The stop therefore covers the column, not the bar within it. For a
        // reader that is the better shape anyway: the empty space above a short
        // bar belongs to the same three hours.
        if (spoken != null) {
            Row(Modifier.matchParentSize(), horizontalArrangement = Arrangement.Absolute.Left) {
                values.indices.forEach { i ->
                    val sentence = spoken.getOrElse(i) { "" }
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .semantics { contentDescription = sentence },
                    )
                }
            }
        }
    }

    // Axis labels, one below each column; labelFor returns "" for a slot that is
    // to stay blank, and BarAxisLabels leaves out what would touch its neighbour.
    //
    // Silent when the columns speak: the axis abbreviates to what fits — "00",
    // "03", "Mo", "Di" — and a reader given those gets digits and fragments. The
    // column's sentence carries the same information in words.
    //
    // Hidden on EACH Text, not on the Row around them. `hideFromAccessibility`
    // marks the node it sits on; a Text carries its own `text` semantics and
    // stays a node of its own, so hiding only the parent left all eight labels
    // announcing themselves after the columns had already said everything. The
    // limit bars in Components.kt hide their children one by one for the same
    // reason — there the parent merges, here it does not, and either way the
    // child is what has to be hidden.
    BarAxisLabels(labels = values.indices.map(labelFor), silent = spoken != null)
}

// ════════════════════════════════════════════════════════════════════════════
// AXIS LABELS BELOW THE BARS
// ════════════════════════════════════════════════════════════════════════════

/**
 * The axis of a bar chart: each label centred below its bar, as many of them as
 * fit side by side.
 *
 * WHY NOT ONE WEIGHTED CELL PER BAR
 *   A cell is as wide as its bar's slice, about 25 dp for twelve months on a
 *   360 dp display. "Dec" fits there at the default text size and shrinks to "D…"
 *   from about 130 %. A label may be wider than its slice as long as it does not
 *   touch the next one, so every second or third label is shown in full where
 *   there is no room for all. The bars left without one still speak their name.
 *
 * `place`, not `placeRelative`: the bars do not mirror either, see the file header.
 *
 * @param labels One text per bar, "" for a bar without a label.
 * @param silent True if the bars speak for themselves; see the call sites.
 */
@Composable
private fun BarAxisLabels(labels: List<String>, silent: Boolean) {
    Layout(
        content = {
            labels.forEach { label ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    softWrap = false,
                    maxLines = 1,
                    modifier = if (silent) {
                        Modifier.semantics { hideFromAccessibility() }
                    } else {
                        Modifier
                    },
                )
            }
        },
        modifier = Modifier.fillMaxWidth(),
    ) { measurables, constraints ->
        // Without limits, so that each label reports the width it needs.
        val placeables = measurables.map { it.measure(Constraints()) }
        val slice = constraints.maxWidth.toFloat() / placeables.size.coerceAtLeast(1)
        val step = axisLabelStep(placeables.map { it.width }, slice)
        layout(constraints.maxWidth, placeables.maxOfOrNull { it.height } ?: 0) {
            for (i in placeables.indices step step) {
                val label = placeables[i]
                label.place(x = ((i + 0.5f) * slice - label.width / 2f).roundToInt(), y = 0)
            }
        }
    }
}

/**
 * Which labels an axis can show: every one (1), every second (2), every third (3)
 * and so on, counted from the first.
 *
 * The answer is the smallest step at which no two shown labels overlap. Two
 * neighbours have room if half of the one and half of the other fit into the
 * distance between their centres. If no step satisfies that, only the first label
 * is left.
 *
 * `internal` for the unit test, `AxisLabelStepTest`. `SparseChartAxis.labelStep`
 * is the same rule on iOS.
 *
 * @param widths The width of each label.
 * @param slice  The width of one bar's slice, in the same unit.
 */
internal fun axisLabelStep(widths: List<Int>, slice: Float): Int =
    (1 until widths.size).firstOrNull { step ->
        (widths.indices step step).zipWithNext().all { (left, right) ->
            (widths[left] + widths[right]) / 2f <= (right - left) * slice
        }
    } ?: widths.size.coerceAtLeast(1)

// ════════════════════════════════════════════════════════════════════════════
// CATEGORY DONUT CHART
// ════════════════════════════════════════════════════════════════════════════

/**
 * Fixed colour assigned to each [DrinkCategory] in the donut chart and its legend.
 *
 * Using fixed colours (not theme colours) keeps the chart consistent across
 * light and dark themes and makes the categories immediately recognisable.
 * The colours are taken from the Tailwind CSS palette (500-level) for
 * good contrast against both light and dark backgrounds.
 */
private val CATEGORY_COLORS = mapOf(
    DrinkCategory.BEER to Color(0xFFF59E0B), // amber-500
    DrinkCategory.WINE to Color(0xFF9333EA), // purple-600
    DrinkCategory.SPIRITS to Color(0xFFEF4444), // red-500
    DrinkCategory.LONGDRINK to Color(0xFF3B82F6), // blue-500
    DrinkCategory.LIQUEUR to Color(0xFF10B981), // emerald-500
    DrinkCategory.OTHER to Color(0xFF6B7280), // gray-500
)

/**
 * Renders a donut chart of alcohol consumption broken down by [DrinkCategory],
 * followed by a two-column legend.
 *
 * A donut chart is an annular ring divided into arc segments. Each segment's
 * sweep angle is proportional to its share of [data]'s total:
 *   sweepAngle = (grams / totalGrams) × 360°
 *
 * A 1° gap is subtracted from each segment's sweep so adjacent segments are
 * visually separated even when their proportions are very close.
 *
 * The chart starts at −90° (top of the circle) and progresses clockwise,
 * matching the conventional "12 o'clock start" of pie/donut charts.
 *
 * When [data] is empty, a centred "no data" placeholder is shown.
 *
 * @param data      Map from [DrinkCategory] to total grams in the selected period.
 *                  Zero-value entries are filtered out by the caller (StatsViewModel).
 * @param modifier  Optional layout modifier for the outer composable.
 */
@Composable
fun CategoryDonutChart(
    data: Map<DrinkCategory, Double>,
    modifier: Modifier = Modifier,
) {
    if (data.isEmpty()) {
        Box(modifier.height(120.dp), contentAlignment = Alignment.Center) {
            Text(
                stringResource(R.string.no_data),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    // coerceAtLeast(0.001): prevents division by zero in the percentage calculation
    // when only zero-gram entries are present (edge case).
    val total = data.values.sum().coerceAtLeast(0.001)
    // Sort largest segment first so the most prominent category starts at the top
    val entries = data.entries.sortedByDescending { it.value }
    // Per-app locale for the legend's gram/percent numbers (see l10n/NumberFormat.kt).
    val locale = LocalContext.current.formattingLocale()

    // The ring itself says nothing (WCAG 1.1.1 is met by the legend below, not
    // here). It used to announce "Donut chart of drink categories", which named
    // the picture without stating any of it — and it arrived as the FIRST stop of
    // the section, before a single figure. The legend that follows carries every
    // category with its share and its grams, which is a fuller text alternative
    // than the sentence it replaces. iOS hides its ring for the same reason.
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(160.dp)
            .semantics { hideFromAccessibility() },
    ) {
        // Donut geometry: radius fills 88 % of the smaller canvas dimension;
        // stroke width is 38 % of the radius, giving the "ring" appearance.
        val radius = minOf(size.width, size.height) / 2f * 0.88f
        val strokeWidth = radius * 0.38f
        val cx = size.width / 2f
        val cy = size.height / 2f
        val arcBounds = androidx.compose.ui.geometry.Rect(
            left = cx - radius,
            top = cy - radius,
            right = cx + radius,
            bottom = cy + radius,
        )

        var startAngle = -90f // start at 12 o'clock
        entries.forEach { (category, grams) ->
            val sweepAngle = (grams / total * 360f).toFloat()
            drawArc(
                color = CATEGORY_COLORS[category] ?: Color.Gray,
                startAngle = startAngle,
                sweepAngle = sweepAngle - 1f, // 1° visual gap between segments
                useCenter = false, // false = arc only (no pie wedge lines)
                topLeft = arcBounds.topLeft,
                size = androidx.compose.ui.geometry.Size(radius * 2, radius * 2),
                style = Stroke(width = strokeWidth),
            )
            startAngle += sweepAngle
        }
    }

    // Legend: two columns, or one as soon as a category name needs more than half
    // the width. A cut-off name ("Longdrin…") leaves only the colour to tell the
    // slices apart.
    AdaptiveGrid(columns = 2, modifier = Modifier.padding(top = 10.dp), verticalSpacing = 4.dp) {
        entries.forEach { (category, grams) ->
            // ONE SENTENCE PER SLICE, in the order the entries are already
            // sorted: largest share first. Left alone the two-column
            // layout announced the two NAMES first and their two VALUES
            // afterwards — Compose sorts by position, and both names sit
            // on the same line — so a reader met "Wine" and "Beer", then
            // two figures with nothing to attach them to. The share leads
            // the sentence because that is what the ring draws; the
            // visible line leads with the grams, where the column
            // alignment does that work instead.
            val spokenSlice = stringResource(
                R.string.a11y_category_slice,
                category.displayLabel(),
                (grams / total * 100).fmt0(locale),
                grams.fmt1(locale),
            )
            Row(
                modifier = Modifier
                    .semantics(mergeDescendants = true) { contentDescription = spokenSlice },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Colour swatch drawn via drawBehind to avoid an extra composable
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .then(
                            Modifier.drawBehind {
                                drawCircle(color = CATEGORY_COLORS[category] ?: Color.Gray)
                            },
                        ),
                )
                Spacer(Modifier.width(6.dp))
                // Hidden, not cleared: the parent's contentDescription is
                // read IN ADDITION to what these two contribute, so the
                // entry said its sentence and then the name and figures
                // over again. Hiding keeps them in the unmerged tree for
                // `onNodeWithText`.
                Column(modifier = Modifier.semantics { hideFromAccessibility() }) {
                    Text(category.displayLabel(), style = MaterialTheme.typography.labelSmall)
                    Text(
                        "${grams.fmt1(locale)} g · ${(grams / total * 100).fmt0(locale)} %",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
