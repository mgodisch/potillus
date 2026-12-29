// vim: set et ts=4:
// =============================================================================
// Libellus Potionis - Privacy-Friendly Alcohol Tracker
// Copyright (c) 2026 Martin A. Godisch <martin@godisch.de>
// =============================================================================
//
// This program is free software: you can redistribute it and/or modify it under
// the terms of the GNU General Public License as published by the Free Software
// Foundation, either version 3 of the License, or (at your option) any later
// version.
//
// This program is distributed in the hope that it will be useful, but WITHOUT
// ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
// FOR A PARTICULAR PURPOSE.  See the GNU General Public License for more
// details.
//
// You should have received a copy of the GNU General Public License along with
// this program.  If not, see <https://www.gnu.org/licenses/>.
//
// In addition, as permitted by section 7 of the GNU General Public License,
// this program may carry additional permissions; any such permissions that
// apply to it are stated in the accompanying COPYING.md file.
//
// =============================================================================

import PotillusKit
import SwiftUI

// =============================================================================
// CalendarScreen.swift – a month at a glance
// =============================================================================
//
// Layout only. The grid's arithmetic — how many blank cells precede the first of
// the month, in which order the weekdays run — lives in `MonthGrid`, where it is
// tested. That is deliberate: an off-by-one there shifts every date onto the
// wrong weekday and nothing crashes.
// =============================================================================

struct CalendarScreen: View {

    // Not `private`: the year heat-map lives in an extension in
    // CalendarScreenYear.swift, and `private` reaches only as far as the file
    // its declaration sits in. Exactly the three members that extension needs
    // are internal; everything else on this view stays private, as StatsScreen
    // does for StatsScreenExport.
    @Environment(\.appLocale) var locale

    /// Observed so a return from the background reloads at once (below).
    @Environment(\.scenePhase) private var scenePhase

    /// Read for the selected day's tint only: the wash that reads clearly on
    /// white needs to be stronger against the dark theme's near-black surface.
    @Environment(\.colorScheme) var colorScheme

    /// Decides the shape of today's marker; see `todayRing`.
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    @State var model: CalendarModel

    /// The entry being edited, if any — drives the edit sheet (UI parity with
    /// Android's calendar edit action).
    @State private var editingEntry: ConsumptionEntry?

    /// The entry a delete gesture is asking to remove, if any. Set by the swipe or
    /// the edit-mode badge, cleared by the confirmation alert; the calendar never
    /// deleted an entry without a dialog on Android (`delete_confirm`), and now iOS
    /// does not either. See `pendingDeletion` on the Today screen for the full
    /// rationale — this is the same guard on the same kind of record.
    @State private var pendingDeletion: ConsumptionEntry?

    /// Set while the "+" sheet is open, logging onto the selected day.
    @State private var isLogging = false

    /// The day list's edit mode, owned here and injected into the List so the
    /// localized `EditToggleButton` can drive it (see that file: the stock
    /// `EditButton` titles itself in the SYSTEM language, not the app's).
    @State private var editMode: EditMode = .inactive

    /// Kept so the overflow menu's Settings sheet can be built.
    private let environment: AppEnvironment

    init(environment: AppEnvironment) {
        self.environment = environment
        _model = State(initialValue: CalendarModel(
            entries: environment.entries, drinks: environment.drinks,
            preferences: environment.preferences,
            clock: environment.clock
        ))
    }

    private let columns = Array(repeating: GridItem(.flexible(), spacing: 4), count: 7)

