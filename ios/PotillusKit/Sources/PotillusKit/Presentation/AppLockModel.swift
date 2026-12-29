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

import Foundation
import Observation

// =============================================================================
// AppLockModel – the gate's state machine
// =============================================================================
//
// Holds `AppLockState` and runs the transitions Android's MainActivity runs:
//
//   • unlock lasts the session; a successful prompt sets `.unlocked`
//   • going to the background records a monotonic timestamp
//   • returning re-locks only if `AppLock.requiresReauth` says the gap was long
//     enough — otherwise a glance at a notification does not force Face ID
//   • a cancelled or failed prompt leaves the cover up, with a way to retry
//   • a lock set by hand is written down (`ManualLockStoring`) and holds until a
//     prompt succeeds, even if the app is ended in between
//   • an armed lock whose device can no longer authenticate — the passcode was
//     removed, which on iOS also disables Face ID and Touch ID — stays LOCKED.
//     `onLaunch` and `onForeground` deliberately do not consult `canEvaluate`:
//     the prompt fails, the cover stays, and the way back in is to set a
//     device credential again. That is the FAIL-CLOSED rule SECURITY.md states
//     for both platforms; Android's MainActivity applies the same one by
//     finishing when the prompt cannot be satisfied. (Until the v0.86.0 review
//     Android silently opened in this case while this model locked, and
//     neither side had written the rule down.)
//
// ONE ANSWER TO "WHAT MAY BE SEEN"
//   `cover` is derived here from the lock and from whether the app is in front,
//   and nothing else decides about visibility. The two used to be separate: the
//   shell removed its switcher cover as soon as the scene became active, and the
//   lock engaged one asynchronous step later. In between, the diary was readable
//   (v0.87.0). `onForeground()` therefore settles the lock BEFORE it says that the
//   app is in front, in one synchronous call on the main actor, so no observer can
//   see the state in between. The prompt, which takes time, comes after it.
//
// It talks to the sensor through `BiometricAuthenticator`, so every path here is
// testable with a fake. The monotonic clock is injected as a closure for the same
// reason: the tests advance time by hand rather than sleeping.
//
// `@MainActor` because SwiftUI observes it and because the authenticator prompt
// must be driven from the main thread.
// =============================================================================

@MainActor
@Observable
public final class AppLockModel {

    public private(set) var state: AppLockState = .unlocked

    /// Whether the user has switched the lock on. Mirrors `AppSettings`, kept in
    /// step by the shell's settings observation.
    public var isEnabled: Bool = false {
        didSet { enabledChanged(from: oldValue) }
    }

    /// Whether the user lets the app switcher show the content. Mirrors
    /// `AppSettings.allowScreenshots`; `false` until the settings have been read.
    public var allowsPreview: Bool = false

    /// Whether the app is the one in front, i.e. the scene phase is `.active`.
    private var isInFront = false

    /// What has to lie over the content now.
    ///
    /// With the lock on, the content is covered whenever the app is not in front,
    /// even if the user lets the switcher show it: iOS puts the switcher's picture
    /// on the screen while the app returns, before the lock can engage.
    public var cover: ContentCover {
        if state != .unlocked { return .lock }
        if isInFront || (allowsPreview && !isEnabled) { return .uncovered }
        return .privacy
    }

    private let authenticator: any BiometricAuthenticator
    private let manualLock: any ManualLockStoring
    private let uptime: @Sendable () -> TimeInterval
    /// The prompt message shown when the lock asks to unlock. A settable `var`
    /// because the shell localizes it: the model is built once at launch, before
    /// the in-app language is known, so `RootView` writes the translated string
    /// here whenever the language setting emits (the same place it arms the gate).
    /// The default is the English fallback for the very first prompt.
    public var reason: String

    /// The monotonic reading taken when the app last went to the background, or
    /// `nil` if it has not since it unlocked or since it last returned.
    private var backgroundedAtUptime: TimeInterval?

    public init(
        authenticator: any BiometricAuthenticator,
        manualLock: any ManualLockStoring,
        reason: String = "Please authenticate",
        uptime: @escaping @Sendable () -> TimeInterval
    ) {
        self.authenticator = authenticator
        self.manualLock = manualLock
        self.reason = reason
        self.uptime = uptime
    }

    /// Whether the device can satisfy a lock at all. The settings screen asks this
    /// before offering the toggle, so a lock is never armed on a device with no
    /// biometrics and no passcode — which would lock the owner out for good.
    public func deviceCanAuthenticate() -> Bool {
        authenticator.canEvaluate()
    }

    // ── Lifecycle, driven by the shell's scene phase ─────────────────────────

    /// Called once when the app becomes active for the first time. Locks if the
    /// setting is on, so a cold start behind an enabled lock shows the cover, and
    /// if the app was locked by hand and never unlocked since.
    ///
    /// PRECONDITION: `isEnabled` must already reflect the STORED setting. On a
    /// cold start that value lives in the encrypted preferences and arrives
    /// asynchronously; calling this before it has been read makes the guard
    /// below see the `false` default and skip the prompt — the diary would open
    /// unlocked. Shells therefore go through [armAndLaunch], which takes the
    /// freshly loaded setting as a parameter and cannot be called too early.
    public func onLaunch() async {
        guard isEnabled || manualLock.isSet else { return }
        state = .locked
        await authenticate()
    }

