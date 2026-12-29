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

@testable import PotillusKit

/// A stand-in sensor: it answers however the test tells it to, and counts how many
/// times it was asked, so a test can prove a prompt did or did not happen.
private final class FakeAuthenticator: BiometricAuthenticator, @unchecked Sendable {
    var capable = true
    var willSucceed = true
    private(set) var evaluateCount = 0

    func canEvaluate() -> Bool { capable }

    func evaluate(reason: String) async -> Bool {
        evaluateCount += 1
        return willSucceed
    }
}

/// Stands in for `UserDefaults`. It outlives a model, as the real store outlives the
/// process, so a test can start a second model on it.
@MainActor
private final class FakeManualLock: ManualLockStoring {
    var isSet = false
}

/// A mutable clock the test can advance at will, held in a reference type so the
/// `@Sendable` `uptime` closure can read it. The model's `uptime` parameter is
/// `@Sendable`, so it cannot capture a `@MainActor`-isolated stored property of
/// the (main-actor) test case; a small reference box sidesteps that while keeping
/// the "advance the clock after the model is built" semantics the tests rely on.
/// `@unchecked Sendable` mirrors `FakeAuthenticator` above: the test drives it
/// serially on the main actor, so there is no real concurrent access to guard.
private final class TestClock: @unchecked Sendable {
    var now: TimeInterval = 1000
}

@MainActor
final class AppLockModelTests: XCTestCase {

    private var fake: FakeAuthenticator!
    private var manualLock: FakeManualLock!
    private let clock = TestClock()

    private func makeModel() -> AppLockModel {
        AppLockModel(authenticator: fake, manualLock: manualLock, uptime: { [clock] in clock.now })
    }

    /// What the shell does on a return: the decision, then the prompt it asks for.
    private func returnToFront(_ model: AppLockModel) async {
        if model.onForeground() { await model.retry() }
    }

    override func setUp() {
        super.setUp()
        fake = FakeAuthenticator()
        manualLock = FakeManualLock()
        clock.now = 1000
    }

    // ── The lock off ─────────────────────────────────────────────────────────

    func testAnUnenabledLockNeverPrompts() async {
        let model = makeModel()
        await model.onLaunch()
        model.onBackground()
        clock.now += 10_000
        await returnToFront(model)

        XCTAssertEqual(model.state, .unlocked)
        XCTAssertEqual(fake.evaluateCount, 0)
    }

    // ── No authenticator behind an armed lock: fail closed ───────────────────
    //
    // The passcode was removed after the lock was switched on (which on iOS
    // disables Face ID and Touch ID too). The lock must NOT open: a cover the
    // owner asked for does not come down because the device lost its key. These
    // pin the rule SECURITY.md states for both platforms; Android used to open
    // silently here.

    func testAnArmedLockWithoutAnAuthenticatorStaysLockedOnLaunch() async {
        fake.capable = false
        fake.willSucceed = false
        let model = makeModel()

        await model.armAndLaunch(enabled: true, reason: "x")

        XCTAssertEqual(model.state, .locked, "no authenticator must not mean no lock")
        XCTAssertTrue(model.isEnabled)
        XCTAssertEqual(fake.evaluateCount, 1, "the prompt is attempted and fails")
    }

    func testAnArmedLockWithoutAnAuthenticatorStaysLockedOnAReturn() async {
        let model = makeModel()
        model.isEnabled = true
        await model.onLaunch() // unlocks: the fake passes

        fake.capable = false // the passcode goes away while the app is backgrounded
        fake.willSucceed = false
        model.onBackground()
        clock.now += AppLock.reauthAfterSeconds
        await returnToFront(model)

        XCTAssertEqual(model.state, .locked)
        XCTAssertEqual(fake.evaluateCount, 2)
    }

    // ── Launch ───────────────────────────────────────────────────────────────

    func testAColdStartBehindTheLockShowsTheCover() async {
        let model = makeModel()
        model.isEnabled = true
        await model.onLaunch()

        XCTAssertEqual(model.state, .unlocked, "a successful prompt clears the cover")
        XCTAssertEqual(fake.evaluateCount, 1)
    }

    func testAFailedLaunchPromptLeavesTheCoverUp() async {
        fake.willSucceed = false
        let model = makeModel()
        model.isEnabled = true
        await model.onLaunch()

        XCTAssertEqual(model.state, .locked)
    }

    // ── The background threshold ─────────────────────────────────────────────

    func testABriefBackgroundDoesNotRelock() async {
        let model = makeModel()
        model.isEnabled = true
        await model.onLaunch()

        model.onBackground()
        clock.now += 29                 // under 30
        await returnToFront(model)

        XCTAssertEqual(model.state, .unlocked)
        XCTAssertEqual(fake.evaluateCount, 1, "no second prompt for a brief background")
    }