    var body: some View {
        NavigationStack {
            // A `List`, not a `ScrollView`: the day's entries need `.onDelete` for
            // the swipe and the edit-mode badge, and those live only in a List's
            // `ForEach`. The month — header, weekday row, grid — rides along as a
            // Section whose separators are hidden and whose insets are zeroed, so it
            // keeps the edge-to-edge look it had in the ScrollView (each of those
            // views carries its own `.padding(.horizontal)`).
            List {
                Section {
                    if model.state.viewMode == .month {
                        monthHeader
                        weekdayHeader
                        grid
                    } else {
                        yearHeader
                        yearGrid
                        yearLegend
                    }
                }
                .listRowInsets(EdgeInsets())
                .listRowSeparator(.hidden)
                .listRowBackground(Color.clear)

                if model.state.selectedDate != nil { selectedDay }
            }
            .listStyle(.plain)
            .navigationTitle(Loc.string("Calendar", locale: locale))
            .appOverflowMenu(environment: environment)
            .toolbar {
                // Month ⇄ year, the counterpart of Android's text button in the
                // same corner. Leading, so it cannot displace the "+" and edit
                // items that the other screens carry on the trailing side and
                // that appear and vanish with the selection.
                ToolbarItem(placement: .topBarLeading) {
                    Button {
                        Task { await model.toggleViewMode() }
                    } label: {
                        Text(Loc.string(
                            model.state.viewMode == .month ? "Year" : "Month",
                            locale: locale
                        ))
                    }
                }
                // The counterpart of Android's floating action button, which is
                // likewise shown only once a day is picked: without a selection
                // there is no day to book onto, and a "+" that asks "which day?"
                // after being tapped is a worse question than one that waits to be
                // asked. It sits top trailing beside the overflow menu rather
                // than floating over the grid.
                //
                // `.topBarTrailing`, not `.primaryAction`: the overflow menu and
                // the other screens' toolbar items all declare that placement,
                // and SwiftUI orders items WITHIN one placement by the order of
                // their toolbar blocks. Mixing the two makes it two groups, which
                // SwiftUI is free to arrange on its own — on the calendar it put
                // the overflow menu leftmost while Drinks and Today read
                // "+ / edit / overflow" (0.85.0 QA round, found on device).
                if model.state.selectedDate != nil {
                    ToolbarItem(placement: .topBarTrailing) {
                        Button {
                            isLogging = true
                        } label: {
                            Label(Loc.string("Add Entry", locale: locale), systemImage: "plus")
                        }
                        .disabled(model.state.drinks.isEmpty)
                    }
                }
                // Edit mode for the day's entries, the visible delete path that
                // replaces the per-row trash icon. Shown only when the selected day
                // actually has entries to act on; localized via EditToggleButton
                // (0.84.0 QA round).
                if !model.state.selectedEntries.isEmpty {
                    ToolbarItem(placement: .topBarTrailing) {
                        EditToggleButton(
                            editMode: $editMode,
                            locale: locale,
                            editLabel: Loc.string("Edit this day’s entries", locale: locale)
                        )
                    }
                }
            }
            // Feed the List the edit mode the toggle drives (see
            // EditToggleButton) — and leave edit mode whenever the day's entry
            // list empties, which here happens not only on the last delete but
            // also when the user taps a different, empty day: the toggle is
            // hidden then, and a stale `.active` would badge the next day's rows
            // with no Done button in sight.
            .environment(\.editMode, $editMode)
            .onChange(of: model.state.selectedEntries.isEmpty) { _, empty in
                if empty { editMode = .inactive }
            }
            .sheet(isPresented: $isLogging) {
                EntrySheet(
                    drinks: model.state.drinks,
                    // No "last used" preselection here: on Today that guesses well
                    // because the user is logging what they just drank. Recording a
                    // past day is a different act — the drink is remembered, not
                    // repeated — so the sheet opens unbiased.
                    preselected: nil,
                    // The instant the sheet offers, and Android's dialog too: now.
                    // It is only a starting point: the sheet offers the tapped day
                    // at 20:00 and keeps the entry there while the user turns the
                    // time wheel, and the day it ends up on follows from the
                    // reading it composes.
                    now: environment.clock.now(),
                    // capacity: omitted, so the sheet hides the capacity dot. Its
                    // figures — today's grams, this week's total, this week's
                    // drinking days — are all about TODAY, and this entry is not.
                    // A dot answering the wrong day's question is worse than none.
                    logicalDay: model.state.selectedDate ?? model.state.today,
                    origin: .calendar,
                    dayChangeHour: model.state.dayChangeHour,
                    dayChangeMinute: model.state.dayChangeMinute
                ) { drink, volume, millis, offset, note in
                    await model.addEntry(
                        drink: drink, volumeMl: volume,
                        timestampMillis: millis, utcOffsetSeconds: offset, note: note
                    )
                    return model.writeFailure == nil
                }
                .modifier(writeFailureAlert(isActive: true))
            }
            // The edit sheet, moved here from the selected-day block: it now hangs
            // off the List rather than the VStack that block used to be. The whole
            // catalogue with the entry's drink preselected, as Android's calendar
            // edit offers (v0.86.0; until then a one-element catalogue kept the
            // drink fixed).
            .sheet(item: $editingEntry) { entry in
                EntrySheet(
                    drinks: model.state.drinks,
                    preselected: model.state.drinks.first { $0.id == entry.drinkId } ?? drink(from: entry),
                    now: environment.clock.now(),
                    editing: entry,
                    logicalDay: entry.logicalDate,
                    origin: .edit,
                    dayChangeHour: model.state.dayChangeHour,
                    dayChangeMinute: model.state.dayChangeMinute
                ) { drink, volume, millis, offset, note in
                    // See the twin in TodayScreenSheets: the sheet owns the frame,
                    // `EntryEdit` keeps what the user did not change.
                    await model.updateEntry(EntryEdit.apply(
                        entry, drink: drink, volumeMl: volume,
                        timestampMillis: millis, utcOffsetSeconds: offset, note: note
                    ))
                    return model.writeFailure == nil
                }
                .modifier(writeFailureAlert(isActive: true))
            }
            // For a failed delete; a failed save reports on its sheet above.
            .modifier(writeFailureAlert(isActive: !isLogging && editingEntry == nil))
            // The delete confirmation, shown by the swipe and the edit-mode badge
            // alike. It mirrors Android's calendar `AlertDialog`: a red "Delete" and
            // a "Cancel", naming the drink, so an entry is never removed by a single
            // stray gesture. Built like the Today screen's, down to the `Binding`.
            .alert(
                Loc.string("Delete", locale: locale),
                isPresented: Binding(
                    get: { pendingDeletion != nil },
                    set: { presented in if !presented { pendingDeletion = nil } }
                ),
                presenting: pendingDeletion
            ) { entry in
                Button(Loc.string("Delete", locale: locale), role: .destructive) {
                    Task { await model.deleteEntry(entry) }
                    pendingDeletion = nil
                }
                Button(Loc.string("Cancel", locale: locale), role: .cancel) {
                    pendingDeletion = nil
                }
            } message: { entry in
                Text(Loc.string("Really delete “%@”?", entry.drinkName, locale: locale))
            }
            // `start()` loads and then subscribes; a database change in another
            // tab reaches this month without a manual reload.
            .task { await model.start() }
            // Entering the screen returns to the current month, with nothing
            // selected. `onAppear` fires on a tab change and not on a rotation,
            // which does not rebuild the view here — so no marker is needed, unlike
            // on Android (see CalendarScreen.kt). It runs after `start()` has
            // seeded the month, and is a no-op when the calendar already shows
            // today (see CalendarModel.resetToCurrentMonth).
            .onAppear { Task { await model.resetToCurrentMonth() } }
            .onDisappear { model.stop() }
            // Reload on foregrounding; see TodayScreen for the full rationale
            // (onAppear does not fire, the ticker only bounds staleness).
            .onChange(of: scenePhase) { _, phase in
                if phase == .active { Task { await model.load() } }
            }
        }
    }

