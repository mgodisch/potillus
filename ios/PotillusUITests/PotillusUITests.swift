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

import XCTest

// =============================================================================
// PotillusUITests.swift – App Store screenshot capture
// =============================================================================
//
// Driven by `fastlane snapshot` (see fastlane/Snapfile), which runs this one test
// once per store locale and saves each `snapshot(...)` frame into
// fastlane/screenshots/ios/<locale>/. The Makefile's `screenshots-ios` target
// wraps the whole thing; nobody drives the app by hand.
//
// The app is launched in the deterministic screenshot mode added in patch -100:
// `-screenshotMode` swaps in an ephemeral, clock-pinned store seeded from the
// demo fixture, so every locale shows the same dated data. The fixture travels as
// JSON in `SCREENSHOT_FIXTURE_JSON`; the store locale travels in
// `SCREENSHOT_LOCALE` so the app can name the report PDF it writes for pages
// 07/08.
//
// Navigation is by `accessibilityIdentifier` only (`tab.*`, `nav.*`), never by
// visible label — the labels are localised, the identifiers are not, and the same
// path must hold across all 21 store locales. Sheets are dismissed with a downward
// swipe for the same reason (the Cancel button's title is localised).
// =============================================================================

final class PotillusUITests: XCTestCase {

    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    @MainActor
    func testCaptureAppStoreScreenshots() throws {
        let app = XCUIApplication()
        setupSnapshot(app)

        app.launchArguments += ["-screenshotMode"]
        if let url = Bundle(for: type(of: self)).url(forResource: "screenshot-fixture", withExtension: "json"),
           let json = try? String(contentsOf: url, encoding: .utf8) {
            app.launchEnvironment["SCREENSHOT_FIXTURE_JSON"] = json
        }
        // The app names the report PDF it writes for this locale; the recipe that
        // rasterizes pages 07–08 looks it up by the store-locale directory name. Read
        // the run's language from the -AppleLanguages argument snapshot injected in
        // setupSnapshot — NOT Locale.preferredLanguages, which returns the TEST
        // RUNNER's own language. snapshot only relocalizes the app under test (it
        // leaves the simulator's system language alone, localize_simulator being off),
        // so the runner reports the same locale for all 21 runs and every report would
        // collapse onto one file name.
        app.launchEnvironment["SCREENSHOT_LOCALE"] = snapshotLanguage(app)
        app.launch()

        let tabBar = app.tabBars.firstMatch
        XCTAssertTrue(tabBar.waitForExistence(timeout: 60), "the tab bar never appeared")

        // 01 — Today. Wait for the seed to land (the first row) before shooting, so
        // the capture is never of an empty, still-loading screen.
        _ = app.cells.firstMatch.waitForExistence(timeout: 30)
        snapshot("01_today")

        // Tabs are addressed by position, not identifier: SwiftUI does not forward a
        // view's accessibilityIdentifier onto its tab-bar button (so `tab.*` never
        // matched), and the visible titles are localized. The order matches
        // RootView's TabView: 0 Today, 1 Calendar, 2 Statistics, 3 Drinks.
        tabBar.buttons.element(boundBy: 1).tap()
        snapshot("02_calendar")

        tabBar.buttons.element(boundBy: 2).tap()
        snapshot("03_statistics")

        // Screens 04–06 are shot in dark mode, mirroring the Android light/dark
        // split (01–03 light, 04–06 dark). Relaunch with the dark flag — screenshot
        // mode re-seeds identically on every launch, so this is deterministic — then
        // wait for the fresh tab bar and seeded content before continuing.
        app.terminate()
        app.launchArguments += ["-screenshotDark"]
        // The relaunch renders the report afresh, and the end of the test waits for
        // it. The expectation has to exist before the launch: a Darwin notification
        // is not kept for a listener that arrives late. The name is
        // `ScreenshotMode.reportFinishedNotification` in the app.
        let reportFinished = XCTDarwinNotificationExpectation(
            notificationName: "de.godisch.potillus.screenshotReportFinished"
        )
        app.launch()
        XCTAssertTrue(tabBar.waitForExistence(timeout: 60), "the tab bar never reappeared")
        _ = app.cells.firstMatch.waitForExistence(timeout: 30)

        tabBar.buttons.element(boundBy: 3).tap()
        snapshot("04_drinks")

        // 06 — Settings, opened from Today's overflow menu, then dismissed with its
        // own Done button. Settings moved from a standalone gear into the shared
        // menu, so the menu is opened first; the Settings entry keeps its
        // "nav.settings" id.
        tabBar.buttons.element(boundBy: 0).tap()
        app.buttons["nav.menu"].tap()
        app.buttons["nav.settings"].tap()
        snapshot("06_settings")

        // Dismissed by tapping Done, not by swiping. `app.swipeDown` gestures on the
        // application element, i.e. the middle of the screen, where the Settings
        // sheet has a scrollable Form: the swipe scrolled that Form and left the
        // sheet up. The Today toolbar button stays in the accessibility tree behind
        // a presented sheet, so the following tap resolved, landed on the sheet, and
        // the run shipped a picture of Settings labelled "add drink".
        let settingsDone = app.buttons["nav.settingsDone"]
        XCTAssertTrue(settingsDone.waitForExistence(timeout: 10), "Settings had no Done button")
        settingsDone.tap()

        // 05 — Add a drink. Shot last, so no dismissal is needed afterwards.
        //
        // Both waits are assertions, not conveniences. Without the first, the tap
        // races the sheet's dismissal animation; without the second, the frame is of
        // Today with the sheet still rising. Both produced a wrong screenshot that
        // no gate could see, because a wrong picture is still a picture. A failed
        // wait now stops the run (Snapfile: stop_after_first_error).
        let addDrink = app.buttons["nav.addDrink"]
        XCTAssertTrue(addDrink.waitForExistence(timeout: 10), "Today never came back")
        addDrink.tap()

        // The sheet's own Cancel button, not the Form: `app.otherElements` did not
        // match an identifier put on the Form, and the run failed here with five of
        // six screens captured. A button is a button whatever SwiftUI renders the
        // container as, and this one exists only while the sheet is up.
        let entrySheet = app.buttons["sheet.entryCancel"]
        XCTAssertTrue(entrySheet.waitForExistence(timeout: 10), "the log-a-drink sheet never appeared")
        snapshot("05_add_drink")

        // Ending the test ends the app, and with it a report still being printed. A
        // report that needs several attempts to fit its pages takes longer than one
        // that fits at once. The result is ignored on purpose: a failure here would
        // stop the run for every locale that follows, while the recipe names a missing
        // report at the end and keeps the rest.
        _ = XCTWaiter.wait(for: [reportFinished], timeout: 60)
    }

    /// The store locale of the current snapshot run, e.g. "de-DE" or "zh-Hans".
    /// setupSnapshot injects it into the app as `-AppleLanguages "(<locale>)"`; this
    /// reads it back so the value matches the fastlane store-locale exactly (and thus
    /// the metadata directory the recipe expects). Falls back to the runner's own
    /// preferred language outside a snapshot run, where the argument is absent.
    private func snapshotLanguage(_ app: XCUIApplication) -> String {
        let args = app.launchArguments
        if let i = args.firstIndex(of: "-AppleLanguages"), i + 1 < args.count {
            let locale = args[i + 1].trimmingCharacters(in: CharacterSet(charactersIn: "()\" "))
            if !locale.isEmpty {
                return locale
            }
        }
        return Locale.preferredLanguages.first ?? "en-US"
    }
}
