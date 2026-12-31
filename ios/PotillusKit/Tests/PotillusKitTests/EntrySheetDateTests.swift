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

import XCTest

@testable import PotillusKit

// =============================================================================
// The entry sheet's date field, as arithmetic
// =============================================================================
//
// These are the cases a UI test reaches worst — the small hours, a day-change
// time after the sheet's default hour, a tapped day that happens to be today —
// which is why the rule lives in `EntrySheetDate` rather than in the sheet.
// `EntrySheetDateTest.kt` is the twin; the two are held together by these cases
// rather than by a shared vector, because nothing outside the sheet depends on
// the answer.
//
// Everything runs in UTC, so a reading stated here is the reading the rule sees.
// =============================================================================

final class EntrySheetDateTests: XCTestCase {

    private let utc = TimeZone(identifier: "UTC")!

    /// `yyyy-MM-dd HH:mm` in UTC.
    private func at(_ text: String) -> Date {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(secondsFromGMT: 0)
        formatter.dateFormat = "yyyy-MM-dd HH:mm"
        return formatter.date(from: text)!
    }

    /// The calendar day of `date`, in UTC — what an assertion about the date
    /// field is really about; the time of day it carries is meaningless.
    private func day(of date: Date) -> String {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(secondsFromGMT: 0)
        formatter.dateFormat = "yyyy-MM-dd"
        return formatter.string(from: date)
    }

    // ── The Today screen and the drinks list ─────────────────────────────────

    func testTheTodaySheetOpensOnThePresentMoment() {
        let reading = EntrySheetDate.initial(
            origin: .now, logicalDay: "2026-03-10", changeHour: 4, changeMinute: 0,
            now: at("2026-03-11 06:00"), timeZone: utc
        )
        XCTAssertEqual(day(of: reading.date), "2026-03-11")
        XCTAssertEqual(reading.hour, 6)
        XCTAssertEqual(reading.minute, 0)
    }

    /// It is 06:00 and the user types 02:00: four hours ago, not twenty hours
    /// ahead. The gap this closes is the whole reason the rule exists.
    func testATimeLaterThanNowBelongsToYesterday() throws {
        let ahead = try XCTUnwrap(EntrySheetDate.followUp(
            origin: .now, logicalDay: "2026-03-10", changeHour: 4, changeMinute: 0,
            hour: 2, minute: 0, now: at("2026-03-11 06:00"), timeZone: utc
        ))
        XCTAssertEqual(day(of: ahead), "2026-03-11")

        let behind = try XCTUnwrap(EntrySheetDate.followUp(
            origin: .now, logicalDay: "2026-03-10", changeHour: 4, changeMinute: 0,
            hour: 23, minute: 0, now: at("2026-03-11 06:00"), timeZone: utc
        ))
        XCTAssertEqual(day(of: behind), "2026-03-10")
    }

    func testThePresentMinuteCountsAsTodayAndTheNextAsYesterday() throws {
        let onTheMinute = try XCTUnwrap(EntrySheetDate.followUp(
            origin: .now, logicalDay: "2026-03-10", changeHour: 4, changeMinute: 0,
            hour: 6, minute: 0, now: at("2026-03-11 06:00"), timeZone: utc
        ))
        XCTAssertEqual(day(of: onTheMinute), "2026-03-11")

        let oneMinuteOn = try XCTUnwrap(EntrySheetDate.followUp(
            origin: .now, logicalDay: "2026-03-10", changeHour: 4, changeMinute: 0,
            hour: 6, minute: 1, now: at("2026-03-11 06:00"), timeZone: utc
        ))
        XCTAssertEqual(day(of: oneMinuteOn), "2026-03-10")
    }

    /// 01:00, the user adds the beer they had at 23:00. Two hours back, not
    /// twenty-one forward — which is what taking the running calendar day would
    /// have made of it.
    func testAnEveningTimeTypedAfterMidnight() throws {
        let followed = try XCTUnwrap(EntrySheetDate.followUp(
            origin: .now, logicalDay: "2026-03-10", changeHour: 4, changeMinute: 0,
            hour: 23, minute: 0, now: at("2026-03-11 01:00"), timeZone: utc
        ))
        XCTAssertEqual(day(of: followed), "2026-03-10")
    }

