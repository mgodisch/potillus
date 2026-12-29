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
// PotillusApp.swift – the application entry point
// =============================================================================
//
// Builds the composition root once, then hands it to the view tree. Nothing
// below this point constructs a database, a keychain, or a repository.
//
// STARTUP CAN FAIL
//   Opening the database runs migrations, and creating the preferences key
//   touches the Keychain. Both can fail on a device with no free space or a
//   damaged container. A crash at launch is the worst possible report ("it just
//   closes"), so the failure is caught and shown, with the error the user can
//   quote. The app deliberately does not delete and recreate the database: that
//   would trade a visible failure for silent data loss.
//
//   The settings can be unreadable for a while: their key and their file are out of
//   reach while the device is locked, and iOS may start the app then. Whether a
//   lock protects the diary is one of these settings, so the app stays closed,
//   says so, and reads them again when it comes to the front or on a tap.
// =============================================================================

@main
struct PotillusApp: App {

    /// Built once, at launch. `@State` because the environment is a value that
    /// the view tree observes, and SwiftUI must own its lifetime.
    @State private var startup: StartupState = .loading

    /// Whether `retryUnreadableSettings` is running. The unlock prompt takes the
    /// scene to `.inactive` and back to `.active`, which calls it again.
    @State private var isRetrying = false

    /// The biometric gate. Built here, at the scene, because only the scene sees
    /// the phase transitions that arm and disarm it. The real LAContext sensor is
    /// injected now; the tests inject a fake into the same model.
    @State private var lock = AppLockModel(
        authenticator: DeviceBiometricAuthenticator(),
        uptime: { PotillusApp.continuousUptime() }
    )

    /// A fixed origin for `continuousUptime()`, taken once at process start. Only
    /// differences between readings matter to the lock, so the origin is arbitrary.
    nonisolated private static let uptimeEpoch = ContinuousClock().now

    /// Monotonic seconds that KEEP COUNTING WHILE THE DEVICE SLEEPS — the iOS match
    /// for Android's `elapsedRealtime`, and the reading AppLock's 30-second re-auth
    /// window is measured against. `ContinuousClock` is the sleep-inclusive clock;
    /// `ProcessInfo.systemUptime` (used before) STOPS during sleep, so a phone left
    /// locked in a pocket could return under the window and skip the prompt.
    ///
    /// `nonisolated` because the reading depends on nothing actor-isolated — a
    /// monotonic clock and an immutable `Sendable` epoch. `PotillusApp` is an `App`
    /// and therefore `@MainActor`, which would otherwise isolate this static method
    /// to the main actor; but `AppLockModel` stores the `uptime` closure as
    /// `@Sendable` and calls it off the main actor, so the call has to be allowed
    /// from a nonisolated context. The epoch is declared `nonisolated` (an
    /// immutable `Sendable` `let`), so it is readable from this nonisolated
    /// context; being a static member of the `@MainActor` `App` type, it would
    /// otherwise be main-actor-isolated and unavailable here.
    nonisolated private static func continuousUptime() -> TimeInterval {
        let elapsed = ContinuousClock().now - uptimeEpoch
        return Double(elapsed.components.seconds)
            + Double(elapsed.components.attoseconds) * 1e-18
    }

    @Environment(\.scenePhase) private var scenePhase

    /// Whether the user has allowed screenshots. Default false — secure by default,
    /// as on Android. Observed from the environment once it is ready, so a change in
    /// Settings takes effect without a relaunch.
    @State private var allowScreenshots = false

    /// The chosen language, for the covers that sit above the root and so cannot
    /// read `\.appLocale`. Observed alongside `allowScreenshots`.
    @State private var language = ""

