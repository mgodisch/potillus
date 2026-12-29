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
// Components.kt – Shared, reusable Composables used across multiple screens
// =============================================================================
//
// COMPOSABLE FUNCTIONS:
//   Functions annotated with @Composable describe UI as a function of state.
//   Every time the state changes, Compose calls the function again ("recomposition")
//   and efficiently updates only the parts of the UI that changed.
//
// FILE ORGANISATION:
//   Each section contains composables or helpers for one concern:
//     - Section card               (Settings, About, Stats, Calendar, Drinks)
//     - Category icon              (DrinkCategory → Material icon)
//     - Favourites quick bar       (TodayScreen & CalendarScreen)
//     - Entry list item            (TodayScreen & CalendarScreen)
//     - Limit progress bar         (TodayScreen & CalendarScreen)
//     - Traffic-light capacity dot (TodayScreen, DrinksScreen, AddEditEntryDialog)
//     - Drink-days progress bar    (TodayScreen)
// =============================================================================

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.godisch.potillus.R
import de.godisch.potillus.domain.DayResolver
import de.godisch.potillus.domain.Emphasis
import de.godisch.potillus.domain.LimitGauge
import de.godisch.potillus.domain.model.ConsumptionEntry
import de.godisch.potillus.domain.model.DrinkCategory
import de.godisch.potillus.domain.model.DrinkDefinition
import de.godisch.potillus.domain.model.TrafficLight
import de.godisch.potillus.l10n.fmt0
import de.godisch.potillus.l10n.fmt1
import de.godisch.potillus.l10n.fmtCount
import de.godisch.potillus.l10n.fmtPercent
import de.godisch.potillus.l10n.formattingLocale
import de.godisch.potillus.ui.theme.dangerRedColor
import de.godisch.potillus.ui.theme.successColor
import de.godisch.potillus.ui.theme.warningColor
import kotlinx.coroutines.flow.Flow

// ════════════════════════════════════════════════════════════════════════════
// LIST PADDING BELOW A FLOATING ACTION BUTTON
// ════════════════════════════════════════════════════════════════════════════

/**
 * Extra bottom padding for a list that scrolls under a `FloatingActionButton`.
 *
 * `Scaffold` reports only the bars that DISPLACE content — status bar, top bar,
 * bottom navigation. A FAB floats above the content by design and is not in that
 * figure, so a list padded with the same 16dp it uses at the top ends with its
 * last row underneath the button. On the Today and Drinks screens that row's
 * delete button sits on the right, exactly where the FAB is.
 *
 * It is not only a reach problem: TalkBack treats a node that lies wholly beneath
 * another as obscured and passes over it, so the last delete button went
 * unspoken as well.
 *
 * 16dp bottom margin + 56dp button (Material's default `FloatingActionButton`;
 * a Large or Small one would need a different figure) + 16dp clearance, so the
 * row can be scrolled clear of the button rather than merely up to its edge.
 */
val FabListBottomPadding = 16.dp + 56.dp + 16.dp

// ════════════════════════════════════════════════════════════════════════════
// SECTION CARD
// ════════════════════════════════════════════════════════════════════════════

/**
 * The app's neutral grouping card: a surface-coloured [Card] with a 1dp lift and
 * 16dp of inner padding, holding rows that belong together.
 *
 * WHY THIS EXISTS
 *   Every screen wanted this card and three of them wrote it out by hand
 *   (SettingsScreen's private `SettingsCard`, DrinksScreen, [EntryListItem]),
 *   while StatsScreen and CalendarScreen wrote a bare `Card(modifier = ...)` and
 *   silently got a DIFFERENT one: Material 3's default container colour is not
 *   `surface`, so those screens' cards did not match the rest of the app. That
 *   was a forgotten argument, not a decision — the kind of drift a shared
 *   component prevents by construction.
 *
 * WHEN NOT TO USE IT
 *   For a card meant to STAND OUT — TodayScreen's daily summary,
 *   CalendarScreen's selected-day panels — which deliberately use
 *   `primaryContainer`. This one is the quiet default; those are the accents.
 *
 * @param modifier            Applied to the card, on top of the full width it
 *                            takes by default.
 * @param contentPadding      Inset around the body. 16dp is the app's standard;
 *                            CalendarScreen's denser panels pass 12dp.
 * @param verticalArrangement Spacing between the body's children, forwarded to
 *                            the [Column]. StatsScreen's multi-row cards pass
 *                            `Arrangement.spacedBy(8.dp)`.
 * @param content             The card body.
 */