    // ── Header ───────────────────────────────────────────────────────────────

    private var monthHeader: some View {
        HStack {
            PagerArrow(
                direction: .backward,
                label: Loc.string("Previous month", locale: locale)
            ) {
                Task { await model.previousMonth() }
            }
            Spacer()
            Text(monthName)
                .font(.headline)
            Spacer()
            PagerArrow(
                direction: .forward,
                label: Loc.string("Next month", locale: locale)
            ) {
                Task { await model.nextMonth() }
            }
        }
        .padding(.horizontal)
    }

    /// The month's name in the user's locale. `DateFormatter` is asked for a
    /// month-and-year template rather than a fixed pattern, so the ORDER follows
    /// the locale too — "January 2026", but "2026年1月" where that is right.
    private var monthName: String {
        var components = DateComponents()
        components.year = model.state.year
        components.month = model.state.month
        components.day = 1
        components.hour = 12

        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        guard let date = calendar.date(from: components) else { return "" }

        let formatter = DateFormatter()
        // Without this the month name came from the SYSTEM language while every
        // other string on the screen came from the in-app one — the split
        // `Localization.swift` exists to prevent.
        formatter.locale = locale
        formatter.setLocalizedDateFormatFromTemplate("yMMMM")
        return formatter.string(from: date)
    }

