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
import UIKit

// =============================================================================
// CoverWindow – where the lock screen and the switcher cover are shown
// =============================================================================
//
// WHY A WINDOW OF ITS OWN
//   SwiftUI presents sheets, alerts and dialogs above the view tree they belong to.
//   Up to v0.86.0 the covers were an `.overlay` on the root view and lay beneath
//   them: with the settings or an entry open, a locked app still showed that sheet
//   and let it be used. A second window with a higher level lies above everything
//   the app's own window presents, whatever is added there later, and no screen has
//   to know about the lock.
//
//   The sheet stays open underneath, so a half-typed entry survives the lock.
//
// WHO DECIDES
//   Not this file. `AppLockModel.cover` says what to show; `PotillusApp` passes
//   every change on. This class only puts it on the screen, synchronously, so the
//   cover is up before iOS photographs the app for the switcher.
//
// KEYBOARD
//   Under the lock screen the window becomes the key window and the app's window
//   gives up its text field. Otherwise a keyboard could go on typing into a sheet
//   nobody can see. The switcher cover does neither: pulling down the Control Center
//   must not cost the user the field they are in.
// =============================================================================

/// What the cover shows and how it is dressed.
struct CoverAppearance: Equatable {
    var cover: ContentCover
    var language: String
    var themeMode: ThemeMode
}

@MainActor
final class CoverWindow {

    /// The app's own window; the cover goes into the same scene.
    private weak var appWindow: UIWindow?

    /// Built on first use and kept: it is needed at every switch of apps.
    private(set) var window: UIWindow?
    private var host: UIHostingController<CoverContent>?

    /// What was last asked for. It can arrive before the app has a window.
    private var content: CoverContent?

    /// Tells the cover which window to lie above. A `nil` is ignored: a view that is
    /// being removed reports one.
    func attach(to appWindow: UIWindow?) {
        guard let appWindow, appWindow !== self.appWindow else { return }
        self.appWindow = appWindow
        self.window?.isHidden = true
        self.window = nil
        self.host = nil
        render()
    }

    /// Shows what `appearance` asks for, or takes the cover away.
    func show(_ appearance: CoverAppearance, lock: AppLockModel) {
        content = CoverContent(appearance: appearance, lock: lock)
        render()
    }

    private func render() {
        guard let content, let appWindow else { return }
        guard content.appearance.cover != .uncovered else {
            // The app's window first, so there is a key window at every moment.
            if self.window?.isKeyWindow == true { appWindow.makeKey() }
            self.window?.isHidden = true
            return
        }
        guard let window = self.window ?? makeWindow(content, above: appWindow) else { return }
        host?.rootView = content
        // The theme picked in the app applies to the window of the root view only.
        window.overrideUserInterfaceStyle = content.interfaceStyle
        window.isHidden = false
        window.layoutIfNeeded()
        if content.appearance.cover == .lock, !window.isKeyWindow {
            appWindow.endEditing(true)
            window.makeKey()
        }
    }

    private func makeWindow(_ content: CoverContent, above appWindow: UIWindow) -> UIWindow? {
        guard let scene = appWindow.windowScene else { return nil }
        let host = UIHostingController(rootView: content)
        let window = UIWindow(windowScene: scene)
        window.windowLevel = UIWindow.Level(rawValue: UIWindow.Level.alert.rawValue + 1)
        window.rootViewController = host
        // VoiceOver must not read the content below.
        window.accessibilityViewIsModal = true
        self.host = host
        self.window = window
        return window
    }
}

/// The view inside the window.
struct CoverContent: View {
    let appearance: CoverAppearance
    let lock: AppLockModel

    private var locale: Locale { Loc.locale(for: appearance.language) }

    var interfaceStyle: UIUserInterfaceStyle {
        switch appearance.themeMode {
        case .system: return .unspecified
        case .day: return .light
        case .night: return .dark
        }
    }

    var body: some View {
        if appearance.cover == .lock {
            // The glyph is probed per render, so it tracks enrolment changes (Face ID
            // disabled overnight, a passcode dropped) instead of freezing at launch.
            // The probe is one `canEvaluatePolicy` on a throwaway context — cheap, and
            // this branch only exists while the lock screen is up.
            AppLockCover(
                state: lock.state,
                locale: locale,
                unlockSymbol: DeviceBiometricAuthenticator().unlockSymbolName()
            ) { await lock.retry() }
        } else {
            PrivacyCover(locale: locale)
        }
    }
}

/// Reports the window a SwiftUI view is in, which SwiftUI itself does not tell.
struct WindowReader: UIViewRepresentable {

    let onWindow: @MainActor (UIWindow?) -> Void

    func makeUIView(context: Context) -> ReaderView {
        let view = ReaderView()
        view.isUserInteractionEnabled = false
        view.onWindow = onWindow
        return view
    }

    func updateUIView(_ view: ReaderView, context: Context) {
        view.onWindow = onWindow
    }

    final class ReaderView: UIView {
        var onWindow: (@MainActor (UIWindow?) -> Void)?

        override func didMoveToWindow() {
            super.didMoveToWindow()
            onWindow?(window)
        }
    }
}