    // ── The calendar ─────────────────────────────────────────────────────────

    func testATappedDayOpensInTheEvening() {
        let reading = EntrySheetDate.initial(
            origin: .calendar, logicalDay: "2026-03-10", changeHour: 4, changeMinute: 0,
            now: at("2026-03-15 12:00"), timeZone: utc
        )
        XCTAssertEqual(day(of: reading.date), "2026-03-10")
        XCTAssertEqual(reading.hour, 20)
    }

    /// With a 21:00 boundary, 20:00 belongs to the day before — so the sheet
    /// offers the calendar 11th to keep the entry on the logical 10th. The
    /// default hour is taste; this is what makes it safe for every setting.
    func testADayChangeAfterTheDefaultHourPutsItOnTheNextDay() {
        let reading = EntrySheetDate.initial(
            origin: .calendar, logicalDay: "2026-03-10", changeHour: 21, changeMinute: 0,
            now: at("2026-03-15 12:00"), timeZone: utc
        )
        XCTAssertEqual(day(of: reading.date), "2026-03-11")
        XCTAssertEqual(reading.hour, 20)
    }

    /// Otherwise tapping today in the calendar would jump the clock to the
    /// evening, which is not what someone logging a drink now means.
    func testTappingTodayOpensOnThePresentMoment() {
        let reading = EntrySheetDate.initial(
            origin: .calendar, logicalDay: "2026-03-10", changeHour: 4, changeMinute: 0,
            now: at("2026-03-10 12:00"), timeZone: utc
        )
        XCTAssertEqual(day(of: reading.date), "2026-03-10")
        XCTAssertEqual(reading.hour, 12)
    }

    func testTheCalendarKeepsTheEntryOnTheTappedDay() throws {
        let evening = try XCTUnwrap(EntrySheetDate.followUp(
            origin: .calendar, logicalDay: "2026-03-10", changeHour: 4, changeMinute: 0,
            hour: 23, minute: 0, now: at("2026-03-15 12:00"), timeZone: utc
        ))
        XCTAssertEqual(day(of: evening), "2026-03-10")

        // Before the boundary, so the FOLLOWING calendar day keeps it on the 10th.
        let smallHours = try XCTUnwrap(EntrySheetDate.followUp(
            origin: .calendar, logicalDay: "2026-03-10", changeHour: 4, changeMinute: 0,
            hour: 1, minute: 0, now: at("2026-03-15 12:00"), timeZone: utc
        ))
        XCTAssertEqual(day(of: smallHours), "2026-03-11")

        // Exactly on the boundary is not before it.
        let onTheBoundary = try XCTUnwrap(EntrySheetDate.followUp(
            origin: .calendar, logicalDay: "2026-03-10", changeHour: 4, changeMinute: 0,
            hour: 4, minute: 0, now: at("2026-03-15 12:00"), timeZone: utc
        ))
        XCTAssertEqual(day(of: onTheBoundary), "2026-03-10")
    }

    // ── Editing ──────────────────────────────────────────────────────────────

    func testEditingFollowsNothing() {
        XCTAssertNil(EntrySheetDate.followUp(
            origin: .edit, logicalDay: "2026-03-10", changeHour: 4, changeMinute: 0,
            hour: 2, minute: 0, now: at("2026-03-11 06:00"), timeZone: utc
        ))
    }

    // ── Guards ───────────────────────────────────────────────────────────────

    func testADayThatIsNotACanonicalDateFallsBackToThePresentMoment() {
        let reading = EntrySheetDate.initial(
            origin: .calendar, logicalDay: "2026-3-10", changeHour: 4, changeMinute: 0,
            now: at("2026-03-15 12:00"), timeZone: utc
        )
        XCTAssertEqual(day(of: reading.date), "2026-03-15")
        XCTAssertNil(EntrySheetDate.followUp(
            origin: .calendar, logicalDay: "2026-3-10", changeHour: 4, changeMinute: 0,
            hour: 1, minute: 0, now: at("2026-03-15 12:00"), timeZone: utc
        ))
    }