    private var weekdayHeader: some View {
        LazyVGrid(columns: columns, spacing: 4) {
            ForEach(model.state.grid.weekdayOrder, id: \.self) { iso in
                Text(weekdaySymbol(iso))
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                    // Silent, as on Android. Writing the name out was the first
                    // answer to "capital M", but it puts seven stops before the
                    // month's first day for a fact every cell below carries: each
                    // day states its own full date. A column header helps an eye
                    // scanning a grid; a reader moves through the cells.
                    .accessibilityHidden(true)
            }
        }
        .padding(.horizontal)
    }

    // ── Grid ─────────────────────────────────────────────────────────────────

    private var grid: some View {
        LazyVGrid(columns: columns, spacing: 4) {
            ForEach(0..<model.state.grid.leadingBlanks, id: \.self) { _ in
                Color.clear.frame(height: 40)
            }
            ForEach(model.state.grid.days, id: \.self) { date in
                dayCell(date)
            }
        }
        .padding(.horizontal)
    }

    private func dayCell(_ date: String) -> some View {
        let summary = model.state.summaries[date]
        let isToday = date == model.state.today
        let isSelected = date == model.state.selectedDate

        return Button {
            Task { await model.select(date) }
        } label: {
            VStack(spacing: 2) {
                // Shrinks at the largest sizes, where two digits are wider than a
                // seventh of the screen: "28" would break into a "2" above an "8".
                Text(dayNumber(date))
                    .font(.callout)
                    .monospacedDigit()
                    .lineLimit(1)
                    .minimumScaleFactor(0.5)
                // A dot only when alcohol was consumed: it is drawn in the neutral
                // or the over-limit colour, and neither reading fits a day of
                // alcohol-free entries. Such a day looks like a dry one here, as
                // it does in the year heat map; its entries are one tap away in
                // the day list below. An empty day says nothing, rather than
                // saying zero.
                Circle()
                    .fill(model.isOverLimit(date) ? Color.statusDanger : Color.accentColor)
                    .frame(width: 5, height: 5)
                    .opacity(model.isDrinkDay(date) ? 1 : 0)
            }
            .frame(maxWidth: .infinity, minHeight: 40)
            // The selected day's tint. It is stronger in dark mode: against a
            // near-black background a 0.2 wash of the accent colour barely lifts
            // off the surface, while against the light theme's white it reads
            // clearly at the same value (0.85.0 QA round, judged on device —
            // `accentColor` is a dynamic system colour, so its resulting contrast
            // cannot be computed from a literal and has to be looked at).
            .background(isSelected ? Color.accentColor.opacity(colorScheme == .dark ? 0.35 : 0.2) : .clear)
            .overlay { if isToday { todayRing } }
            .clipShape(RoundedRectangle(cornerRadius: 6))
        }
        .buttonStyle(.plain)
        .accessibilityLabel(accessibilityLabel(date, summary: summary))
    }

