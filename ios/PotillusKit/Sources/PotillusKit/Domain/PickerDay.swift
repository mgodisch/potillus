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

import Foundation

// =============================================================================
// PickerDay.swift – a calendar day as a `DatePicker` needs it
// =============================================================================
//
// The app stores days as `yyyy-MM-dd`. A `DatePicker` edits a `Date`, an instant,
// and shows the day that instant falls on IN THE DEVICE'S ZONE. The conversion has
// to be made in that same zone, or the picker shows a neighbouring day: the noon
// UTC that `DayResolver.parseDate` yields is already the next day east of UTC+12.
//
// NOON, not midnight, because midnight does not exist everywhere: some zones start
// daylight-saving time at 00:00, and that day begins at 01:00.
// =============================================================================

/// Converts between a stored day and the `Date` a `DatePicker` edits.
public enum PickerDay {

    /// Noon on `isoDay` in `timeZone`, or `nil` if the string is no canonical day.
    public static func date(for isoDay: String, timeZone: TimeZone = .current) -> Date? {
        guard let noonUTC = DayResolver.parseDate(isoDay) else { return nil }
        return noon(ofDayAt: noonUTC, in: utc, as: timeZone)
    }

    /// The day `date` falls on in `timeZone`, as `yyyy-MM-dd`.
    public static func isoDay(from date: Date, timeZone: TimeZone = .current) -> String {
        DayResolver.formatDate(noon(ofDayAt: date, in: timeZone, as: utc) ?? date)
    }

    private static let utc = TimeZone(secondsFromGMT: 0)!

    /// Reads the calendar day of `date` in `source` and returns noon of that same
    /// calendar day in `target`. Gregorian whatever the device uses, because the
    /// stored form is.
    private static func noon(ofDayAt date: Date, in source: TimeZone, as target: TimeZone) -> Date? {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = source
        var parts = calendar.dateComponents([.year, .month, .day], from: date)
        parts.hour = 12
        calendar.timeZone = target
        return calendar.date(from: parts)
    }
}