    var body: some Scene {
        WindowGroup {
            Group {
                switch startup {
                case .loading:
                    // The database opens in milliseconds; this is a guard against a
                    // blank window, not a real loading screen.
                    ProgressView()
                        .task { startup = await StartupState.make(arming: lock) }

                case .ready(let environment):
                    RootView(environment: environment, lock: lock)

                case .settingsUnreadable:
                    SettingsUnreadableView { await retryUnreadableSettings() }

                case .failed(let message):
                    StartupFailureView(message: message)
                }
            }
            // The cover sits ABOVE everything, including the failure view: a locked
            // app reveals nothing, not even why it could not start.
            .overlay {
                // The app-switcher cover sits UNDER the lock cover: when both apply
                // the lock wins, but neither depends on the other. It shows in the
                // transient .inactive phase too, so the switcher never photographs
                // the diary. `allowScreenshots` lets the user opt out.
                if PrivacyCoverDecision.isCovered(
                    isActive: scenePhase == .active, allowScreenshots: allowScreenshots
                ) {
                    PrivacyCover(locale: Loc.locale(for: language))
                }
                if lock.state != .unlocked {
                    // The glyph is probed per render of the locked branch, so it
                    // tracks enrolment changes (Face ID disabled overnight, a
                    // passcode dropped) instead of freezing at launch. The probe
                    // is one `canEvaluatePolicy` on a throwaway context — cheap,
                    // and this branch only exists while the cover is up.
                    AppLockCover(
                        state: lock.state,
                        locale: Loc.locale(for: language),
                        unlockSymbol: DeviceBiometricAuthenticator().unlockSymbolName()
                    ) { await lock.retry() }
                }
            }
            // NOTE: the cold-start lock prompt is NOT fired here with a bare
            // `.task { await lock.onLaunch() }`. That call raced the settings
            // read: it ran while `lock.isEnabled` still held its `false`
            // default, so the guard in `onLaunch` skipped the prompt and a cold
            // start opened the diary unlocked (0.83.0 QA round). The prompt now
            // runs inside `StartupState.make(arming:)`, strictly AFTER the
            // stored setting has been loaded and strictly BEFORE any content
            // view exists.
            // Keyed on readiness so the observing task RESTARTS when the
            // environment appears. A plain `.task` fires once, while `startup` is
            // still `.loading`, sees no environment, and never observes the flag —
            // leaving the cover stuck on. `.task(id:)` re-runs when the id changes.
            .task(id: startup.isReady) {
                if case .ready(let environment) = startup {
                    for await updated in await environment.preferences.observe() {
                        allowScreenshots = updated.allowScreenshots
                        language = updated.language
                    }
                }
            }
            // A SECOND observation of the same store, deliberately not folded into
            // the one above. That one belongs to the scene: it drives two pieces
            // of chrome that sit outside the root view. This one belongs to the
            // kit and touches the database; sharing a loop would tie a long
            // rewrite of the entries table to the cover that hides the diary in
            // the app switcher. Keyed on readiness for the same reason as its
            // neighbour — a plain `.task` fires while `startup` is still
            // `.loading` and never sees an environment.
            .task(id: startup.isReady) {
                if case .ready(let environment) = startup {
                    await environment.realignment.run()
                }
            }
            .onChange(of: scenePhase) { _, phase in
                // .inactive is the transient state during the switcher animation;
                // only .background is a real departure, and only .active a real
                // return. Acting on .inactive would prompt every time the app
                // briefly lost focus.
                switch phase {
                case .background: lock.onBackground()
                case .active:
                    Task {
                        await lock.onForeground()
                        await retryUnreadableSettings()
                    }
                default: break
                }
            }
        }
    }
}

extension PotillusApp {

    /// Reads the settings again if the launch could not, and goes on from there.
    /// Does nothing in any other state.
    private func retryUnreadableSettings() async {
        guard !isRetrying, case .settingsUnreadable(let environment) = startup else { return }
        isRetrying = true
        defer { isRetrying = false }
        startup = await StartupState.arm(lock, in: environment)
    }
}

/// The four states a launch can be in.
enum StartupState {
    case loading
    case ready(AppEnvironment)
    /// The environment stands, but its settings cannot be read yet, so whether a
    /// lock is set is unknown. The environment is kept for the next attempt.
    case settingsUnreadable(AppEnvironment)
    case failed(String)

    /// Whether the environment is ready. Drives `.task(id:)` so the scene's
    /// observation starts the moment the environment exists, not a moment before.
    var isReady: Bool {
        if case .ready = self { return true }
        return false
    }