    /// The marker around today: a circle about the number, or the outline of the
    /// cell once the number has outgrown the circle.
    ///
    /// The circle cannot simply grow with the text. Seven columns leave a cell
    /// about 46 points of width on a 4.7-inch screen, and from `.xxLarge` on a
    /// circle large enough for two digits would run through the dot below them or
    /// be cut off at the edge of the cell.
    @ViewBuilder
    private var todayRing: some View {
        if dynamicTypeSize >= .xxLarge {
            RoundedRectangle(cornerRadius: 6)
                .strokeBorder(Color.accentColor, lineWidth: 1)
        } else {
            Circle()
                .strokeBorder(Color.accentColor, lineWidth: 1)
                .frame(width: 30, height: 30)
                .offset(y: -6)
        }
    }

    /// "2026-01-02" → "2". Sliced, not parsed: the string is the truth.
    private func dayNumber(_ date: String) -> String {
        let parts = date.split(separator: "-")
        guard parts.count == 3, let day = Int(parts[2]) else { return "" }
        return String(day)
    }

    // ── Selected day ─────────────────────────────────────────────────────────

}

// ============================================================================
// CalendarScreen – the selected day
// ============================================================================
//
// Split off because the view outgrew SwiftLint's type_body_length, and this is
// the seam that was already there: above, the month as a grid of days; here, one
// day as a list of entries. An extension IN THIS FILE, not a new one -- unlike
// StatsScreenExport, which had to drop `private` from the members it reaches
// across the file boundary. Nothing here needs to be visible to anything else,
// so nothing is.
// ============================================================================

extension CalendarScreen {

    /// "2026-08-06" → "6 August 2026", ordered and named by the in-app locale.
    ///
    /// The iOS counterpart of Android's `formatLogicalDate`. Parsed and formatted
    /// in UTC, as [dayAndMonth] is, so the device's zone cannot shift the day the
    /// grid drew. Falls back to the stored string if it cannot be parsed — a
    /// heading is not worth crashing over.
    func longDate(_ date: String) -> String {
        let parser = DateFormatter()
        parser.locale = Locale(identifier: "en_US_POSIX")
        parser.timeZone = TimeZone(identifier: "UTC")
        parser.dateFormat = "yyyy-MM-dd"
        guard let parsed = parser.date(from: date) else { return date }
        let formatter = DateFormatter()
        formatter.locale = locale
        formatter.timeZone = TimeZone(identifier: "UTC")
        formatter.dateStyle = .long
        formatter.timeStyle = .none
        return formatter.string(from: parsed)
    }