@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    contentPadding: Dp = 16.dp,
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        // `Modifier`, not `Modifier.fillMaxWidth()`, as the default: Compose's
        // ModifierParameter lint rule requires it, and it is what every other
        // composable in this file does. The width belongs here instead, chained
        // onto whatever the caller passed -- the same shape as DrinkCategoryIcon's
        // `modifier.size(spec.size)`.
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            verticalArrangement = verticalArrangement,
            content = content,
        )
    }
}

// ════════════════════════════════════════════════════════════════════════════
// SECTION TITLE
// ════════════════════════════════════════════════════════════════════════════

/**
 * The heading line of a [SectionCard] — a short, primary-coloured `titleSmall`
 * that also announces itself as a HEADING to assistive technology.
 *
 * WHY THIS IS A COMPONENT AND NOT FIVE `Text` CALLS
 *   StatsScreen carries five of these, and they were five literal `Text` calls
 *   with the same style and colour. That is survivable duplication on the
 *   screen; it is not survivable for the semantics, because the heading role is
 *   the kind of thing a sixth card would silently be added without. Bundling
 *   the two makes the role arrive with the look.
 *
 * WHY THE HEADING ROLE MATTERS
 *   A screen reader can navigate a screen heading by heading — TalkBack's
 *   reading control set to "headings", VoiceOver's rotor on iOS — instead of
 *   swiping through every element. That only works for nodes that declare
 *   themselves as headings; a styled `Text` without [heading] is an ordinary
 *   line to the accessibility tree, however large it is drawn. Without it the
 *   statistics screen, the longest in the app, offered no stops at all.
 *   SettingsScreen's own section header sets the same property, and the iOS
 *   port gets it from SwiftUI's `Section`.
 *
 * WHAT IT DELIBERATELY DOES NOT DO
 *   It sets no [contentDescription]: the visible text IS the announcement, and
 *   a description here would replace a perfectly good localized string with a
 *   second one to keep in step.
 *
 * @param text     The heading, already resolved (callers pass `stringResource`).
 * @param modifier Applied to the text, on top of the semantics this adds.
 */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        // `semantics` (additive), not `clearAndSetSemantics`: the node keeps the
        // text it already exposes and gains the role. Clearing would drop the
        // text and leave a heading with nothing to announce.
        modifier = modifier.semantics { heading() },
    )
}

// ════════════════════════════════════════════════════════════════════════════
// CATEGORY ICON
// ════════════════════════════════════════════════════════════════════════════

/**
 * Bundles the icon vector and its display size for a given [DrinkCategory].
 *
 * [Liqueur] uses a slightly smaller icon (14.dp vs 18.dp) because its Material
 * icon (LocalBar) has more visual weight and appears oversized at the standard
 * size. All other categories use the same 18.dp baseline.
 */
private data class CategoryIconSpec(val vector: ImageVector, val size: Dp)

/**
 * Maps a [DrinkCategory] to its [CategoryIconSpec] (Material icon + display size).
 *
 * Centralising this `when` here means every place that renders a category icon
 * makes the same icon/size choice. @param category The category to map.
 */
private fun categoryIconSpec(category: DrinkCategory): CategoryIconSpec = when (category) {
    DrinkCategory.BEER -> CategoryIconSpec(Icons.Default.SportsBar, 18.dp)
    DrinkCategory.WINE -> CategoryIconSpec(Icons.Default.WineBar, 18.dp)
    DrinkCategory.SPIRITS -> CategoryIconSpec(Icons.Default.Liquor, 18.dp)
    DrinkCategory.LONGDRINK -> CategoryIconSpec(Icons.Default.LocalDrink, 18.dp)
    DrinkCategory.LIQUEUR -> CategoryIconSpec(Icons.Default.LocalBar, 14.dp)
    DrinkCategory.OTHER -> CategoryIconSpec(Icons.Default.Blender, 18.dp)
}

/**
 * Small icon representing a [DrinkCategory], used in drink lists and dialogs.
 *
 * The icon and its size are determined by [categoryIconSpec] so that all
 * category icon decisions are centralised in one place.
 *
 * @param category  The category to display.
 * @param modifier  Optional layout modifier (e.g. for size overrides).
 * @param tint      Icon colour; defaults to [MaterialTheme.colorScheme.onSurfaceVariant]
 *                  (a subdued secondary colour that blends into list items).
 */