    /// Arms the gate from the freshly loaded settings, then runs the cold-start
    /// prompt. The one entry point a shell should use at launch.
    ///
    /// WHY A COMBINED CALL
    ///   The launch sequence has an ordering hazard: `onLaunch` consults
    ///   `isEnabled`, and `isEnabled` mirrors a setting that is read from disk
    ///   asynchronously. A shell that fires `onLaunch` "on appear" races that
    ///   read — the guard sees the initial `false`, returns, and the app comes
    ///   up unlocked even though the user switched the lock on (found in the
    ///   0.83.0 QA round; the model tests armed the flag by hand and so never
    ///   saw the race). Taking the setting as a PARAMETER removes the hazard by
    ///   construction: the caller cannot reach this line without having loaded
    ///   the settings first.
    ///
    /// - Parameters:
    ///   - enabled: The stored `biometricEnabled` setting.
    ///   - reason: The localized prompt message, resolved by the shell against
    ///     the stored language (the model cannot localize; see `reason`).
    public func armAndLaunch(enabled: Bool, reason: String) async {
        self.reason = reason
        // Setting `isEnabled` runs `enabledChanged`, which on a false→true flip
        // deliberately does NOT lock (mid-session arming waits for the next
        // background return). The cold-start lock is `onLaunch`'s job, below.
        self.isEnabled = enabled
        await onLaunch()
    }

    /// The app is no longer in front, but not in the background either: the app
    /// switcher, the Control Center or a system prompt is over it. Covers the
    /// content and leaves the lock alone.
    public func onInactive() {
        isInFront = false
    }

    /// The app went to the background. Record when, so the return can measure the
    /// gap. Recorded even when unlocked; the value is only consulted on return.
    public func onBackground() {
        isInFront = false
        backgroundedAtUptime = uptime()
    }

    /// The app is in front. Re-locks if enough background time passed.
    ///
    /// Synchronous on purpose; see ONE ANSWER TO "WHAT MAY BE SEEN" above.
    ///
    /// - Returns: Whether the shell should prompt now, by calling `retry()`. That is
    ///   the case after a return from the background to a locked app, whatever
    ///   `isEnabled` says, so a manual lock stays openable. It is not the case
    ///   - while a prompt is up: a second one must not start;
    ///   - after a mere `.inactive`. The prompt itself causes one, so asking then
    ///     would bring a prompt back that the user has just cancelled.
    public func onForeground() -> Bool {
        let backgroundedAt = backgroundedAtUptime
        backgroundedAtUptime = nil
        if isEnabled, state == .unlocked,
           AppLock.requiresReauth(backgroundedAtUptime: backgroundedAt, nowUptime: uptime()) {
            state = .locked
        }
        isInFront = true
        return state == .locked && backgroundedAt != nil
    }

    /// Prompt again: from the cover's button after a cancel or failure, and when
    /// `onForeground()` asks for it.
    ///
    /// Guarded only on being locked, not on `isEnabled`: a manual lock (below) can
    /// raise the cover while auto-lock is off, and the retry button must still be
    /// able to dismiss it — otherwise the user would be stranded behind a cover
    /// with no way through.
    public func retry() async {
        guard state == .locked else { return }
        await authenticate()
    }

    /// Lock the app on demand, from the overflow menu's "Lock app" entry. Unlike
    /// the automatic lock — which waits for a long-enough background gap — this
    /// locks on the spot and prompts at once.
    ///
    /// Available whenever the device can authenticate, INDEPENDENTLY of the
    /// auto-lock setting, matching Android's manual lock: a user may want to hide
    /// the screen for a moment without arming the automatic re-lock. It is a no-op
    /// when the device has no biometrics and no passcode, because a cover no prompt
    /// could dismiss would strand the diary — the same lock-out the settings
    /// toggle's capability check prevents. The unlock path (`retry`, and
    /// `onForeground` while already locked) no longer depends on `isEnabled`, so a
    /// manual lock with auto-lock off can always be opened again. A no-op when
    /// already locked or authenticating.
    ///
    /// Written down before the prompt appears, so the lock survives the end of the
    /// app; only a successful prompt takes the note back.
    public func lockNow() async {
        guard state == .unlocked, deviceCanAuthenticate() else { return }
        manualLock.isSet = true
        state = .locked
        await authenticate()
    }

    // ── The prompt ───────────────────────────────────────────────────────────

    private func authenticate() async {
        state = .authenticating
        let passed = await authenticator.evaluate(reason: reason)
        // A cancel or failure leaves the cover up. The user gets a retry, not a way
        // past: an alcohol diary behind a lock the owner asked for should not open
        // because Face ID was dismissed.
        state = passed ? .unlocked : .locked
        if passed {
            backgroundedAtUptime = nil
            manualLock.isSet = false
        }
    }

    private func enabledChanged(from wasEnabled: Bool) {
        guard wasEnabled != isEnabled else { return }
        if isEnabled {
            // Turning the lock on mid-session does not slam the cover down on the
            // screen the user is looking at; it takes effect on the next background
            // return, as on Android. Turning it off unlocks immediately, unless the
            // user locked the app by hand: that lock does not hang on the setting.
        } else if !manualLock.isSet {
            state = .unlocked
            backgroundedAtUptime = nil
        }
    }
}