    /// The selected day as List sections: a summary block (date, grams, the daily
    /// bar) with its separators hidden so it reads as a caption, and a second
    /// section of the day's entries. The entries carry `.onDelete`, so the swipe
    /// and the edit-mode badge both reach the confirmation. The edit sheet and the
    /// delete alert moved to the `body`'s List — this block is now content, not a
    /// container. A `Group` lets the property hand the List two sections at once.
    private var selectedDay: some View {
        Group {
            Section {
                if let date = model.state.selectedDate {
                    // The heading showed the STORED form, "2026-08-06", because the
                    // string went into the Text unparsed. It is a date on screen and
                    // a date to a reader, so it is formatted here like every other
                    // date in the app.
                    //
                    // The grams that sat beside it are gone. The bar below states
                    // the same figure against its limit, which is the more useful
                    // of the two, and a reader met the number twice.
                    Text(longDate(date)).font(.headline)
                        // Silent: the bar below opens with this date, so the card
                        // speaks as one sentence rather than two stops.
                        .accessibilityHidden(true)

                    // The daily-limit bar under the selected day, as on Android's
                    // calendar. Only the daily gram limit is meaningful for a single
                    // historical day, so the weekly/drink-day bars are not shown.
                    LimitBar(
                        caption: longDate(date),
                        value: "\(Loc.number(model.state.totalGramsSelected, fractionDigits: 1, locale: locale)) g",
                        limit: "\(Loc.number(model.state.limitInfo.limitGrams, fractionDigits: 0, locale: locale)) g",
                        fill: LimitGauge.fillFraction(
                            totalGrams: model.state.totalGramsSelected,
                            limitGrams: model.state.limitInfo.limitGrams
                        ),
                        emphasis: LimitGauge.emphasis(
                            totalGrams: model.state.totalGramsSelected,
                            limitGrams: model.state.limitInfo.limitGrams
                        ),
                        // The same sentence the Today screen's bars speak; see
                        // `LimitBar.spokenSummary` for why the row assembles one
                        // rather than leaving VoiceOver to read its parts.
                        spokenSummary: Loc.string(
                            "%1$@: %2$@ of at most %3$@ grams of alcohol",
                            longDate(date),
                            Loc.number(model.state.totalGramsSelected, fractionDigits: 1, locale: locale),
                            Loc.number(model.state.limitInfo.limitGrams, fractionDigits: 0, locale: locale),
                            locale: locale
                        )
                    )
                }
            }
            .listRowSeparator(.hidden)

            Section {
                if model.state.selectedEntries.isEmpty {
                    Text(Loc.string("No entries for this day.", locale: locale))
                        .foregroundStyle(.secondary)
                }
                ForEach(model.state.selectedEntries, id: \.id) { entry in
                    entryRow(entry)
                }
                // The swipe and the edit-mode badge land here. Without a
                // `List(selection:)` the edit mode deletes one row at a time, so the
                // set holds a single entry; it is handed to the confirmation alert
                // (see `pendingDeletion`), never deleted on the spot.
                .onDelete { offsets in
                    if let first = offsets.map({ model.state.selectedEntries[$0] }).first {
                        pendingDeletion = first
                    }
                }
            }
        }
    }