@Composable
fun DrinkCategoryIcon(
    category: DrinkCategory,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    val spec = categoryIconSpec(category)
    Icon(
        imageVector = spec.vector,
        // Accessible name = the LOCALISED category label (via displayLabel),
        // never the raw enum constant. `category.name` would make a screen
        // reader announce the developer-facing token ("BEER"/"WINE"), which is
        // both unlocalised and jarring; displayLabel() resolves the same
        // strings.xml captions the rest of the UI uses, so the icon is voiced in
        // the app's own language with no new string keys (see [displayLabel]).
        contentDescription = category.displayLabel(),
        modifier = modifier.size(spec.size),
        tint = tint,
    )
}

/**
 * Returns the localised display label for this [DrinkCategory].
 *
 * Used in [AddEditDrinkDialog] and the category donut chart legend.
 * Like [DrinkCategoryIcon], this is @Composable because it calls
 * [stringResource].
 */
@Composable
fun DrinkCategory.displayLabel(): String = when (this) {
    DrinkCategory.BEER -> stringResource(R.string.category_beer)
    DrinkCategory.WINE -> stringResource(R.string.category_wine)
    DrinkCategory.SPIRITS -> stringResource(R.string.category_spirits)
    DrinkCategory.LONGDRINK -> stringResource(R.string.category_longdrink)
    DrinkCategory.LIQUEUR -> stringResource(R.string.category_liqueur)
    DrinkCategory.OTHER -> stringResource(R.string.category_other)
}

/**
 * The localised capacity status behind the traffic-light dot ("Limit reached").
 *
 * Split out of [TrafficLightDot] so a row that speaks as ONE sentence can name
 * the status the dot shows without repeating the mapping. The dot itself still
 * carries it as its own content description when it stands alone.
 */
@Composable
fun TrafficLight.displayLabel(): String = when (this) {
    TrafficLight.GREEN -> stringResource(R.string.capacity_status_ok)
    TrafficLight.YELLOW -> stringResource(R.string.capacity_status_low)
    TrafficLight.RED -> stringResource(R.string.capacity_status_reached)
}

// ════════════════════════════════════════════════════════════════════════════
// FAVOURITES QUICK BAR
// ════════════════════════════════════════════════════════════════════════════

/**
 * A horizontally scrollable row of chips for the user's favourite drinks.
 *
 * Tapping a chip pre-selects the drink in the Add Entry dialog, saving the
 * user from opening the drink dropdown for frequently consumed drinks.
 *
 * The composable renders nothing (early return) when [favorites] is empty,
 * so call sites do not need to guard against an empty list.
 *
 * @param favorites  Drinks marked as favourite; shown in the order provided
 *                   (the DAO already sorts favourites first).
 * @param onSelect   Called with the tapped [DrinkDefinition] so the parent
 *                   screen can open the Add Entry dialog pre-filled.
 * @param modifier   Optional layout modifier for the outer [Column].
 */