    func testALongBackgroundRelocks() async {
        let model = makeModel()
        model.isEnabled = true
        await model.onLaunch()

        model.onBackground()
        clock.now += 30                 // exactly the threshold
        await returnToFront(model)

        XCTAssertEqual(model.state, .unlocked, "re-auth succeeded")
        XCTAssertEqual(fake.evaluateCount, 2, "a second prompt was shown")
    }

    func testAFailedReauthKeepsTheCoverUp() async {
        let model = makeModel()
        model.isEnabled = true
        await model.onLaunch()

        fake.willSucceed = false
        model.onBackground()
        clock.now += 60
        await returnToFront(model)

        XCTAssertEqual(model.state, .locked)
    }

    // ── Retry ────────────────────────────────────────────────────────────────

    func testRetryReopensAfterAFailure() async {
        fake.willSucceed = false
        let model = makeModel()
        model.isEnabled = true
        await model.onLaunch()
        XCTAssertEqual(model.state, .locked)

        fake.willSucceed = true
        await model.retry()
        XCTAssertEqual(model.state, .unlocked)
    }

    // ── Toggling the setting ─────────────────────────────────────────────────

    func testTurningTheLockOffUnlocksAtOnce() async {
        fake.willSucceed = false
        let model = makeModel()
        model.isEnabled = true
        await model.onLaunch()
        XCTAssertEqual(model.state, .locked)

        model.isEnabled = false
        XCTAssertEqual(model.state, .unlocked, "disabling the lock clears the cover")
    }

    func testDeviceCapabilityIsReported() {
        let model = makeModel()
        fake.capable = false
        XCTAssertFalse(model.deviceCanAuthenticate())
        fake.capable = true
        XCTAssertTrue(model.deviceCanAuthenticate())
    }

    // ── Manual lock (overflow menu "Lock app") ───────────────────────────────

    func testLockNowLocksAndPromptsWhenEnabled() async {
        fake.willSucceed = false  // keep the cover up so the lock is observable
        let model = makeModel()
        model.isEnabled = true
        await model.lockNow()

        XCTAssertEqual(model.state, .locked)
        XCTAssertEqual(fake.evaluateCount, 1, "manual lock prompts at once")
    }

    func testLockNowLocksEvenWithAutoLockOff() async {
        fake.willSucceed = false  // keep the cover up so the lock is observable
        let model = makeModel()  // isEnabled defaults to false
        await model.lockNow()

        XCTAssertEqual(model.state, .locked, "manual lock does not need auto-lock armed")
        XCTAssertEqual(fake.evaluateCount, 1, "manual lock prompts at once")
    }

    func testLockNowIsANoOpWithoutAnAuthenticator() async {
        fake.capable = false
        let model = makeModel()
        await model.lockNow()

        XCTAssertEqual(model.state, .unlocked, "no cover with nothing to dismiss it")
        XCTAssertEqual(fake.evaluateCount, 0)
    }

    func testAManualLockCanBeUnlockedWithAutoLockOff() async {
        let model = makeModel()  // isEnabled defaults to false
        fake.willSucceed = false
        await model.lockNow()
        XCTAssertEqual(model.state, .locked)

        // The retry path must clear the cover even though auto-lock is off, or the
        // manual lock would strand the user.
        fake.willSucceed = true
        await model.retry()
        XCTAssertEqual(model.state, .unlocked)
    }

    // ── The cold start, through the shell's one entry point ──────────────────
    //
    // `onLaunch` alone is a trap: it consults `isEnabled`, which on a real cold
    // start is still the `false` default until the encrypted settings have been
    // read. The tests above arm the flag by hand and therefore never see that
    // race — the 0.83.0 QA round found the shipped shell losing it on every
    // process death. `armAndLaunch` takes the loaded setting as a parameter, so
    // the ordering bug cannot be written; these tests pin that contract.

    func testArmAndLaunchPromptsWhenTheStoredSettingIsOn() async {
        fake.willSucceed = false  // keep the cover up so the lock is observable
        let model = makeModel()   // isEnabled still holds the false default

        await model.armAndLaunch(enabled: true, reason: "localized prompt")

        XCTAssertEqual(model.state, .locked, "a cold start behind the lock covers the diary")
        XCTAssertEqual(fake.evaluateCount, 1)
        XCTAssertEqual(model.reason, "localized prompt", "the shell's localized reason is taken")
    }

    func testArmAndLaunchStaysQuietWhenTheStoredSettingIsOff() async {
        let model = makeModel()

        await model.armAndLaunch(enabled: false, reason: "localized prompt")

        XCTAssertEqual(model.state, .unlocked)
        XCTAssertEqual(fake.evaluateCount, 0, "no lock configured, no prompt")
    }
}

// The cases below sit in extensions: SwiftLint counts only the class body against
// `type_body_length`.

// =============================================================================
// The lock set by hand outlives the app
// =============================================================================

extension AppLockModelTests {