    // ── Composing the instant ─────────────────────────────────────────────────

    private let berlinWinter = 3600
    private let tokyo = TimeZone(identifier: "Asia/Tokyo")!

    /// A Berlin entry (+01:00) edited from Tokyo (+09:00), date left alone:
    /// 22:00 is still 22:00 Berlin time, so the instant is 21:00Z and the offset
    /// is the recorded one. Composing in the device zone here would have put the
    /// row at 13:00Z, reading 14:00 in its own frame.
    func testACorrectionInsideARecordedReadingStaysInItsFrame() {
        let composed = EntrySheetDate.compose(
            reading: EntryReading(date: at("2026-01-15 12:00"), hour: 22, minute: 0),
            recordedOffsetSeconds: berlinWinter,
            timeZone: tokyo
        )
        XCTAssertEqual(composed.timestampMillis, 1_768_510_800_000)  // 2026-01-15T21:00Z
        XCTAssertEqual(composed.utcOffsetSeconds, berlinWinter)
    }

    /// Logging, or moving an entry to another date: the frame is where the user
    /// is now, and the offset is the one that zone had at the instant.
    func testANewReadingIsTakenInTheDeviceZone() {
        let composed = EntrySheetDate.compose(
            reading: EntryReading(date: at("2026-01-15 12:00"), hour: 22, minute: 0),
            recordedOffsetSeconds: nil,
            timeZone: tokyo
        )
        XCTAssertEqual(composed.timestampMillis, 1_768_482_000_000)  // 2026-01-15T13:00Z
        XCTAssertEqual(composed.utcOffsetSeconds, 9 * 3600)
    }

    /// The zone's historical rules answer for the reading's instant: a winter
    /// date composed in Berlin gets +01:00 even if the test runs in summer.
    func testANewReadingRecordsTheOffsetOfItsOwnDateNotOfToday() {
        let composed = EntrySheetDate.compose(
            reading: EntryReading(date: at("2026-01-15 12:00"), hour: 22, minute: 0),
            recordedOffsetSeconds: nil,
            timeZone: TimeZone(identifier: "Europe/Berlin")!
        )
        XCTAssertEqual(composed.utcOffsetSeconds, berlinWinter)
        XCTAssertEqual(composed.timestampMillis, 1_768_510_800_000)
    }
}

// ── The future ───────────────────────────────────────────────────────────────

extension EntrySheetDateTests {

    /// 2026-03-10T20:00Z, read in UTC. Composed rather than constructed: the
    /// memberwise initialiser of `ComposedReading` is internal, and the sheet gets
    /// its readings this way too.
    private var eight: ComposedReading {
        let day = Date(timeIntervalSince1970: 1_773_144_000)  // 2026-03-10T12:00Z
        return EntrySheetDate.compose(
            reading: EntryReading(date: day, hour: 20, minute: 0),
            recordedOffsetSeconds: nil, timeZone: TimeZone(identifier: "UTC")!
        )
    }

    func testAReadingLaterThanThePresentMomentLiesAhead() {
        XCTAssertEqual(eight.timestampMillis, 1_773_172_800_000)
        XCTAssertTrue(EntrySheetDate.liesAhead(
            composed: eight, nowMillis: eight.timestampMillis - 1, untouched: false
        ))
    }

    /// The sheet composes whole minutes: 20:00 chosen at 20:00:30 is now.
    func testThePresentMinuteDoesNotLieAhead() {
        XCTAssertFalse(EntrySheetDate.liesAhead(
            composed: eight, nowMillis: eight.timestampMillis, untouched: false
        ))
        XCTAssertFalse(EntrySheetDate.liesAhead(
            composed: eight, nowMillis: eight.timestampMillis + 30_000, untouched: false
        ))
    }

    /// Its amount or note can be corrected without moving it first.
    func testAnOldFutureEntryWhoseReadingIsLeftAloneMayBeSaved() {
        XCTAssertFalse(EntrySheetDate.liesAhead(
            composed: eight, nowMillis: eight.timestampMillis - 86_400_000, untouched: true
        ))
    }
}