@Composable
fun FavoriteQuickBar(
    favorites: List<DrinkDefinition>,
    onSelect: (DrinkDefinition) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (favorites.isEmpty()) return
    // Per-app locale for the alcohol content (see l10n/NumberFormat.kt).
    val locale = LocalContext.current.formattingLocale()
    Column(modifier = modifier) {
        Text(
            text = stringResource(R.string.favorites_quick),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Spacer(Modifier.height(4.dp))
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 16.dp),
        ) {
            // Stable key: favourites can be toggled on/off in the Drinks screen
            // while this row is visible; keying by the Room id lets Compose move
            // the surviving chips instead of rebinding every position.
            items(favorites, key = { it.id }) { drink ->
                SuggestionChip(
                    onClick = { onSelect(drink) },
                    label = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            DrinkCategoryIcon(category = drink.category, modifier = Modifier.size(14.dp))
                            Column {
                                Text(drink.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
                                Text(
                                    "${drink.volumeMl.fmtCount(locale)} ml · ${drink.alcoholPercent.fmtPercent(locale)} %",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                )
            }
        }
    }
}

// ════════════════════════════════════════════════════════════════════════════
// ENTRY LIST ITEM
// ════════════════════════════════════════════════════════════════════════════

/**
 * A card displaying one [ConsumptionEntry] with edit and delete action buttons.
 *
 * Used in TodayScreen's lazy column and CalendarScreen's selected-date detail.
 *
 * COMPOSE PERFORMANCE – `remember(entry.timestampMillis)`:
 *   Formatting the time string is cheap, but `remember` caches the result
 *   and recalculates only when [entry.timestampMillis] changes. This avoids
 *   redundant work when an unrelated state change triggers recomposition.
 *
 * @param entry     The consumption entry to display.
 * @param onEdit    Called when the user taps the edit (pencil) icon.
 * @param onDelete  Called when the user taps the delete (trash) icon. The
 *                  parent screen is responsible for showing a confirmation
 *                  dialog before actually deleting.
 */
@Composable
fun EntryListItem(entry: ConsumptionEntry, onEdit: () -> Unit, onDelete: () -> Unit) {
    // Per-app locale for the figures, so their decimal separator matches the
    // in-app language rather than the system locale (see l10n/NumberFormat.kt).
    val locale = LocalContext.current.formattingLocale()
    // Read in the frame the drink was logged in, not the one the phone is in now.
    // The two differ after a flight and after every daylight-saving switch, and
    // the row's date has been frozen since it was written.
    val time = remember(entry.timestampMillis, entry.utcOffsetSeconds) {
        val ldt = DayResolver.localDateTime(entry.timestampMillis, entry.utcOffsetSeconds)
        "%02d:%02d".format(ldt.hour, ldt.minute)
    }
    val spokenDetail = stringResource(
        R.string.a11y_entry_detail,
        entry.volumeMl.fmtCount(locale),
        entry.alcoholPercent.fmtPercent(locale),
        entry.gramsAlcohol.fmt1(locale),
    )
    // Not [SectionCard]: this row wants 12dp of vertical padding, not the card's
    // standard 16dp, and it lays its content out as a Row rather than a Column.
    // Same colours and lift, deliberately.
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // ONE SENTENCE FOR TALKBACK: time, drink, figures, note. Left alone the
            // Column is three nodes read in visual order — the drink name first,
            // then the two icon buttons between it and the detail line, so the
            // figures arrived detached from the drink they belong to. The time
            // leads because it is what orders the list; the units are spelled out
            // ("ml", "%" and "g" reach a reader as characters), and the colon-free
            // separators keep the sentence flat.
            val spoken = time +
                stringResource(R.string.a11y_append, entry.drinkName) +
                stringResource(R.string.a11y_append, spokenDetail) +
                if (entry.note.isNotBlank()) stringResource(R.string.a11y_append, entry.note) else ""
            Column(
                modifier = Modifier.weight(1f)
                    .semantics(mergeDescendants = true) { contentDescription = spoken },
            ) {
                Text(
                    entry.drinkName,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.semantics { hideFromAccessibility() },
                )
                Text(
                    "$time · ${entry.volumeMl.fmtCount(locale)} ml · ${entry.alcoholPercent.fmtPercent(locale)} % · ${entry.gramsAlcohol.fmt1(locale)} g",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { hideFromAccessibility() },
                )
                if (entry.note.isNotBlank()) {
                    Text(
                        entry.note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { hideFromAccessibility() },
                    )
                }
            }
            Row {
                IconButton(onClick = onEdit) {
                    Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.edit_entry), tint = MaterialTheme.colorScheme.primary)
                }
                IconButton(onClick = onDelete) {
                    // Not R.string.delete: on its own the word names no object,
                    // and the row's own text is a separate node from this button.
                    Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.delete_entry), tint = dangerRedColor())
                }
            }
        }
    }
}

// ════════════════════════════════════════════════════════════════════════════
// LIMIT PROGRESS BAR
// ════════════════════════════════════════════════════════════════════════════

/**
 * A labelled horizontal progress bar showing how much of a gram limit has been consumed.
 *
 * This is a generic bar used for both the daily and the weekly gram limit; the
 * caller supplies the consumed amount, the limit, and a pre-formatted right-hand
 * [caption] (e.g. "20 g/day" or "100 g/week").
 *
 * Colour semantics:
 *   - < 75 %   → primary (calm blue)
 *   - 75–100 % → warning (amber); reaching the limit exactly is allowed
 *   - > 100 %  → error (red) – the limit is exceeded (AlcoholCalculator.isOverLimit)
 *
 * The [LinearProgressIndicator] receives a clamped [0f, 1f] fraction so it never
 * overflows visually, even when [totalGrams] > [limitGrams]; the colour comes
 * from the unclamped value, so the overflow still shows. Both are decided by
 * [de.godisch.potillus.domain.LimitGauge].
 *
 * @param totalGrams  Grams consumed in the current period.
 * @param limitGrams  The threshold to compare against. A non-positive value
 *                    (limit not configured) shows an empty bar — the guard lives
 *                    in [de.godisch.potillus.domain.AlcoholCalculator.limitPercent].
 * @param caption     Right-hand caption shown above the bar (already formatted).
 * @param leftSuffix  Optional text appended to the consumed-grams label on the left,
 *                    e.g. a week range "(25.5.–31.5.)". Empty by default.
 * @param modifier    Optional layout modifier for the outer [Column].
 */