    /// One entry row: name and the full "time · ml · % · g" detail line (plus the
    /// note when present). The whole row is the edit affordance — tapping it opens
    /// the sheet the pencil used to. Like Today's row it is a `Button`, so SwiftUI
    /// suppresses the tap while the list is in edit mode and a delete-tap never also
    /// opens the editor. The pencil and trash icons are gone: edit is the row tap,
    /// delete is the swipe or the edit-mode badge, matching Today.
    private func entryRow(_ entry: ConsumptionEntry) -> some View {
        Button {
            editingEntry = entry
        } label: {
            HStack(alignment: .top) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(entry.drinkName)
                    Text(entryDetail(entry))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    if !entry.note.isEmpty {
                        Text(entry.note)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                }
                Spacer()
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        // The same spoken shape as Today's row; see `entrySpokenValue` there for
        // why the time is a `Text` of its own and why `\.locale` is set here.
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(entrySpokenLabel(entry))
        .accessibilityValue(entrySpokenValue(entry))
        .environment(\.locale, locale)
    }

    /// The row's spoken NAME: the time, then the drink.
    ///
    /// The time leads because it is what orders the list and what a reader
    /// scanning for one entry listens for; the drink name repeats across rows.
    ///
    /// NOT CONCATENATED. `Text(_:style:)` hands VoiceOver a date VALUE, which it
    /// speaks in the locale's clock form; a formatted string is just digits, read
    /// out as digits — "19 0 5" for 19:05. That was the reasoning here already,
    /// but the `+` undid it: joining two Texts flattens them into one string, and
    /// the style went with it. The drink name now travels in the row's value
    /// instead, where it does not have to share a Text with a date.
    private func entrySpokenLabel(_ entry: ConsumptionEntry) -> Text {
        // See Today's `entrySpokenLabel` for why the instant is shifted rather
        // than the formatter configured: `Text(_:style:)` has no time zone.
        let time = Date(timeIntervalSince1970: Double(entry.timestampMillis) / 1000.0)
        let shown = DayResolver.displayTimeZone(utcOffsetSeconds: entry.utcOffsetSeconds)
        let shift = TimeInterval(shown.secondsFromGMT(for: time) - TimeZone.current.secondsFromGMT(for: time))
        return Text(time.addingTimeInterval(shift), style: .time)
    }

    /// The row's spoken VALUE: the figures with their units written out, then
    /// the note. Shares its catalogue strings with Today's row, whose
    /// `entrySpokenValue` carries the reasoning.
    private func entrySpokenValue(_ entry: ConsumptionEntry) -> Text {
        // The drink name leads the value, having moved out of the label so the
        // time there could stay a date value — see `entrySpokenLabel`.
        var detail = Loc.string(
            "%1$@, %2$lld millilitres, %3$@ percent, %4$@ grams of alcohol",
            entry.drinkName,
            entry.volumeMl,
            Loc.percent(entry.alcoholPercent, locale: locale),
            Loc.number(entry.gramsAlcohol, fractionDigits: 1, locale: locale),
            locale: locale
        )
        if !entry.note.isEmpty {
            detail += Loc.string(", %1$@", entry.note, locale: locale)
        }
        return Text(detail)
    }

    /// "<time> · <ml> ml · <percent> % · <grams> g" in the in-app locale, the
    /// same fields Android's row shows. The time uses the device zone (a wall
    /// clock the user recognises); its format follows the in-app locale via
    /// `setLocalizedDateFormatFromTemplate("Hm")` — 12- or 24-hour as the locale
    /// dictates — the setup the Today row now shares.
    private func entryDetail(_ entry: ConsumptionEntry) -> String {
        let formatter = DateFormatter()
        formatter.locale = locale
        formatter.setLocalizedDateFormatFromTemplate("Hm")
        // Read in the frame the drink was logged in, not the one the phone is in
        // now. The two differ after a flight and after every daylight-saving
        // switch, and the row's date has been frozen since it was written.
        formatter.timeZone = DayResolver.displayTimeZone(utcOffsetSeconds: entry.utcOffsetSeconds)
        let time = formatter.string(
            from: Date(timeIntervalSince1970: Double(entry.timestampMillis) / 1000.0)
        )
        let percent = Loc.percent(entry.alcoholPercent, locale: locale)
        let grams = Loc.number(entry.gramsAlcohol, fractionDigits: 1, locale: locale)
        let volume = Loc.count(entry.volumeMl, locale: locale)
        return "\(time) · \(volume) ml · \(percent) % · \(grams) g"
    }

    /// The entry's own drink, rebuilt from what the entry itself records. Used
    /// as the edit sheet's preselection when the catalogue no longer holds the
    /// drink; the category is cosmetic, nothing reads it here.
    private func drink(from entry: ConsumptionEntry) -> DrinkDefinition {
        DrinkDefinition(
            id: entry.drinkId,
            name: entry.drinkName,
            volumeMl: entry.volumeMl,
            alcoholPercent: entry.alcoholPercent
        )
    }
}

// ============================================================================
// CalendarScreen – weekday symbols
// ============================================================================
//
// In an extension for the length budget, as the selected-day block above is:
// three small helpers that only the weekday header calls. `private` is file
// scope, so they still see the view's `locale`.
// ============================================================================

extension CalendarScreen {

    /// `DateFormatter.veryShortStandaloneWeekdaySymbols` is Sunday-indexed; the
    /// grid speaks ISO. The same conversion as in `DayResolver`, inverted.
    private func weekdaySymbol(_ iso: Int) -> String {
        weekdaySymbols(\.veryShortStandaloneWeekdaySymbols, iso: iso)
    }

    /// The full standalone weekday name, for the header's spoken label.
    private func weekdayName(_ iso: Int) -> String {
        weekdaySymbols(\.standaloneWeekdaySymbols, iso: iso)
    }