    /// A second model on the same store is what the next launch finds.
    func testAManualLockSurvivesTheEndOfTheApp() async {
        fake.willSucceed = false
        await makeModel().lockNow()

        let next = makeModel()
        await next.armAndLaunch(enabled: false, reason: "x")

        XCTAssertEqual(next.state, .locked, "ending the app must not open it")
        XCTAssertEqual(fake.evaluateCount, 2, "the launch prompts, although the setting is off")
    }

    func testUnlockingEndsTheManualLock() async {
        fake.willSucceed = false
        await makeModel().lockNow()
        fake.willSucceed = true
        await makeModel().armAndLaunch(enabled: false, reason: "x")
        XCTAssertFalse(manualLock.isSet)

        let next = makeModel()
        await next.armAndLaunch(enabled: false, reason: "x")

        XCTAssertEqual(next.state, .unlocked)
        XCTAssertEqual(fake.evaluateCount, 2, "no prompt after the lock was opened")
    }

    /// The setting and the menu entry are two locks; switching off the one does not
    /// open the other.
    func testTurningTheSettingOffDoesNotOpenAManualLock() async {
        fake.willSucceed = false
        let model = makeModel()
        model.isEnabled = true
        await model.lockNow()

        model.isEnabled = false

        XCTAssertEqual(model.state, .locked)
    }

    func testALockThatCannotBeOpenedIsNotWrittenDown() async {
        fake.capable = false
        await makeModel().lockNow()
        XCTAssertFalse(manualLock.isSet)
    }
}

// =============================================================================
// What may be seen
// =============================================================================

extension AppLockModelTests {

    /// One line of the table below: the two settings, and the cover while the app is
    /// not in front.
    private struct CoverCase {
        let lockOn: Bool
        let previewAllowed: Bool
        let expected: ContentCover
    }

    /// An unlocked app: nothing covers it in front, and only without a lock may the
    /// app switcher show it.
    func testTheCoverFollowsTheTwoSettings() {
        let cases = [
            CoverCase(lockOn: false, previewAllowed: false, expected: .privacy),
            CoverCase(lockOn: false, previewAllowed: true, expected: .uncovered),
            CoverCase(lockOn: true, previewAllowed: false, expected: .privacy),
            CoverCase(lockOn: true, previewAllowed: true, expected: .privacy),
        ]
        let model = makeModel()
        for testCase in cases {
            model.isEnabled = testCase.lockOn
            model.allowsPreview = testCase.previewAllowed
            model.onInactive()
            XCTAssertEqual(model.cover, testCase.expected, "\(testCase)")
            XCTAssertFalse(model.onForeground())
            XCTAssertEqual(model.cover, .uncovered, "the cover must never hide the app in use")
        }
    }

    /// Before the settings are read, nobody knows whether the preview is allowed.
    func testTheContentIsCoveredUntilTheAppIsInFront() {
        let model = makeModel()
        XCTAssertEqual(model.cover, .privacy)
        XCTAssertFalse(model.onForeground())
        XCTAssertEqual(model.cover, .uncovered)
    }

    /// The diary must not be readable between the return and the lock (v0.87.0). The
    /// lock therefore stands when `onForeground()` returns, before any prompt.
    func testALongAbsenceLocksBeforeTheContentIsUncovered() {
        let model = makeModel()
        model.isEnabled = true
        model.allowsPreview = true
        XCTAssertFalse(model.onForeground())

        model.onInactive()
        XCTAssertEqual(model.cover, .privacy, "covered on the way out")
        model.onBackground()
        XCTAssertEqual(model.cover, .privacy, "this is what iOS photographs")
        clock.now += AppLock.reauthAfterSeconds
        model.onInactive()
        XCTAssertEqual(model.cover, .privacy, "still covered on the way in")

        XCTAssertTrue(model.onForeground(), "a prompt is due")
        XCTAssertEqual(model.cover, .lock)
        XCTAssertEqual(fake.evaluateCount, 0, "locked without waiting for the prompt")
    }

    func testAShortAbsenceUncoversTheContentAtOnce() {
        let model = makeModel()
        model.isEnabled = true
        model.onBackground()
        clock.now += 5

        XCTAssertFalse(model.onForeground())
        XCTAssertEqual(model.cover, .uncovered)
    }

    /// The system prompt takes the scene to `.inactive` and back. Prompting on that
    /// would bring back the prompt the user has just cancelled.
    func testACancelledPromptDoesNotReturnByItself() async {
        fake.willSucceed = false
        let model = makeModel()
        await model.armAndLaunch(enabled: true, reason: "x")
        model.onInactive()

        XCTAssertFalse(model.onForeground())
        XCTAssertEqual(model.cover, .lock)
    }

    func testAReturnFromTheBackgroundToALockedAppPrompts() async {
        fake.willSucceed = false
        let model = makeModel()
        await model.lockNow()
        model.onBackground()

        XCTAssertTrue(model.onForeground(), "whatever the setting says")
    }
}