@Composable
fun LimitBar(
    totalGrams: Double,
    limitGrams: Double,
    caption: String,
    modifier: Modifier = Modifier,
    leftSuffix: String = "",
    spokenCaption: String = caption,
) {
    // Per-app locale for the consumed-grams label (see l10n/NumberFormat.kt).
    val locale = LocalContext.current.formattingLocale()
    // Fill and emphasis come from the domain (LimitGauge, the twin of the iOS
    // kit's, pinned by test-vectors/limit-gauge.json); this composable only
    // maps the emphasis onto colours. The rules — the ≤ 0 guard, red only when
    // the limit is EXCEEDED by AlcoholCalculator.isOverLimit's epsilon-guarded
    // definition, amber from 75 % — used to be written out here, where Kover
    // does not measure. See LimitGauge.kt for the reasoning behind each.
    val fraction = LimitGauge.fillFraction(totalGrams, limitGrams)
    val barColor = when (LimitGauge.emphasis(totalGrams, limitGrams)) {
        Emphasis.DANGER -> dangerRedColor()
        Emphasis.WARNING -> warningColor()
        Emphasis.CALM -> MaterialTheme.colorScheme.primary
    }
    // ONE SENTENCE FOR TALKBACK (v0.85.0 VoiceOver/TalkBack round).
    //   Left to itself this Column is three nodes: the gram figure, the caption,
    //   and the progress indicator — which announces a bare percentage ("99
    //   percent, progress bar"), a number the screen never shows and that says
    //   nothing about which limit it belongs to. A reader met the two figures
    //   split apart with a stray percentage between them.
    //
    //   The row therefore MERGES its descendants and states one sentence of its
    //   own: [spokenCaption] and the figures, with the units spelled out ("g"
    //   reads as the letter) and the limit's decimal dropped as it is on screen.
    //   A node's own contentDescription is what an accessibility service reads,
    //   in place of the text collected from its children.
    //
    //   MERGE PLUS hideFromAccessibility, NOT clearAndSetSemantics. Clearing drops
    //   the child Texts from the semantics tree entirely — including the UNMERGED
    //   tree that `onNodeWithText` searches — so the UI tests asserting the visible
    //   label could no longer see it (0.85.0: they went red exactly this way).
    //   Merging alone is not enough either: a parent's contentDescription is read
    //   IN ADDITION to whatever its children contribute, so the row announced its
    //   sentence and then the same figures again. Each child therefore hides
    //   itself, which keeps it in the tree for a test and out of the announcement.
    val spoken = stringResource(
        R.string.a11y_limit_grams,
        spokenCaption,
        totalGrams.fmt1(locale),
        limitGrams.fmt0(locale),
    )
    Column(modifier = modifier.semantics(mergeDescendants = true) { contentDescription = spoken }) {
        // LAYOUT HARDENING (v0.81.0 QA, eighth round) — same rule as StatsScreen's
        // StatRow: the FLEXIBLE text gets the weight, the FIXED one is pinned to a
        // single unbroken line.
        //
        // Without a weight, Row measures both Texts at their intrinsic width in
        // order, so the left one may consume the whole row; the right one is then
        // squeezed into the leftover sliver and wraps mid-token into a ragged
        // second line. That is exactly what the Russian and Greek store screenshots
        // showed on the Today card. Weighting the left text makes Compose measure
        // the unweighted [caption] FIRST at its natural width; the left text then
        // wraps (never truncates — the gram figure and the week range both stay
        // readable) into whatever space remains. `SpaceBetween` is dropped because
        // the weighted child already fills the row, which keeps the caption flush
        // right exactly as before.
        Row(Modifier.fillMaxWidth()) {
            val leftText = if (leftSuffix.isNotEmpty()) {
                "${totalGrams.fmt1(locale)} g $leftSuffix"
            } else {
                "${totalGrams.fmt1(locale)} g"
            }
            Text(
                leftText,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f).semantics { hideFromAccessibility() },
            )
            Text(
                caption,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                // Guaranteed minimum visual gap from the left text so the two
                // values never visually merge.
                modifier = Modifier.padding(start = 8.dp).semantics { hideFromAccessibility() },
                softWrap = false,
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { fraction },
            // Silent: its ProgressBarRangeInfo would otherwise merge into the row
            // above and add a bare percentage to the sentence.
            modifier = Modifier.fillMaxWidth().height(8.dp).semantics { hideFromAccessibility() },
            color = barColor,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
        )
    }
}

