// vim: set et ts=4:
// =============================================================================
// Libellus Potionis - Privacy-Friendly Alcohol Tracker
// Copyright (c) 2026-2027 Martin A. Godisch <martin@godisch.de>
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
// SettingsScreen - the Statistics section
// =============================================================================
//
// Split from SettingsScreen.swift the way StatsScreenPeriod is split from
// StatsScreen, for SwiftLint's type-body limit; this section is a natural seam.
// It holds the two rows Android groups under Statistics - when a day begins, and
// how far back the figures reach - plus the sheet the second one opens.
// =============================================================================

extension SettingsScreen {

    // ── The logical day ──────────────────────────────────────────────────────
    // The day-change time lives inside the Statistics section (below), matching
    // Android, where it is the first row of that section.

    /// The stored hour and minute, as a `Date` the picker can edit. Only the time
    /// components are read back, so the date part is irrelevant.
    private var dayChangeDate: Date {
        var components = DateComponents()
        components.hour = model.settings.dayChangeHour
        components.minute = model.settings.dayChangeMinute
        return Calendar.current.date(from: components) ?? Date()
    }

    // ── Statistics floor ─────────────────────────────────────────────────────

    // `body` in SettingsScreen.swift inserts this one, so it is internal;
    // `private` would not reach across the file boundary. The three helpers
    // below are used only here and stay private, as StatsScreenExport does.
    var statisticsSection: some View {
        Section {
            // The day-change time — Android's first Statistics row. An inline
            // hour/minute picker, iOS-idiomatic (Android opens a dialog).
            DatePicker(
                Loc.string("New Day Starts At", locale: locale),
                selection: Binding(
                    get: { dayChangeDate },
                    set: { newValue in
                        let parts = Calendar.current.dateComponents([.hour, .minute], from: newValue)
                        Task {
                            await model.update {
                                $0.dayChangeHour = parts.hour ?? 4
                                $0.dayChangeMinute = parts.minute ?? 0
                            }
                        }
                    }
                ),
                displayedComponents: .hourAndMinute
            )
            // A `DatePicker` is two accessibility elements — its title and the
            // wheel — so VoiceOver would read the label, stop, and then announce
            // a bare hour as a collapsed control belonging to nothing. Combining
            // them joins the two elements but leaves the TIME unsaid: a
            // collapsed picker contributes its label, not its value. Stating
            // label and value outright says both and keeps the picker's own
            // action.
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Loc.string("New Day Starts At", locale: locale))
            .accessibilityValue(Text(dayChangeDate, style: .time))

            // The footnote sits HERE, as a row of its own, and not in the
            // Section's footer. A footer belongs to the whole Section, so a
            // reader would meet this sentence after the statistics start date —
            // three rows below the setting it explains, and attached to the
            // wrong one. Android states the same rule inside the card that
            // carries the control. Secondary and small, so the eye still reads
            // it as a note.
            Text(Loc.string("A drink logged before this time counts towards the previous day.", locale: locale))
                .font(.footnote)
                .foregroundStyle(.secondary)

            // THE FLOOR HAS THREE STATES AND A `DatePicker` CAN SHOW TWO.
            //   "No floor" is a value the user chooses: "Include all history"
            //   writes the empty string, and both platforms store it AS a value.
            //   Android's `toAppSettings` maps only a MISSING key to the install
            //   date, so a stored "" survives the next launch instead of decaying
            //   back into a floor.
            //
            //   A `DatePicker` has no empty state. The row would have to fall
            //   back to today and display a floor that is not set — and a stray
            //   scroll on the wheel would then set it for real. Two states shown
            //   where there are three, and the missing one silently overwritten.
            //
            //   Android's row shows the date only while one is set
            //   (`SettingsScreen.kt`: `if (settings.statsFromDate.isNotEmpty())`)
            //   and opens its picker from a pencil that is always present. This
            //   row is the same shape: it states what is true, and the sheet is
            //   reachable either way. A date can be picked again after clearing
            //   without the control having to invent a value.
            //
            // NO `Button` AND NO SHEET, and both for reasons this screen has
            // already paid for once.
            //
            //   A `Button` in a list row can stay dead to taps; a shaped
            //   `onTapGesture` works (see `PagerArrow`).
            //
            //   The picker opens INLINE rather than in a sheet. The Form already
            //   carries seven presentations — the field for typed numbers, an alert
            //   on `model.failure`, a file exporter, a file importer, a confirmation
            //   dialog and two more alerts — three of them bound to `.constant(...)`,
            //   which SwiftUI re-evaluates on every render. One more competing
            //   with those opened and closed again in the same breath. An
            //   expanding row presents nothing and cannot be pre-empted.
            LabeledContent(Loc.string("Statistics From", locale: locale)) {
                Text(statsFloorValue)
                    .foregroundStyle(.secondary)
            }
            // The visible date is the medium style, which German writes as
            // "01.06.2026" and VoiceOver reads as three numbers with dots between
            // them. Spoken it is the long style, where the month is a word.
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Loc.string("Statistics From", locale: locale))
            .accessibilityValue(statsFloorSpoken)
            .contentShape(Rectangle())
            .onTapGesture {
                let now = environment.clock.now()
                statsFloorDraft = min(PickerDay.date(for: model.settings.statsFromDate) ?? now, now)
                isPickingStatsFloor.toggle()
            }
            .accessibilityAddTraits(.isButton)
            if isPickingStatsFloor {
                DatePicker(
                    Loc.string("Statistics From", locale: locale),
                    selection: $statsFloorDraft,
                    // Up to the calendar day, as on Android. Between midnight and the
                    // day-change time that is one day past the logical today: someone
                    // who starts over in that night picks the new day, and the
                    // statistics are empty until it begins.
                    in: ...environment.clock.now(),
                    displayedComponents: .date
                )
                .datePickerStyle(.graphical)
                .labelsHidden()
                // Committed on Done, dropped on Cancel: opening the row out of
                // curiosity writes nothing. A picker inline would write on every
                // turn of the wheel, so a stray scroll would set a floor the user
                // never chose.
                HStack {
                    Button(Loc.string("Cancel", locale: locale), role: .cancel) {
                        isPickingStatsFloor = false
                    }
                    Spacer()
                    Button(Loc.string("Done", locale: locale)) {
                        let picked = PickerDay.isoDay(from: statsFloorDraft)
                        isPickingStatsFloor = false
                        Task { await model.update { $0.statsFromDate = picked } }
                    }
                    .fontWeight(.semibold)
                }
                .buttonStyle(.borderless)
            }
            // The note about the floor sits HERE rather than in the Section
            // footer, for the reason the day-change note does: a footer belongs
            // to the whole Section, and a reader meets it after the last row —
            // past the setting it explains. Android states it inside the card.
            if model.hasStatsFloor {
                Text(Loc.string("Entries before this date are ignored in all statistics.", locale: locale))
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                Button(Loc.string("Include all history", locale: locale), role: .destructive) {
                    Task { await model.clearStatsFromDate() }
                }
            }
        } header: {
            Text(Loc.string("Statistics", locale: locale))
        }
        // NO `.sheet` HERE. It sat on this Section, and a sheet presented from a
        // row inside a Form goes away with the view that presents it: the Form
        // rebuilds the section on the next state change — which the sheet's own
        // appearance triggers — and the presentation is dropped mid-animation.
        // It opened and shut again in the same breath. It is attached to the
        // Form in `SettingsScreen.body`, which outlives every row.
    }

    /// What the row states: the date, or that there is no floor.
    ///
    /// A `String` computed outside the view builder rather than a conditional
    /// inside `Text`. A ternary in a `ViewBuilder` is a known way to send Swift's
    /// type checker off for a long walk — "unable to type-check this expression in
    /// reasonable time" — and this one sits inside a `Button` label inside a
    /// `LabeledContent` inside a `Form`, which is exactly the depth where that
    /// bites.
    private var statsFloorValue: String {
        model.hasStatsFloor ? statsFloorText : Loc.string("All history", locale: locale)
    }

    /// The floor for VoiceOver: the long date style, or the words for "no floor".
    private var statsFloorSpoken: String {
        guard model.hasStatsFloor, let day = PickerDay.date(for: model.settings.statsFromDate) else {
            return Loc.string("All history", locale: locale)
        }
        let formatter = DateFormatter()
        formatter.locale = locale
        formatter.dateStyle = .long
        return formatter.string(from: day)
    }

    /// The floor as the in-app locale writes it, medium style — the same style the
    /// statistics screen's period label uses, so one date reads alike in both.
    private var statsFloorText: String {
        guard let day = PickerDay.date(for: model.settings.statsFromDate) else { return "" }
        let formatter = DateFormatter()
        formatter.locale = locale
        formatter.dateStyle = .medium
        return formatter.string(from: day)
    }

}