// ── Editing an entry whose zone is not the device's ──────────────────────────

extension EntrySheetDateTests {

    private static let zones = [
        "Europe/Berlin", "America/New_York", "Asia/Tokyo", "Pacific/Auckland", "UTC",
    ].map { TimeZone(identifier: $0)! }

    /// Every half hour from the day before to the day after each switch to and from
    /// daylight-saving time that one of the zones makes in 2026.
    private var instantsAroundTheSwitches: [Date] {
        ["2026-03-08", "2026-03-29", "2026-04-05", "2026-09-27", "2026-10-25", "2026-11-01"].flatMap { day in
            (-48..<96).map { at("\(day) 00:00").addingTimeInterval(Double($0) * 1800) }
        }
    }

    /// The hour and minute a clock in `timeZone` shows.
    private func clock(_ date: Date, in timeZone: TimeZone) -> DateComponents {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        return calendar.dateComponents([.day, .hour, .minute], from: date)
    }

    /// Between the Tokyo reading of 07:30 and 07:30 in Berlin, the same day, lies the
    /// switch to daylight-saving time.
    func testARecordedReadingIsShownAsRecordedAcrossASwitch() {
        let berlin = TimeZone(identifier: "Europe/Berlin")!
        let recorded = at("2026-03-28 22:30")  // 2026-03-29, 07:30 in Tokyo
        let shown = EntrySheetDate.shownInstant(
            timestampMillis: Int64(recorded.timeIntervalSince1970 * 1000),
            utcOffsetSeconds: 9 * 3600, timeZone: berlin
        )
        XCTAssertEqual(clock(shown, in: berlin), DateComponents(day: 29, hour: 7, minute: 30))
    }

    /// Opening an entry and saving it untouched moves nothing, wherever it was
    /// recorded and wherever it is opened. That includes a time the device's zone
    /// skips, which the pickers cannot show.
    func testAnUntouchedEditKeepsEveryReading() {
        for origin in Self.zones {
            for device in Self.zones {
                for instant in instantsAroundTheSwitches {
                    let millis = Int64(instant.timeIntervalSince1970 * 1000)
                    let offset = origin.secondsFromGMT(for: instant)
                    let opened = EntrySheetDate.shownInstant(
                        timestampMillis: millis, utcOffsetSeconds: offset, timeZone: device
                    )
                    let saved = EntrySheetDate.edited(
                        shown: opened, timestampMillis: millis, utcOffsetSeconds: offset, timeZone: device
                    )
                    let label = "\(instant) from \(origin.identifier) in \(device.identifier)"
                    XCTAssertEqual(saved.timestampMillis, millis, label)
                    XCTAssertEqual(saved.utcOffsetSeconds, offset, label)
                }
            }
        }
    }

    /// A new time on the same date is a correction inside the recorded reading; a new
    /// date is a new reading, taken where the user is.
    func testAnEditKeepsTheFrameWithTheDateAndLeavesItWithAnother() {
        let millis: Int64 = 1_768_510_800_000  // 2026-01-15T21:00Z, 22:00 in Berlin
        let opened = EntrySheetDate.shownInstant(
            timestampMillis: millis, utcOffsetSeconds: berlinWinter, timeZone: tokyo
        )
        let anHourLater = EntrySheetDate.edited(
            shown: opened.addingTimeInterval(3600),
            timestampMillis: millis, utcOffsetSeconds: berlinWinter, timeZone: tokyo
        )
        XCTAssertEqual(anHourLater.timestampMillis, millis + 3_600_000)
        XCTAssertEqual(anHourLater.utcOffsetSeconds, berlinWinter)

        let aDayEarlier = EntrySheetDate.edited(
            shown: opened.addingTimeInterval(-86_400),
            timestampMillis: millis, utcOffsetSeconds: berlinWinter, timeZone: tokyo
        )
        // 14 January, 22:00 in Tokyo.
        XCTAssertEqual(aDayEarlier.timestampMillis, millis - 86_400_000 - 8 * 3_600_000)
        XCTAssertEqual(aDayEarlier.utcOffsetSeconds, 9 * 3600)
    }
}