// ════════════════════════════════════════════════════════════════════════════
// TRAFFIC-LIGHT CAPACITY DOT
// ════════════════════════════════════════════════════════════════════════════

/**
 * A 12 dp indicator showing how many more servings of a drink can be logged
 * before the active limits are exceeded.
 *
 * COLOUR SEMANTICS (always applied):
 *   - [TrafficLight.GREEN]  → two or more servings remain (uses [successColor]).
 *   - [TrafficLight.YELLOW] → exactly one serving remains (uses [warningColor]).
 *   - [TrafficLight.RED]    → no servings remain (uses [dangerRedColor]).
 *
 *   These three colours are the same palette used by the calendar over-limit
 *   dots and the delete-action icon, keeping every status cue in the app
 *   visually consistent.
 *
 * TWO VISUAL STYLES, selected by [useSymbols]:
 *   - `false` (default) — a coloured *sphere*: a filled base circle plus a
 *     semi-transparent white highlight spot in the upper-left quadrant, which
 *     simulates a point light source at 10 o'clock and gives a convex ball look
 *     without a shader or bitmap resource.
 *   - `true` — a *flat* coloured circle carrying a glyph that redundantly
 *     encodes the same state by SHAPE, so the indicator no longer relies on hue
 *     alone (WCAG 1.4.1 "Use of Color", an aid for red–green colour-vision
 *     deficiency): a cross for RED, a "1" for YELLOW, an up-arrow for GREEN. The
 *     glyph colour is chosen for contrast — white on the dark RED dot, black on
 *     the lighter GREEN/YELLOW dots.
 *     The specular highlight is dropped in this style so it does not compete
 *     with the glyph. RED/GREEN are drawn as vector [Icon]s overlaid on the
 *     circle; the YELLOW "1" is drawn straight onto the [Canvas] and centred via
 *     the font metrics (baseline = centre − (ascent + descent) / 2), because an
 *     overlaid [Text] sits a hair too low inside the small box. Off by default;
 *     the user opts in under Settings → Appearance, which shows the glyphs and
 *     drops the plain sphere. The flag is threaded down from
 *     [de.godisch.potillus.domain.model.AppSettings.alternativeStatusSymbols].
 *
 * ACCESSIBILITY (independent of [useSymbols]):
 *   The whole indicator carries a localised [contentDescription] announcing the
 *   capacity state, so a screen reader (TalkBack) conveys the status that sighted
 *   users read from the colour/glyph. [clearAndSetSemantics] collapses the dot to
 *   this single, meaningful node — the overlaid icons expose no description of
 *   their own and the canvas-drawn digit has no semantics — instead of leaking a
 *   raw glyph to assistive technology.
 *
 * @param light      The pre-calculated traffic-light status.
 * @param modifier   Optional layout modifier.
 * @param useSymbols When `true`, overlay the state-specific glyph (flat style);
 *                   when `false`, render the plain coloured sphere.
 */