    /// One weekday out of a `DateFormatter` symbol list, by ISO number.
    ///
    /// The formatter carries the in-app locale. It used to be built bare, so the
    /// header's letters came from the SYSTEM language while the month name above
    /// them and the day list below came from the in-app one.
    private func weekdaySymbols(
        _ list: KeyPath<DateFormatter, [String]?>, iso: Int
    ) -> String {
        let formatter = DateFormatter()
        formatter.locale = locale
        let symbols = formatter[keyPath: list] ?? []
        guard symbols.count == 7 else { return "" }
        let sundayIndex = iso == 7 ? 0 : iso
        return symbols[sundayIndex]
    }
}

// The spoken label sits in an extension rather than in the view body: SwiftLint
// counts only the body against `type_body_length`, and the view had reached it.
extension CalendarScreen {

    /// The label names the day, its grams and — for a drink day — its limit
    /// status.
    ///
    /// The status used to be left out, on the grounds that it belongs to the dot.
    /// It does, and that is the problem: the dot carries it in COLOUR alone, which
    /// is exactly what WCAG 1.4.1 asks a second channel for. A reader who cannot
    /// see the dot heard the grams and nothing about the limit they sit against.
    ///
    /// The status is stated only where a dot is drawn. A day of alcohol-free
    /// entries reads as "0.0 grams" with no status: naming one over a cell that
    /// shows none would put label and display at odds. A day with no entries at
    /// all says so, so an empty cell can be told apart from one whose content
    /// escaped the reader.
    ///
    /// The day arrives as "8 August", not as the stored "2026-08-08": VoiceOver
    /// read the ISO string out digit group by digit group. Day AND month, because
    /// the ordinal day alone is spoken as an ordinal in only some of the twenty-one
    /// languages, while a month name carries in all of them — and the month above
    /// the grid makes it a repetition, not a surprise.
    private func accessibilityLabel(_ date: String, summary: DaySummary?) -> String {
        let spokenDate = dayAndMonth(date)
        guard let summary else {
            return Loc.string("%@, nothing logged", spokenDate, locale: locale)
        }
        // The grams number is formatted in the in-app locale (one decimal) and
        // passed as the second positional argument, so VoiceOver reads it in the
        // same language as the rest of the label.
        let grams = Loc.number(summary.totalGrams, fractionDigits: 1, locale: locale)
        guard model.isDrinkDay(date) else {
            return Loc.string("%1$@, %2$@ grams", spokenDate, grams, locale: locale)
        }
        let status = Loc.string(
            model.isOverLimit(date) ? "over limit" : "under limit",
            locale: locale
        )
        return Loc.string("%@, %@ g, %@", spokenDate, grams, status, locale: locale)
    }

    /// "2026-08-08" → "8 August", ordered and named by the in-app locale. Parsed
    /// and formatted in UTC, as `weekRange` is, so the device's zone cannot shift
    /// the day the grid drew.
    ///
    /// Not `private`: the year heat-map in CalendarScreenYear.swift needs the same
    /// spoken date, and read the raw ISO string until it had this.
    func dayAndMonth(_ date: String) -> String {
        guard let day = DayResolver.parseDate(date) else { return date }
        let formatter = DateFormatter()
        formatter.locale = locale
        formatter.timeZone = TimeZone(identifier: "UTC")
        formatter.setLocalizedDateFormatFromTemplate("dMMMM")
        return formatter.string(from: day)
    }
}

// =============================================================================
// Failed writes
// =============================================================================

extension CalendarScreen {

    /// The alert for a failed entry write, for the screen and for its sheets.
    private func writeFailureAlert(isActive: Bool) -> FailureAlert {
        FailureAlert(
            title: Loc.string("Something went wrong", locale: locale),
            failure: model.writeFailure, locale: locale, isActive: isActive
        ) { model.clearWriteFailure() }
    }
}
