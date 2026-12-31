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
package de.godisch.potillus.ui.component

// =============================================================================
// Dialogs.kt – Modal dialogs shared across multiple screens
// =============================================================================
//
// CONTENTS:
//   AddEditEntryDialog   – Log or edit a consumption event (Today + Calendar + Drinks)
//   TimePickerDialog     – Time picker, clock face or typed (entry timestamp + day-change time)
//   AddEditDrinkDialog   – Create or edit a drink definition (Drinks screen)
//   ExportDateRangeDialog– Pick a from/to date range for CSV/PDF export (Settings)
//
// STATE HOISTING: all mutable dialog state lives INSIDE the composable via
//   `remember { mutableStateOf(…) }`. The parent only provides initial data
//   and callbacks, making dialogs stateless from the outside.
//
// TRAFFIC-LIGHT BULLET in AddEditEntryDialog:
//   When the caller passes a non-null [DrinkCapacity], the dialog shows a
//   coloured dot ([TrafficLightDot]) next to the grams preview. The dot
//   reflects how many more servings fit within the active limits for the
//   currently selected drink and volume. It recalculates automatically on
//   every recomposition triggered by a drink or volume change.
//
// SCROLLING: the content of every AlertDialog here that is taller than one field
//   carries `verticalScroll`. AlertDialog does not scroll by itself: it gives its
//   `text` slot the height that title and buttons leave over and cuts off the
//   rest. With large text, on a small display or in landscape that would hide the
//   note field and the grams preview, with no way to reach them.
//
// KEYBOARD: Tab leads out of every text field. Compose takes the key for itself in
//   a field that can hold several lines and types a tab character; only a field
//   with `singleLine = true` lets it through to the focus system. The number
//   fields are therefore single-line, and the note, which may wrap, carries
//   [moveFocusOnTab]. Shift+Tab needs no help: Compose binds nothing to it.
// =============================================================================

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material3.*
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import de.godisch.potillus.R
import de.godisch.potillus.domain.AlcoholCalculator
import de.godisch.potillus.domain.DayResolver
import de.godisch.potillus.domain.DrinkValidator
import de.godisch.potillus.domain.EntryDayOrigin
import de.godisch.potillus.domain.EntryEdit
import de.godisch.potillus.domain.EntryReading
import de.godisch.potillus.domain.EntrySheetDate
import de.godisch.potillus.domain.model.ConsumptionEntry
import de.godisch.potillus.domain.model.DrinkCapacity
import de.godisch.potillus.domain.model.DrinkCategory
import de.godisch.potillus.domain.model.DrinkDefinition
import de.godisch.potillus.l10n.compactDateFormatter
import de.godisch.potillus.l10n.fmt1
import de.godisch.potillus.l10n.fmtCount
import de.godisch.potillus.l10n.fmtPercent
import de.godisch.potillus.l10n.formattingLocale
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

// ════════════════════════════════════════════════════════════════════════════
// ADD / EDIT ENTRY DIALOG
// ════════════════════════════════════════════════════════════════════════════