@Composable
fun TrafficLightDot(
    light: TrafficLight,
    modifier: Modifier = Modifier,
    useSymbols: Boolean = false,
) {
    val baseColor = when (light) {
        TrafficLight.GREEN -> successColor()
        TrafficLight.YELLOW -> warningColor()
        TrafficLight.RED -> dangerRedColor()
    }
    // Localised, state-specific text alternative for screen readers. Resolved in
    // the composable scope (stringResource is @Composable) before the Canvas.
    val statusDescription = light.displayLabel()
    // Capture colours BEFORE entering the Canvas lambda (DrawScope is not Composable).
    val highlight = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.52f)
    val glyphColor = androidx.compose.ui.graphics.Color.White

    Box(
        modifier = modifier
            .size(12.dp)
            // clearAndSetSemantics: expose ONE capacity description to assistive
            // technology and drop any semantics from the child glyphs (the vector
            // icons pass contentDescription = null; the "1" is canvas-drawn), so
            // the dot reads as a single, meaningful node.
            .clearAndSetSemantics { contentDescription = statusDescription },
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.foundation.Canvas(modifier = Modifier.matchParentSize()) {
            val r = size.minDimension / 2f
            val cx = size.width / 2f
            val cy = size.height / 2f

            // 1. Filled base circle in the status colour.
            drawCircle(
                color = baseColor,
                radius = r,
                center = androidx.compose.ui.geometry.Offset(cx, cy),
            )

            // 2. Specular highlight – only in the plain sphere style. A smaller
            //    circle offset to the upper-left (radius 35 %, offset 28 % per
            //    axis) fakes a convex surface lit from the top-left. Skipped when
            //    a glyph is drawn so the two do not visually clash.
            if (!useSymbols) {
                drawCircle(
                    color = highlight,
                    radius = r * 0.35f,
                    center = androidx.compose.ui.geometry.Offset(cx - r * 0.28f, cy - r * 0.28f),
                )
            }

            // 3. YELLOW glyph "1" — drawn directly on the canvas (not as an
            //    overlaid Compose Text). A Text sits a hair too low inside the
            //    12 dp box because of its line-box padding; drawing here lets us
            //    place the baseline from the font metrics so the digit's optical
            //    centre lands exactly on the circle centre:
            //        baseline = centreY − (ascent + descent) / 2   (ascent < 0)
            //    This mirrors how the statistics charts render their centred
            //    on-bar value labels. RED/GREEN use vector icons (see the overlay
            //    below); only the text digit needs metric-based centring.
            if (useSymbols && light == TrafficLight.YELLOW) {
                val glyphPaint = android.graphics.Paint().apply {
                    isAntiAlias = true
                    // Black on the lighter yellow dot for better contrast than white
                    // (the GREEN arrow is black too; only the dark RED dot keeps a
                    // white glyph).
                    color = android.graphics.Color.BLACK
                    textAlign = android.graphics.Paint.Align.CENTER
                    // 8 dp (a touch smaller than the 10 dp vector icons) at normal
                    // weight: synthetic bold (isFakeBoldText) thickened the strokes
                    // so the "1" read heavier than the cross/arrow, so it is left off.
                    // dp, not sp: the dot and the two icons keep their size at every
                    // text size, and a digit that grows alone would outgrow the dot.
                    textSize = 8.dp.toPx()
                }
                val baselineY = cy - (glyphPaint.ascent() + glyphPaint.descent()) / 2f
                drawContext.canvas.nativeCanvas.drawText("1", cx, baselineY, glyphPaint)
            }
        }

        // Redundant SHAPE cue for colour-vision deficiency. RED/GREEN are vector
        // icons overlaid on the circle; YELLOW's "1" is drawn on the canvas above.
        // contentDescription = null because the parent Box already carries the single,
        // meaningful description. Glyph colour is chosen for contrast: white on the
        // dark RED dot, black on the lighter GREEN/YELLOW dots.
        if (useSymbols) {
            when (light) {
                TrafficLight.RED -> Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = null,
                    tint = glyphColor,
                    modifier = Modifier.size(10.dp),
                )

                TrafficLight.GREEN -> Icon(
                    imageVector = Icons.Filled.ArrowUpward,
                    contentDescription = null,
                    tint = androidx.compose.ui.graphics.Color.Black,
                    modifier = Modifier.size(10.dp),
                )

                TrafficLight.YELLOW -> Unit
            }
        }
    }
}

// ════════════════════════════════════════════════════════════════════════════
// DRINK-DAYS PROGRESS BAR
// ════════════════════════════════════════════════════════════════════════════

/**
 * A labelled horizontal progress bar showing how many days of the trailing
 * 7-day window (today plus the previous six calendar days) have already
 * included alcohol consumption.
 *
 * The KDoc previously described a fixed "Mon–Sun week" — stale since the
 * rolling-window refactor (v0.62.0) replaced all fixed calendar weeks with the
 * gliding 7-day window; the values wired in here (TodayScreen passes
 * [de.godisch.potillus.ui.screen.TodayUiState.drinkDaysThisWeek] and
 * [de.godisch.potillus.ui.screen.TodayUiState.weeklyRangeLabel]) had long been
 * the trailing-window figures (corrected in the v0.81.0 QA review).
 *
 * Colour semantics mirror [LimitBar]:
 *   - < 75 % used   → primary (blue)
 *   - 75–100 % used → warning (amber) – up to and including the last allowed day
 *   - > 100 % used  → dangerRed – allowance exceeded
 *
 * The bar is always shown (0 drink days is displayed as an empty bar) so the
 * limit is visible even when the week has just started.
 *
 * @param drinkDays    Days within the trailing 7-day window on which alcohol was
 *                     consumed (including today when today has entries).
 * @param maxDrinkDays Maximum allowed drink days (from [LimitInfo.maxDrinkDaysPerWeek]).
 * @param weekLabel    Formatted window-range label in the per-app locale's
 *                     day/month order, e.g. "28.6–4.7" (de) or "6/28–7/4" (en-US).
 * @param modifier     Optional layout modifier.
 */