    /// Assembles the live environment, converting a throw into a shown message —
    /// and completes the app lock's cold start before any content can render.
    ///
    /// A `-screenshotMode` launch takes a different path: an ephemeral, clock-pinned
    /// environment seeded from the demo fixture (see `ScreenshotMode`), never the
    /// on-disk database. The report render is fired alongside it.
    ///
    /// WHY THE LOCK IS ARMED IN HERE
    ///   `AppLockModel.onLaunch` prompts only while `isEnabled` is true, and
    ///   `isEnabled` mirrors a setting inside the encrypted preferences file.
    ///   Arming "somewhere else, eventually" (the previous shape: a bare
    ///   `.task { await lock.onLaunch() }` beside RootView's settings
    ///   observation) let the launch prompt race the settings read and lose —
    ///   the diary opened without Face ID after every process death. Loading
    ///   the settings HERE and awaiting `armAndLaunch` BEFORE returning
    ///   `.ready` closes the race by ordering, not by timing: the content view
    ///   cannot exist until the prompt has been answered, and while the prompt
    ///   is up the lock cover overlays the plain ProgressView.
    @MainActor
    static func make(arming lock: AppLockModel) async -> StartupState {
        let state = makeEnvironment()
        guard case .ready(let environment) = state else { return state }
        return await arm(lock, in: environment)
    }

    /// The second half of `make(arming:)`: reads the settings, arms the lock and
    /// runs its prompt. Repeated alone when the settings could not be read.
    ///
    /// `loadIfReadable`, not `load`: the latter answers with the defaults while the
    /// settings are out of reach, and by default there is no lock.
    @MainActor
    static func arm(_ lock: AppLockModel, in environment: AppEnvironment) async -> StartupState {
        guard let settings = try? await environment.preferences.loadIfReadable() else {
            return .settingsUnreadable(environment)
        }
        await lock.armAndLaunch(
            enabled: settings.biometricEnabled,
            reason: Loc.string(
                "Please authenticate", locale: Loc.locale(for: settings.language)
            )
        )
        return .ready(environment)
    }

    /// Builds the environment alone. Split from [make] so the throwing/branching
    /// construction stays readable next to the lock choreography above.
    private static func makeEnvironment() -> StartupState {
        if ScreenshotMode.isActive {
            guard let environment = ScreenshotMode.makeEnvironment() else {
                return .failed("The screenshot environment could not be built.")
            }
            return .ready(environment)
        }
        do {
            return .ready(try AppEnvironment.makeLive())
        } catch {
            return .failed(String(describing: error))
        }
    }
}

/// Shown instead of the app while the settings cannot be read. Carries no data
/// from the diary: whether a lock protects it is not known at this point.
///
/// Localised, unlike `StartupFailureView`: this is not a defect to quote but a
/// passing state, and it says what to do. The chosen language is among the
/// settings that cannot be read, so the text follows the system.
/// The Android counterpart is `SettingsUnreadableNotice`.
struct SettingsUnreadableView: View {
    let onRetry: () async -> Void

    private var locale: Locale { Loc.locale(for: "") }

    var body: some View {
        // Centred while it fits, scrolling when large text outgrows the screen: the
        // button must stay within reach.
        GeometryReader { proxy in
            ScrollView {
                VStack(spacing: 24) {
                    Text(Loc.string(
                        """
                        The settings cannot be read right now. The app stays closed \
                        because a lock may be set up. Nothing has been deleted.
                        """,
                        locale: locale
                    ))
                    .multilineTextAlignment(.center)
                    Button(Loc.string("Try again", locale: locale)) { Task { await onRetry() } }
                        .buttonStyle(.borderedProminent)
                }
                .padding(24)
                .frame(maxWidth: .infinity, minHeight: proxy.size.height)
            }
        }
    }
}

/// Shown when the database or the keychain could not be opened.
///
/// Deliberately plain and un-localised for now: it must render even when the app
/// could not finish starting, and it exists to be quoted in a bug report.
struct StartupFailureView: View {
    let message: String

    var body: some View {
        ContentUnavailableView {
            // NOT localised, deliberately: this renders before the environment —
            // and therefore the chosen language — exists, and it is meant to be
            // quoted verbatim into a bug report. Same reasoning as the kit's
            // technical error strings.
            Label("Libellus Potionis could not start", systemImage: "exclamationmark.triangle")
        } description: {
            Text(message)
                .font(.footnote)
                .textSelection(.enabled)
        }
    }
}
