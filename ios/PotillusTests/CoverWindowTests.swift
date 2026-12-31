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

import UIKit
import XCTest

@testable import Potillus
import PotillusKit

/// The covers lie above everything the app presents (`CoverWindow`).
///
/// WHEN a cover shows is decided and tested in the kit (`AppLockModelTests`). These
/// run in the app target, because a window needs the scene of a running app.
@MainActor
final class CoverWindowTests: XCTestCase {

    /// Stands in for the window of the root view.
    private var appWindow: UIWindow!
    private var cover: CoverWindow!
    private var lock: AppLockModel!

    override func setUp() {
        super.setUp()
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        guard let scene = scenes.first else { return XCTFail("the test host has no scene") }
        appWindow = UIWindow(windowScene: scene)
        appWindow.rootViewController = UIViewController()
        appWindow.makeKeyAndVisible()
        cover = CoverWindow()
        lock = AppLockModel(
            authenticator: DeviceBiometricAuthenticator(), manualLock: ManualLockStore(), uptime: { 0 }
        )
    }

    override func tearDown() {
        show(.uncovered)
        appWindow.isHidden = true
        super.tearDown()
    }

    private func show(_ kind: ContentCover, themeMode: ThemeMode = .system) {
        cover.show(CoverAppearance(cover: kind, language: "en", themeMode: themeMode), lock: lock)
    }

    /// Sheets and alerts belong to the window that presents them, so a higher window
    /// level is what keeps them below.
    func testTheLockScreenLiesAboveAlertsAndTakesTheInput() throws {
        cover.attach(to: appWindow)
        show(.lock)

        let window = try XCTUnwrap(cover.window)
        XCTAssertFalse(window.isHidden)
        XCTAssertGreaterThan(window.windowLevel.rawValue, UIWindow.Level.alert.rawValue)
        XCTAssertTrue(window.isKeyWindow, "a keyboard must not type into the covered sheet")
    }

    func testThePrivacyCoverLeavesTheInputWhereItIs() throws {
        cover.attach(to: appWindow)
        show(.privacy)

        XCTAssertFalse(try XCTUnwrap(cover.window).isHidden)
        XCTAssertTrue(appWindow.isKeyWindow)
    }

    func testUnlockingHandsTheInputBack() throws {
        cover.attach(to: appWindow)
        show(.lock)
        show(.uncovered)

        XCTAssertTrue(try XCTUnwrap(cover.window).isHidden)
        XCTAssertTrue(appWindow.isKeyWindow)
    }

    /// At launch the lock can stand before the app has a window.
    func testACoverAskedForTooEarlyIsShownLater() throws {
        show(.lock)
        XCTAssertNil(cover.window)

        cover.attach(to: appWindow)
        XCTAssertFalse(try XCTUnwrap(cover.window).isHidden)
    }

    func testTheCoverFollowsTheThemePickedInTheApp() throws {
        cover.attach(to: appWindow)
        show(.privacy, themeMode: .night)
        XCTAssertEqual(try XCTUnwrap(cover.window).overrideUserInterfaceStyle, .dark)
    }
}
