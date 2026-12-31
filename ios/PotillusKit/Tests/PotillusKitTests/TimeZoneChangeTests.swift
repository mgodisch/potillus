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
// TimeZoneChangeTests – the device moves to another zone while the app is open
// =============================================================================
//
// The logical day depends on the zone the device is in. iOS keeps an app alive for
// days, across a flight as well, so a model must ask for the zone every time it needs
// it. One that remembered the zone of its creation would file the traveller's
// evening under the wrong day until the process ends.
//
// Every test starts in Berlin and moves to Tokyo. At the instant they share it is
// 21:14 on 2 January in Berlin and 05:14 on 3 January in Tokyo, past the day change.
// =============================================================================

/// A device whose zone the test can change. A class, because the model holds a
/// closure that has to see the change; `@unchecked Sendable`, because the tests drive
/// it serially on the main actor.
private final class MovingDevice: @unchecked Sendable {
    var zone = TimeZone(identifier: "Europe/Berlin")!

    func flyToTokyo() { zone = TimeZone(identifier: "Asia/Tokyo")! }
}

@MainActor
final class TimeZoneChangeTests: XCTestCase {

    /// 2026-01-02, 20:14:00 UTC.
    private let clock = FixedClock(millis: 1_767_384_840_000)
    private var environment: AppEnvironment!
    private var drink: DrinkDefinition!

    override func setUpWithError() throws {
        try super.setUpWithError()
        environment = try AppEnvironment.makeEphemeral()
        _ = try environment.drinks.add(
            DrinkDefinition(name: "Pils", volumeMl: 500, alcoholPercent: 4.9)
        )
        drink = try XCTUnwrap(try environment.drinks.allOnce().first)
    }

    func testTodayFollowsTheDevice() async throws {
        let device = MovingDevice()
        let model = TodayModel(
            entries: environment.entries, drinks: environment.drinks,
            preferences: environment.preferences, clock: clock, timeZone: { device.zone }
        )
        await model.load()
        XCTAssertEqual(model.state.logicalDate, "2026-01-02")

        device.flyToTokyo()
        await model.load()
        XCTAssertEqual(model.state.logicalDate, "2026-01-03")
    }

    func testStatisticsFollowTheDevice() async throws {
        let device = MovingDevice()
        let model = StatsModel(
            entries: environment.entries, drinks: environment.drinks,
            preferences: environment.preferences, clock: clock, timeZone: { device.zone }
        )
        await model.load()
        XCTAssertEqual(model.state.today, "2026-01-02")

        device.flyToTokyo()
        await model.load()
        XCTAssertEqual(model.state.today, "2026-01-03")
    }

    func testTheCalendarFollowsTheDevice() async throws {
        let device = MovingDevice()
        let model = CalendarModel(
            entries: environment.entries, drinks: environment.drinks,
            preferences: environment.preferences, clock: clock, timeZone: { device.zone }
        )
        await model.load()
        XCTAssertEqual(model.state.today, "2026-01-02")

        device.flyToTokyo()
        await model.load()
        XCTAssertEqual(model.state.today, "2026-01-03")
    }

    /// The dots of the Drinks screen compare a drink with what the day still allows,
    /// and after the flight it is another day.
    func testTheDotsFollowTheDevice() async throws {
        let device = MovingDevice()
        let logger = EntryLogger(
            entries: environment.entries, preferences: environment.preferences,
            clock: clock, timeZone: { device.zone }
        )
        let entry = try await logger.log(drink: drink, volumeMl: 500)

        let model = DrinkCapacityModel(
            entries: environment.entries, preferences: environment.preferences,
            clock: clock, timeZone: { device.zone }
        )
        await model.load()
        XCTAssertEqual(model.capacity.todayGrams, entry.gramsAlcohol, accuracy: 1e-9)

        device.flyToTokyo()
        await model.load()
        XCTAssertEqual(model.capacity.todayGrams, 0.0)
    }

    /// An entry is recorded in the frame of the place it is logged in.
    func testANewEntryIsRecordedInTheZoneOfTheMoment() async throws {
        let device = MovingDevice()
        let logger = EntryLogger(
            entries: environment.entries, preferences: environment.preferences,
            clock: clock, timeZone: { device.zone }
        )
        let atHome = try await logger.log(drink: drink, volumeMl: 500)
        XCTAssertEqual(atHome.utcOffsetSeconds, 3600)
        XCTAssertEqual(atHome.logicalDate, "2026-01-02")

        device.flyToTokyo()
        let abroad = try await logger.log(drink: drink, volumeMl: 500)
        XCTAssertEqual(abroad.utcOffsetSeconds, 9 * 3600)
        XCTAssertEqual(abroad.logicalDate, "2026-01-03")
        let context = await logger.todayContext()
        XCTAssertEqual(context.logical, "2026-01-03")
    }
}