@Composable
fun DrinkDaysBar(
    drinkDays: Int,
    maxDrinkDays: Int,
    todayIsDrinkDay: Boolean,
    modifier: Modifier = Modifier,
    weekLabel: String = "",
) {
    // Fill and emphasis come from the domain (LimitGauge, pinned by
    // test-vectors/limit-gauge.json). Red exactly when drinking NOW would
    // exceed the allowance — the question [TrafficLightDot] answers with the
    // same predicate, AlcoholCalculator.drinkDayLimitReached: at 5/5 with today
    // already a drink day the bar is amber ("at cap, but today is free"), at
    // 5/5 with today still dry it is red. Before v0.81.0 this used
    // `drinkDays > maxDrinkDays`, which left the bar amber in the second case
    // while the dot beside it was already red. See LimitGauge.kt.
    val fraction = LimitGauge.drinkDaysFillFraction(drinkDays, maxDrinkDays)
    val barColor = when (LimitGauge.drinkDaysEmphasis(drinkDays, maxDrinkDays, todayIsDrinkDay)) {
        Emphasis.DANGER -> dangerRedColor()
        Emphasis.WARNING -> warningColor()
        Emphasis.CALM -> MaterialTheme.colorScheme.primary
    }
    // ONE SENTENCE FOR TALKBACK — see LimitBar for the reasoning. This row had a
    // fault of its own on top of it: the visible label composes "1 / 4", and a
    // screen reader speaks that as the FRACTION "one quarter". The spoken form
    // states the two numbers separately, and the counted noun sits in the caption
    // so the sentence needs no plural agreement in the 21 shipped languages.
    val spoken = stringResource(
        R.string.a11y_limit_plain,
        stringResource(R.string.a11y_drink_days_caption),
        drinkDays.toString(),
        maxDrinkDays.toString(),
    )
    Column(modifier = modifier.semantics(mergeDescendants = true) { contentDescription = spoken }) {
        // LAYOUT HARDENING (v0.81.0 QA, eighth round) — see LimitBar for the full
        // rationale. This row is where the defect was first observed: the Greek and
        // Russian "N / M drinking days (last 7 days)" label is long enough to claim
        // the entire row, after which the unweighted [weekLabel] wrapped into a
        // second, right-aligned line ("24.6–30." / "6") and collided with the label.
        Row(Modifier.fillMaxWidth()) {
            Text(
                "$drinkDays / $maxDrinkDays ${stringResource(R.string.drink_days_label)}",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f).semantics { hideFromAccessibility() },
            )
            if (weekLabel.isNotEmpty()) {
                Text(
                    weekLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    // Mirrors LimitBar: a minimum gap, and a value that can never
                    // be broken across lines.
                    modifier = Modifier.padding(start = 8.dp).semantics { hideFromAccessibility() },
                    softWrap = false,
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { fraction },
            // Silent: its ProgressBarRangeInfo would otherwise merge into the row
            // above and add a bare percentage to the sentence.
            modifier = Modifier.fillMaxWidth().height(8.dp).semantics { hideFromAccessibility() },
            color = barColor,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
        )
    }
}

/**
 * Shows each failed write from [failures] as a snackbar in [host]:
 * "Something went wrong" over the technical reason, held for
 * [SnackbarDuration.Long]. The emitting side is `WriteFailures` in the
 * ui.screen package; its file header says why a write can fail and why the
 * stream is an event rather than a state.
 *
 * Collected in a [LaunchedEffect] keyed on both arguments, so a new ViewModel
 * or host restarts the collection. `showSnackbar` suspends until the snackbar
 * is gone, so two failures in a row are shown one after the other.
 *
 * @param failures The ViewModel's failure stream.
 * @param host     The screen's snackbar host, also passed to its Scaffold.
 */
@Composable
fun WriteFailureSnackbars(failures: Flow<String>, host: SnackbarHostState) {
    val title = stringResource(R.string.something_went_wrong)
    LaunchedEffect(failures, host) {
        failures.collect { reason ->
            host.showSnackbar(message = "$title\n$reason", duration = SnackbarDuration.Long)
        }
    }
}