/**
 * Modal dialog for logging a new consumption entry or editing an existing one.
 *
 * @param entry            Existing entry to edit, or null to create a new one.
 * @param drinks           Full drink catalogue for the dropdown.
 * @param preSelectedDrink Drink pre-selected when the dialog opens (e.g. from
 *                         the quick-bar tap or the DrinksScreen card tap).
 * @param capacity         Today's consumption context for the traffic-light dot.
 *                         Pass null (default) to suppress the indicator, and
 *                         always for an existing entry of today: the figures
 *                         contain it already.
 * @param useStatusSymbols When true, the traffic-light dot draws its accessible
 *                         glyph variant (cross / "1" / up-arrow) in addition to
 *                         the colour; forwarded to [TrafficLightDot.useSymbols].
 * @param onSave           Called with (drink, volumeMl, timestampMs, utcOffsetSeconds,
 *                         note) on confirm. The dialog composes the instant from
 *                         BOTH its fields, so the caller stores what the user saw.
 * @param onDismiss        Called when the user cancels or taps outside.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddEditEntryDialog(
    entry: ConsumptionEntry?,
    drinks: List<DrinkDefinition>,
    preSelectedDrink: DrinkDefinition? = null,
    capacity: DrinkCapacity? = null,
    useStatusSymbols: Boolean = false,
    /**
     * The logical day the dialog was opened ON — today's on the Today screen and
     * in the drinks list, the tapped cell's in the calendar, the entry's own when
     * editing. The dialog does NOT file the entry under it: the day follows from
     * the reading the two fields compose. What this is for is the note — when the
     * composed reading falls on another logical day, the dialog says which
     * ([R.string.entry_counts_toward]), because the entry then disappears from
     * the list it was made on and the user should not have to discover that
     * afterwards.
     */
    logicalDay: String,
    /**
     * Where the dialog was opened, which decides how the date follows a changed
     * time while the user has not touched it. See [EntrySheetDate].
     */
    origin: EntryDayOrigin,
    dayChangeHour: Int = 4,
    dayChangeMinute: Int = 0,
    onSave: (DrinkDefinition, Int, Long, Int, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val isEdit = entry != null
    val initDrink = preSelectedDrink
        ?: drinks.firstOrNull { it.id == entry?.drinkId }
        ?: drinks.firstOrNull()

    var selectedDrink by remember { mutableStateOf(initDrink) }
    var volumeText by remember { mutableStateOf(entry?.volumeMl?.toString() ?: initDrink?.volumeMl?.toString() ?: "") }
    var noteText by remember { mutableStateOf(entry?.note ?: "") }
    var drinkDropdownOpen by remember { mutableStateOf(false) }

    // Editing shows the time the entry RECORDS, not what its instant reads in the
    // device's present frame. The picker is then round-trip honest: the user sees
    // 23:30, confirms 23:30, and the row still says 23:30 afterwards — the save
    // below composes the instant in that same recorded frame for as long as the
    // date is left alone (see `composed`).
    val initReading = remember(entry, origin, logicalDay, dayChangeHour, dayChangeMinute) {
        entry?.let {
            val recorded = DayResolver.localDateTime(it.timestampMillis, it.utcOffsetSeconds)
            EntryReading(recorded.toLocalDate(), recorded.hour, recorded.minute)
        } ?: EntrySheetDate.initial(
            origin = origin,
            logicalDay = logicalDay,
            changeHour = dayChangeHour,
            changeMinute = dayChangeMinute,
            now = LocalDateTime.now(DayResolver.clock()),
        )
    }
    var date by remember { mutableStateOf(initReading.date) }
    var hour by remember { mutableIntStateOf(initReading.hour) }
    var minute by remember { mutableIntStateOf(initReading.minute) }
    // Once the user has picked a date, the follow-up falls silent for the rest of
    // the dialog. Without this they could not HOLD a date they had just chosen:
    // the next turn of the time wheel would take it away again.
    var dateTouched by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    var showDatePicker by remember { mutableStateOf(false) }

    // The reading the two fields compose, and everything that follows from it.
    // While an edit leaves the date alone the reading is a correction INSIDE the
    // entry's recorded frame and is composed there; otherwise it is a new
    // reading in the frame the user is in now. `EntrySheetDate.compose` keeps
    // instant and offset together either way — see there for what went wrong
    // when the dialog composed the one and attached the other.
    val reading = EntryReading(date, hour, minute)
    val composed = EntrySheetDate.compose(
        reading = reading,
        recordedOffsetSeconds = entry?.utcOffsetSeconds?.takeIf { date == initReading.date },
    )
    val timestampMillis = composed.timestampMillis
    val utcOffsetSeconds = composed.utcOffsetSeconds

    val volume = volumeText.toIntOrNull() ?: 0
    // The serving size an entry may record is the serving size a drink may have: one
    // constant, not a second copy of the numbers. A size outside it cannot be saved,
    // so the grams and the traffic light are not shown for it either.
    val volumeIsValid = volume in DrinkValidator.VOLUME_ML_RANGE
    // An edit that keeps the entry's drink keeps its recorded alcohol content
    // (EntryEdit), so the preview — and the traffic light fed from it — show
    // what saving will store, not the drink's current strength.
    val previewGrams = selectedDrink?.let {
        AlcoholCalculator.calculateGrams(volume, EntryEdit.alcoholPercent(entry, it))
    } ?: 0.0
    // A drink cannot be had in the future. The date picker offers no day after
    // today, but a time later today, or a time before the day-change boundary that
    // the calendar puts on the next day, can still lie ahead.
    val liesAhead = EntrySheetDate.liesAhead(
        composed = composed,
        nowMillis = DayResolver.clock().millis(),
        untouched = isEdit && reading == initReading,
    )
    val canSave = selectedDrink != null &&
        volumeIsValid &&
        !liesAhead
    // Per-app locale for the figures shown here (see l10n/NumberFormat.kt).
    val locale = LocalContext.current.formattingLocale()

    // Whether the reading falls on another logical day than the one the dialog was
    // opened on.
    val belongsElsewhere = DayResolver.logicalDayDiffers(
        timestampMillis = timestampMillis,
        utcOffsetSeconds = utcOffsetSeconds,
        changeHour = dayChangeHour,
        changeMinute = dayChangeMinute,
        logicalDay = logicalDay,
    )

    // Traffic-light: recalculated on every recomposition caused by selectedDrink
    // or volumeText change (both are state variables → Compose recomposes automatically).
    // Shown only when capacity is provided AND a drink is selected AND the volume is
    // valid AND the entry stays on the day the dialog was opened on: capacity holds
    // TODAY's figures, and a dot answering the wrong day's question is worse than
    // none. The calendar passes no capacity for the same reason.
    val trafficLight = if (capacity != null && selectedDrink != null && volumeIsValid && !belongsElsewhere) {
        AlcoholCalculator.trafficLight(
            gramsPerDrink = previewGrams,
            todayGrams = capacity.todayGrams,
            dailyLimitGrams = capacity.dailyLimitGrams,
            weeklyTotalGrams = capacity.weeklyTotalGrams,
            weeklyLimitGrams = capacity.weeklyLimitGrams,
            drinkDaysThisWeek = capacity.drinkDaysThisWeek,
            maxDrinkDaysPerWeek = capacity.maxDrinkDaysPerWeek,
        )
    } else {
        null
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isEdit) stringResource(R.string.edit_entry) else stringResource(R.string.add_entry)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // ── Drink picker ──────────────────────────────────────────────
                ExposedDropdownMenuBox(
                    expanded = drinkDropdownOpen,
                    onExpandedChange = { drinkDropdownOpen = it },
                ) {
                    OutlinedTextField(
                        value = selectedDrink?.name ?: stringResource(R.string.select_drink),
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(R.string.drink)) },
                        // The icon is decoration here: it repeats the category of a
                        // drink whose name follows, and being a leading icon it
                        // arrived FIRST — "Rum. Spirits." before the field had said
                        // what it is. The list below still names the category for
                        // each choice.
                        leadingIcon = selectedDrink?.let {
                            { DrinkCategoryIcon(it.category, Modifier.semantics { hideFromAccessibility() }) }
                        },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = drinkDropdownOpen) },
                        modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
                    )
                    ExposedDropdownMenu(
                        expanded = drinkDropdownOpen,
                        onDismissRequest = { drinkDropdownOpen = false },
                    ) {
                        drinks.forEach { drink ->
                            DropdownMenuItem(
                                leadingIcon = { DrinkCategoryIcon(drink.category) },
                                text = {
                                    Column {
                                        Text(drink.name, style = MaterialTheme.typography.bodyMedium)
                                        Text(
                                            "${drink.volumeMl.fmtCount(locale)} ml · ${drink.alcoholPercent.fmtPercent(locale)} %",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                },
                                onClick = {
                                    selectedDrink = drink
                                    volumeText = drink.volumeMl.toString()
                                    drinkDropdownOpen = false
                                },
                            )
                        }
                    }
                }

                // ── Volume ────────────────────────────────────────────────────
                OutlinedTextField(
                    value = volumeText,
                    onValueChange = { volumeText = it.filter { c -> c.isDigit() } },
                    // The unit is IN the label. A "ml" suffix beside the field would
                    // be its own node and reach a reader as two letters trailing the
                    // field name.
                    //
                    // Not a separate spoken description: a Material text field reads
                    // as VALUE, ROLE, LABEL, and a contentDescription is added to
                    // that rather than replacing it — which said the field's name
                    // twice. The order is the framework's; `clearAndSetSemantics`
                    // would take it back, and with it the editable text and the set
                    // action that make the field usable at all.
                    label = { Text(stringResource(R.string.volume_ml_unit)) },
                    // One line, for the Tab key too: see KEYBOARD in the file header.
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = volumeText.isNotEmpty() &&
                        (volumeText.toIntOrNull() ?: 0) !in DrinkValidator.VOLUME_ML_RANGE,
                    modifier = Modifier.fillMaxWidth(),
                )

                // ── Date and time ─────────────────────────────────────────────
                // TWO CONTROLS, NOT ONE. A combined picker cannot say WHICH half
                // the user turned, and the whole follow-up rule below hangs on
                // that difference. Each opens the Material 3 dialog for its own
                // half — the same interaction as setting an alarm.
                //
                // Each caption and its button were two stops for a screen reader —
                // "Time", swipe, "19:51, button" — with nothing tying the second
                // to the first. The button carries both, because the button is
                // what a reader acts on; the caption beside it falls silent.
                val dateLabel = date.format(
                    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale),
                )
                val spokenDate = stringResource(
                    R.string.a11y_caption_value,
                    stringResource(R.string.date),
                    dateLabel,
                )
                // A FlowRow: with large text the button moves below its caption
                // rather than breaking the date in the middle.
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Default.CalendarMonth, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(
                            stringResource(R.string.date),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.semantics { hideFromAccessibility() },
                        )
                    }
                    OutlinedButton(
                        onClick = { showDatePicker = true },
                        modifier = Modifier.semantics { contentDescription = spokenDate },
                    ) {
                        Text(dateLabel, modifier = Modifier.semantics { hideFromAccessibility() })
                    }
                }

                val spokenTime = stringResource(
                    R.string.a11y_caption_value,
                    stringResource(R.string.time),
                    "%02d:%02d".format(hour, minute),
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Default.AccessTime, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(
                            stringResource(R.string.time),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.semantics { hideFromAccessibility() },
                        )
                    }
                    OutlinedButton(
                        onClick = { showTimePicker = true },
                        modifier = Modifier.semantics { contentDescription = spokenTime },
                    ) {
                        // Hidden, not cleared: a description on the button is read
                        // IN ADDITION to the text inside it, so the time arrived
                        // twice — once in the sentence, once on its own.
                        Text(
                            "%02d:%02d".format(hour, minute),
                            modifier = Modifier.semantics { hideFromAccessibility() },
                        )
                    }
                }

                // The note: one condition, no special cases. Adding, editing,
                // typing a time, picking a date, arriving from the calendar — all
                // of them end in a reading and a day the dialog was opened on, and
                // `belongsElsewhere` compares the two. The entry is not wrong
                // when they part company, so there is no warning colour, no symbol
                // and nothing blocking the save.
                val countsToward: String? = DayResolver
                    .resolve(timestampMillis, utcOffsetSeconds, dayChangeHour, dayChangeMinute)
                    .takeIf { belongsElsewhere }
                    ?.let {
                        LocalDate.parse(it).format(
                            DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale),
                        )
                    }
                if (countsToward != null) {
                    // A NODE OF ITS OWN, not folded into either button's
                    // description: two controls can bring the note up, and a
                    // sentence attached to one of them would be missed from the
                    // other. `Polite` makes a screen reader announce its
                    // appearance without dragging the focus off the picker the
                    // user is in the middle of.
                    Text(
                        stringResource(R.string.entry_counts_toward, countsToward),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                if (liesAhead) {
                    // This one does block the save, so it says why, in the colour of
                    // an error. A node of its own for the reason given above.
                    Text(
                        stringResource(R.string.entry_in_future),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }

                // ── Note ──────────────────────────────────────────────────────
                OutlinedTextField(
                    value = noteText,
                    onValueChange = { noteText = it },
                    label = { Text(stringResource(R.string.note)) },
                    maxLines = 2,
                    modifier = Modifier.fillMaxWidth().moveFocusOnTab(LocalFocusManager.current),
                )

                // ── Grams preview + traffic-light dot ─────────────────────────
                // Shown only when a drink is selected and the volume is valid.
                if (selectedDrink != null && volumeIsValid) {
                    // The figure and the dot were two stops: "11.0 g pure alcohol",
                    // swipe, "Within your limits" — the status arriving with nothing
                    // to attach it to. One sentence states what the row shows: the
                    // amount, and how it stands against the limit.
                    val previewText = "\u2248 ${previewGrams.fmt1(locale)} ${stringResource(R.string.pure_alcohol)}"
                    val spokenPreview = trafficLight?.let {
                        stringResource(R.string.a11y_caption_value, previewText, it.displayLabel())
                    } ?: previewText
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = MaterialTheme.shapes.small,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                                .semantics(mergeDescendants = true) { contentDescription = spokenPreview },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                previewText,
                                style = MaterialTheme.typography.bodyMedium,
                                // Hidden, not cleared: a parent's description is read
                                // IN ADDITION to its children.
                                modifier = Modifier.weight(1f).semantics { hideFromAccessibility() },
                            )
                            // Traffic-light dot: appears once a drink is selected and
                            // capacity data is available. Updates on every recomposition
                            // (i.e. whenever selectedDrink or volumeText changes).
                            if (trafficLight != null) {
                                TrafficLightDot(
                                    light = trafficLight,
                                    modifier = Modifier.padding(start = 4.dp)
                                        .semantics { hideFromAccessibility() },
                                    useSymbols = useStatusSymbols,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val drink = selectedDrink ?: return@TextButton
                    val vol = volumeText.toIntOrNull()?.takeIf { it > 0 } ?: return@TextButton
                    // BOTH fields, composed here: the dialog hands over the whole
                    // reading, and the day follows from it.
                    onSave(drink, vol, timestampMillis, utcOffsetSeconds, noteText.trim())
                },
                enabled = canSave,
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )

    // Time picker, opened by tapping the HH:MM field above.
    if (showTimePicker) {
        TimePickerDialog(
            title = stringResource(R.string.time),
            initialHour = hour,
            initialMinute = minute,
            onConfirm = { h, m ->
                hour = h
                minute = m
                // The date follows the time, until the user picks one themselves.
                if (!dateTouched) {
                    EntrySheetDate.followUp(
                        origin = origin,
                        logicalDay = logicalDay,
                        changeHour = dayChangeHour,
                        changeMinute = dayChangeMinute,
                        hour = h,
                        minute = m,
                        now = LocalDateTime.now(DayResolver.clock()),
                    )?.let { date = it }
                }
                showTimePicker = false
            },
            onDismiss = { showTimePicker = false },
        )
    }

    // Calendar-style date picker, opened by tapping the date field above.
    if (showDatePicker) {
        EntryDatePickerDialog(
            initialDate = date,
            onConfirm = { picked ->
                date = picked
                // From here on the date is the user's. See `dateTouched`.
                dateTouched = true
                showDatePicker = false
            },
            onDismiss = { showDatePicker = false },
        )
    }
}

/**
 * Modal dialog hosting the Material 3 [DatePicker], for the entry sheet's date.
 *
 * SELECTABLE UP TO TODAY, DISPLAYED WITHOUT LIMIT. A drink cannot be had in the
 * future, so the picker refuses to offer one. It does NOT clamp what it is
 * SHOWN: an entry whose timestamp already lies ahead — versions before 0.86.0
 * could write one — must not be moved merely by opening it, and the calendar
 * follow-up legitimately puts a time before the day-change boundary on tomorrow's
 * date. Both are at most a day out, both follow from rules the user just applied,
 * and a warning about either would be a warning about what they themselves set.
 *
 * The bound is read in the DEVICE zone, like every other "today" on this screen.
 *
 * @param initialDate The date the picker opens on; shown even when it is beyond
 *                    the selectable bound.
 * @param onConfirm   The date the user picked.
 * @param onDismiss   Cancelled or tapped outside.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EntryDatePickerDialog(
    initialDate: LocalDate,
    onConfirm: (LocalDate) -> Unit,
    onDismiss: () -> Unit,
) {
    val today = LocalDate.now(DayResolver.clock())
    val selectable = remember(today) {
        object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long): Boolean =
                !Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneOffset.UTC).toLocalDate().isAfter(today)

            override fun isSelectableYear(year: Int): Boolean = year <= today.year
        }
    }
    // The picker works in UTC milliseconds throughout — that is its contract, not
    // a frame it reads the date in. A date goes in as its own midnight UTC and
    // comes back the same way; converting through the device zone here would move
    // it by a day for anyone east or west of Greenwich.
    val state = rememberDatePickerState(
        initialSelectedDateMillis = initialDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        selectableDates = selectable,
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.date)) },
        text = { DatePicker(state = state, modifier = Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            TextButton(
                onClick = {
                    state.selectedDateMillis?.let {
                        onConfirm(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate())
                    }
                },
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

// ════════════════════════════════════════════════════════════════════════════
// MESSAGE DIALOG
// ════════════════════════════════════════════════════════════════════════════

/**
 * A message that stays until the user closes it.
 *
 * WHY NOT A TOAST OR A BANNER THAT LEAVES BY ITSELF
 *   The messages shown here report the outcome of something the user started, some
 *   in two sentences, some with a technical reason meant for a bug report. How long
 *   that takes to read depends on the reader, and on whether a screen reader is
 *   reading it out (WCAG 2.2.1). iOS shows the same messages in an alert.
 *
 * The text is selectable, so a reason or an address can be copied.
 *
 * @param title     What happened, in a few words.
 * @param message   The message.
 * @param onDismiss Invoked by the button and by every other way out.
 */
@Composable
fun MessageDialog(title: String, message: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            SelectionContainer(Modifier.verticalScroll(rememberScrollState())) { Text(message) }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
    )
}

// ════════════════════════════════════════════════════════════════════════════
// TIME PICKER DIALOG
// ════════════════════════════════════════════════════════════════════════════

/**
 * Modal dialog hosting the Material 3 clock-style [TimePicker] — the same
 * interaction users know from setting an alarm — with a button that swaps the
 * clock face for two number fields ([TimeInput]).
 *
 * Shared by [AddEditEntryDialog] (entry timestamp) and the Settings screen
 * (day-change time), so the time-entry experience is identical everywhere and
 * the picker logic lives in exactly one place.
 *
 * WHY a clock picker instead of two HH/MM dropdowns?
 *   The dropdowns required two separate taps-and-scrolls and felt unlike the
 *   rest of Android. The clock picker is faster and more familiar.
 *
 * WHY the number fields as well?
 *   A tap on the clock face snaps to five minutes, and any other minute takes a
 *   careful drag. Typing four digits is quicker for a time that is known, and it
 *   is the only way in that asks for no aim at all.
 *
 * BOTH INPUTS EDIT ONE [TimePickerState], so the time survives the swap in either
 * direction. The fields can hold a number that is no time ("77"); `hour` and
 * `minute` then keep the last valid reading, and "Save" is disabled so that this
 * reading is not stored in place of what the field shows. Going back to the clock
 * drops the invalid number, because the clock has no way to show or correct it.
 *
 * The clock is forced to 24-hour mode (`is24Hour = true`) for consistency with
 * the rest of the app.
 *
 * @param title         Dialog title (e.g. the localised "Time" or "Day change time").
 * @param initialHour   Pre-selected hour (0–23).
 * @param initialMinute Pre-selected minute (0–59).
 * @param onConfirm     Called with the chosen (hour, minute) when the user confirms.
 * @param onDismiss     Called when the user cancels or taps outside.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimePickerDialog(
    title: String,
    initialHour: Int,
    initialMinute: Int,
    onConfirm: (Int, Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val state = rememberTimePickerState(initialHour, initialMinute, is24Hour = true)
    // Saveable like the picker state itself, so a rotation keeps the chosen input.
    var typing by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            // Dragging the clock hand does not scroll: the clock face sits deeper in
            // the tree, sees the gesture first and consumes it.
            val scrolling = Modifier.verticalScroll(rememberScrollState())
            if (typing) {
                TimeInput(state = state, modifier = scrolling)
            } else {
                TimePicker(state = state, modifier = scrolling)
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(state.hour, state.minute) },
                enabled = state.isInputValid,
            ) { Text(stringResource(R.string.save)) }
        },
        // The swap button shares this slot because AlertDialog has no third one. The
        // dialog lays its buttons out from the trailing edge inwards, one by one, so
        // the button written last here stands first on screen, where Material's own
        // time dialog has it. With large text the row wraps and nothing is cut off.
        // Material brings the icon and its translated description.
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            TimePickerDialogDefaults.DisplayModeToggle(
                onDisplayModeChange = {
                    // Overwrites an invalid number with the last valid reading.
                    state.hourInput = state.hour
                    state.minuteInput = state.minute
                    typing = !typing
                },
                displayMode = if (typing) TimePickerDisplayMode.Input else TimePickerDisplayMode.Picker,
            )
        },
    )
}

// ════════════════════════════════════════════════════════════════════════════
// ADD / EDIT DRINK DIALOG
// ════════════════════════════════════════════════════════════════════════════

/**
 * Modal dialog for creating a new drink definition or editing an existing one.
 *
 * Validates all three numeric fields inline and disables the Save button until
 * all inputs are valid. A live alcohol-gram preview updates as the user types
 * to give immediate feedback on the formula `V × (ABV / 100) × 0.789 g/ml`.
 *
 * WHY inline validation (not submit-time)?
 *   Showing red error text while the user is still typing can feel aggressive,
 *   but here the preview grams serve as a positive signal — the user can see the
 *   effect of their input without submitting. The Save button is simply greyed
 *   out until all fields pass; no explicit error label is shown while typing.
 *
 * @param drink      Existing [DrinkDefinition] to edit, or `null` to create a new one.
 *                   When non-null, the form fields are pre-filled with the existing values.
 * @param onSave     Called with the validated (name, volumeMl, alcoholPercent, category) when
 *                   the user confirms. Validation errors are delegated to [DrinksViewModel]
 *                   which emits a [DrinksEvent.ValidationError] if a server-side guard fires.
 * @param onDismiss  Called when the user cancels or taps outside the dialog.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddEditDrinkDialog(
    drink: DrinkDefinition?,
    onSave: (name: String, volumeMl: Int, alcoholPercent: Double, category: DrinkCategory) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(drink?.name ?: "") }
    var volText by remember { mutableStateOf(drink?.volumeMl?.toString() ?: "") }
    var pctText by remember { mutableStateOf(drink?.alcoholPercent?.toString() ?: "") }
    var category by remember { mutableStateOf(drink?.category ?: DrinkCategory.OTHER) }
    var catExpanded by remember { mutableStateOf(false) }

    val volume = volText.toIntOrNull()
    val percent = pctText.toDoubleOrNull()

    // One source of truth, shared with DrinksViewModel: the Save button is never
    // enabled for input the ViewModel would then reject.
    val volumeValid = volume != null && volume in DrinkValidator.VOLUME_ML_RANGE
    val percentValid = percent != null && percent in DrinkValidator.ALCOHOL_PERCENT_RANGE
    val canSave = volume != null &&
        percent != null &&
        DrinkValidator.isValid(name, volume, percent)

    val previewGrams = if (volume != null && percent != null && volumeValid && percentValid) {
        AlcoholCalculator.calculateGrams(volume, percent)
    } else {
        null
    }
    // Per-app locale for the gram preview (see l10n/NumberFormat.kt).
    val locale = LocalContext.current.formattingLocale()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (drink != null) stringResource(R.string.edit_drink) else stringResource(R.string.add_drink)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.drink_name)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    // Same convention as the volume and alcohol fields: the field
                    // turns red, no supporting text. A too-long name now disables
                    // Save, so the user must be able to see which field is at
                    // fault. Only flagged once something was typed, so an empty
                    // dialog does not open in an alarming state.
                    isError = name.isNotEmpty() &&
                        name.trim().length > DrinkValidator.MAX_NAME_LENGTH,
                )
                OutlinedTextField(
                    value = volText,
                    onValueChange = { volText = it.filter { c -> c.isDigit() } },
                    label = { Text(stringResource(R.string.volume_ml)) },
                    suffix = { Text("ml") },
                    singleLine = true,
                    isError = volText.isNotEmpty() && !volumeValid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = pctText,
                    onValueChange = { pctText = it.replace(',', '.') },
                    label = { Text(stringResource(R.string.alcohol_percent)) },
                    suffix = { Text("Vol.-%") },
                    singleLine = true,
                    isError = pctText.isNotEmpty() && !percentValid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
                ExposedDropdownMenuBox(expanded = catExpanded, onExpandedChange = { catExpanded = it }) {
                    OutlinedTextField(
                        value = category.displayLabel(),
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(R.string.category)) },
                        // Silent: the icon's accessible name IS the category label,
                        // and the field's value is that same word — so the category
                        // arrived twice, once from the icon and once from the value
                        // beside it. It keeps its name wherever it stands without
                        // the word next to it, as in the drinks list.
                        leadingIcon = { DrinkCategoryIcon(category, Modifier.semantics { hideFromAccessibility() }) },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = catExpanded) },
                        modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
                    )
                    ExposedDropdownMenu(expanded = catExpanded, onDismissRequest = { catExpanded = false }) {
                        DrinkCategory.entries.forEach { cat ->
                            DropdownMenuItem(
                                // Silent for the same reason: the row's text is the
                                // category label, which is also the icon's name.
                                leadingIcon = { DrinkCategoryIcon(cat, Modifier.semantics { hideFromAccessibility() }) },
                                text = { Text(cat.displayLabel()) },
                                onClick = {
                                    category = cat
                                    catExpanded = false
                                },
                            )
                        }
                    }
                }
                if (previewGrams != null) {
                    Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.small) {
                        Text(
                            "≈ ${previewGrams.fmt1(locale)} ${stringResource(R.string.pure_alcohol)}",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(12.dp, 8.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    // No `!!`: re-read the nullable parse results into locals and
                    // bail out defensively. `enabled = canSave` already guarantees
                    // they are non-null when this runs, but expressing the guard
                    // in code (instead of a not-null assertion) keeps the button
                    // crash-free even if the canSave condition is ever refactored.
                    val v = volume ?: return@TextButton
                    val p = percent ?: return@TextButton
                    onSave(name.trim(), v, p, category)
                },
                enabled = canSave,
            ) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

// ════════════════════════════════════════════════════════════════════════════
// EXPORT DATE-RANGE DIALOG
// ════════════════════════════════════════════════════════════════════════════

/**
 * Writes the selected dates above the calendar in the app's compact form.
 *
 * Material asks its formatter for three texts: the month above each calendar page,
 * the selected date, and the same date for the screen reader. Only the second is
 * changed. Its default skeleton names the month and does not shorten a short one,
 * so German reads "1. Juni 2026", and two such dates do not fit side by side. The
 * spoken date keeps weekday and month in full, since it takes no room.
 *
 * @param delegate Material's own formatter, which keeps the other two texts.
 */
internal class CompactDatePickerFormatter(
    private val delegate: DatePickerFormatter = DatePickerDefaults.dateFormatter(),
) : DatePickerFormatter by delegate {

    /**
     * Formats [dateMillis], midnight UTC of the selected day, or returns `null`
     * while no day is selected; Material then shows its placeholder.
     */
    override fun formatDate(dateMillis: Long?, locale: CalendarLocale, forContentDescription: Boolean): String? {
        if (dateMillis == null || forContentDescription) {
            return delegate.formatDate(dateMillis, locale, forContentDescription)
        }
        // The picker counts in UTC, so the day is read in UTC as well.
        return Instant.ofEpochMilli(dateMillis)
            .atZone(ZoneOffset.UTC)
            .toLocalDate()
            .format(compactDateFormatter(locale))
    }
}

/**
 * Full-screen date-range picker dialog for selecting the export period.
 *
 * Uses Material 3's [DateRangePicker] which shows both a start and end date
 * on one calendar view. The dialog fills the screen
 * ([DialogProperties.usePlatformDefaultWidth = false]) because the range
 * picker needs the full width to render both months legibly.
 *
 * Pre-filled with [initialFrom] (the "Statistik ab" date) and [initialTo]
 * (today's logical date). Future dates are blocked via [SelectableDates].
 *
 * @param initialFrom  ISO-8601 start date for pre-fill ("YYYY-MM-DD").
 * @param initialTo    ISO-8601 end date for pre-fill (today).
 * @param onConfirm    Called with (from, to) ISO-8601 strings on confirm.
 *                     Enabled only when both start and end are selected.
 * @param onDismiss    Called on cancel / outside tap.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportDateRangeDialog(
    initialFrom: String,
    initialTo: String,
    onConfirm: (from: String, to: String) -> Unit,
    onDismiss: () -> Unit,
) {
    // Convert ISO-8601 strings to UTC epoch-ms for the picker state.
    // The DateRangePicker operates in UTC, so we parse at UTC midnight.
    /** Parses an ISO-8601 "YYYY-MM-DD" string to UTC-midnight epoch-ms, or `null` if unparseable. */
    fun String.toUtcMillis(): Long? = runCatching {
        java.time.LocalDate.parse(this)
            .atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    }.getOrNull()

    /** Formats a UTC epoch-ms value back to an ISO-8601 "YYYY-MM-DD" string. */
    fun Long.toDateString(): String = java.time.Instant.ofEpochMilli(this)
        .atZone(ZoneOffset.UTC)
        .toLocalDate()
        .toString() // ISO-8601 "YYYY-MM-DD"

    val todayMillis = initialTo.toUtcMillis() ?: System.currentTimeMillis()

    val pickerState = rememberDateRangePickerState(
        initialSelectedStartDateMillis = initialFrom.toUtcMillis(),
        initialSelectedEndDateMillis = initialTo.toUtcMillis(),
        // Prevent selecting future dates: any day after today is greyed out
        selectableDates = object : SelectableDates {
            /** Allows only days up to and including today (no future dates). */
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= todayMillis
        },
    )

    val canConfirm = pickerState.selectedStartDateMillis != null &&
        pickerState.selectedEndDateMillis != null

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.surface,
            shape = MaterialTheme.shapes.extraLarge,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // The DateRangePicker takes all available height via weight(1f),
                // with the button row pinned to the bottom.
                //
                // The headline is Material's own, with two changes: the compact
                // dates, and `titleMedium` in place of `titleLarge`. A phone 360 dp
                // wide leaves 224 dp between the indent and the pencil button. At
                // 22 sp not even "01.06.2026 - 30.12.2026" fits in there. The
                // paddings repeat Material's, which are private to the library, and
                // keep the headline under the title.
                val dateFormatter = remember { CompactDatePickerFormatter() }
                DateRangePicker(
                    state = pickerState,
                    modifier = Modifier.weight(1f),
                    dateFormatter = dateFormatter,
                    headline = {
                        ProvideTextStyle(MaterialTheme.typography.titleMedium) {
                            DateRangePickerDefaults.DateRangePickerHeadline(
                                selectedStartDateMillis = pickerState.selectedStartDateMillis,
                                selectedEndDateMillis = pickerState.selectedEndDateMillis,
                                displayMode = pickerState.displayMode,
                                dateFormatter = dateFormatter,
                                modifier = Modifier.padding(start = 64.dp, end = 12.dp, bottom = 12.dp),
                            )
                        }
                    },
                )

                HorizontalDivider()

                // A FlowRow: with large text the second button moves to a line of its
                // own rather than breaking its word.
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.cancel))
                    }
                    Button(
                        onClick = {
                            // No `!!`: same defensive-guard pattern as the drink
                            // editor's save button — `enabled = canConfirm` makes
                            // the nulls unreachable, the elvis-return keeps that
                            // true under future refactorings.
                            val start = pickerState.selectedStartDateMillis ?: return@Button
                            val end = pickerState.selectedEndDateMillis ?: return@Button
                            onConfirm(start.toDateString(), end.toDateString())
                        },
                        enabled = canConfirm,
                    ) {
                        Text(stringResource(R.string.backup_export))
                    }
                }
            }
        }
    }
}

/**
 * Makes Tab move the focus to the next control in a text field that may wrap.
 *
 * For the reason see KEYBOARD in the file header. The key is caught in the preview
 * phase, before the field sees it. A tab character cannot be typed into such a
 * field, which nobody misses in a note.
 *
 * @param focusManager The manager of the DIALOG: a dialog is a window of its own
 *                     with a focus system of its own, so it has to be read inside
 *                     the dialog's content.
 */
private fun Modifier.moveFocusOnTab(focusManager: FocusManager): Modifier =
    onPreviewKeyEvent { event ->
        val isTab = event.key == Key.Tab && !event.isShiftPressed && event.type == KeyEventType.KeyDown
        if (isTab) focusManager.moveFocus(FocusDirection.Next)
        isTab
    }
