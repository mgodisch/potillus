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
import UIKit
import SwiftUI
import PotillusKit

// =============================================================================
// ScreenshotMode.swift – deterministic App Store screenshot capture
// =============================================================================
//
// Enabled by the `-screenshotMode` launch argument (set by the PotillusUITests
// target). It replaces the live composition root with an
// EPHEMERAL one whose clock is frozen at the pinned date and whose database is
// seeded from the shared demo fixture, so every locale renders the same, dated
// data. This is the iOS counterpart of Android's ScreenshotClock +
// demo-backup.json flow, and it leaves no trace on disk.
//
// CONTRACT with the UI-test target:
//   -screenshotMode                launch argument — enable this mode
//   SCREENSHOT_FIXTURE_JSON  env   the demo backup, as JSON text
//   SCREENSHOT_LOCALE        env   the store locale, for the report file name
//   reportFinishedNotification     Darwin notification, app to test — the report is
//                                  written, or has failed; the app may be ended
//
// The two report pages 07/08 are produced here as well: the report is rendered
// to a PDF programmatically (no system "Save as PDF" dialog, unlike the manual
// Android step) and written into the app's Documents directory, from where the
// fastlane recipe pulls it with `xcrun simctl get_app_container` and rasterizes
// it with pdftoppm.
//
// Everything here runs ONLY when the launch argument is present, so a normal
// build never constructs an ephemeral store or reads the fixture.
// =============================================================================

enum ScreenshotMode {

    /// The frozen "today". Must equal the Makefile's SCREENSHOT_DATE and sit on or
    /// after the demo fixture's last logged day (the fixture spans 2026-01-01 ..
    /// 2026-06-30). Noon UTC keeps the resolved logical day clear of any
    /// day-change boundary in every real time zone.
    static let pinnedDate: Date = {
        var components = DateComponents()
        components.year = 2026
        components.month = 6
        components.day = 30
        components.hour = 12
        components.timeZone = TimeZone(identifier: "UTC")
        return Calendar(identifier: .gregorian).date(from: components)
            ?? Date(timeIntervalSince1970: 1_782_820_800)
    }()

    /// The frozen day, as the `yyyy-MM-dd` string the domain speaks.
    static let pinnedDay = "2026-06-30"

    /// The first day of the demo period; the report spans this to `pinnedDay`.
    static let periodStart = "2026-01-01"

    /// Posted once the report attempt is over, whichever way it ended.
    ///
    /// A Darwin notification because the listener is another process: the UI test
    /// cannot see the app's files or call into it. PotillusUITests spells the same
    /// name, since the two targets share no code.
    static let reportFinishedNotification = "de.godisch.potillus.screenshotReportFinished"

    /// Whether the app was launched for a screenshot run.
    static var isActive: Bool {
        ProcessInfo.processInfo.arguments.contains("-screenshotMode")
    }

    /// The colour scheme a screenshot run forces, or nil to follow the in-app theme.
    /// The UI test relaunches with `-screenshotDark` for the dark half of the set
    /// (screens 04–06), mirroring the Android light/dark split.
    static var forcedColorScheme: ColorScheme? {
        ProcessInfo.processInfo.arguments.contains("-screenshotDark") ? .dark : nil
    }

    /// Builds the ephemeral, clock-pinned environment and kicks off the seed and
    /// the report render in the background. Returns nil only if even the empty
    /// in-memory environment cannot be built.
    ///
    /// The seed lands asynchronously; the screens refresh through their own
    /// database observation once the rows arrive, and the UI test waits for that
    /// content before it snapshots. Nothing blocks the launch.
    static func makeEnvironment() -> AppEnvironment? {
        guard let environment = try? AppEnvironment.makeEphemeral(
            clock: FixedClock(pinnedDate)
        ) else {
            return nil
        }
        Task.detached {
            await seedThenRenderReport(into: environment)
        }
        return environment
    }

    /// Seeds the database from `SCREENSHOT_FIXTURE_JSON`, then renders the report.
    /// Order matters: the report reads the seeded rows, so the import must finish
    /// before the render begins.
    private static func seedThenRenderReport(into environment: AppEnvironment) async {
        if let json = ProcessInfo.processInfo.environment["SCREENSHOT_FIXTURE_JSON"],
           let data = json.data(using: .utf8),
           let backup = try? BackupReader.parse(data) {
            _ = try? await environment.importer.restore(backup, mode: .replace)
        }
        await renderReport(from: environment)
        CFNotificationCenterPostNotification(
            CFNotificationCenterGetDarwinNotifyCenter(),
            CFNotificationName(reportFinishedNotification as CFString),
            nil, nil, true
        )
    }

    /// Renders the two-page report for the demo period to a PDF and writes it into
    /// the app's Documents directory as `screenshot_report_<locale>.pdf`. Same
    /// three-step chain the export screen uses (data computes, renderer writes the
    /// HTML, printer paginates); only the destination differs — a file, not the
    /// document browser.
    ///
    /// A failure leaves its reason in `screenshot_report_<locale>.error.txt` beside
    /// the PDF that is not there. Nobody watches this app run, and the recipe that
    /// collects the PDFs can only say WHY one is missing if the app wrote it down.
    @MainActor
    private static func renderReport(from environment: AppEnvironment) async {
        let locale = ProcessInfo.processInfo.environment["SCREENSHOT_LOCALE"]
            ?? Locale.current.identifier
        let directory = FileManager.default.urls(
            for: .documentDirectory, in: .userDomainMask
        )[0]
        let report = directory.appendingPathComponent("screenshot_report_\(locale).pdf")
        let failure = directory.appendingPathComponent("screenshot_report_\(locale).error.txt")
        do {
            let entries = try environment.entries.inRange(from: periodStart, to: pinnedDay)
            // A report of nothing is not a report; the seed should always land, but
            // never write an empty file the recipe would then rasterize.
            guard !entries.isEmpty else { return }

            let settings = await environment.preferences.load()
            // The report locale, as in StatsScreenExport: it orders the weekday
            // columns too, so the store screenshots show Monday-first under
            // German headings whatever the capture host is set to. The labels take
            // their language from it too: a capture run sets the language from
            // outside the app, so the setting reads "(System)".
            let reportLocale = Loc.locale(for: settings.language)
            guard let data = ReportData.make(
                entries: entries,
                drinks: try environment.drinks.allOnce(),
                settings: settings,
                periodStart: periodStart,
                periodEnd: pinnedDay,
                today: pinnedDay,
                locale: reportLocale
            ) else {
                return
            }

            let html = ReportRenderer.render(
                data: data,
                context: ReportRenderer.Context(
                    template: try ReportTemplate.load(),
                    appVersion: AppInfo.version,
                    systemVersion: UIDevice.current.systemVersion,
                    exportDate: pinnedDate,
                    locale: reportLocale,
                    labels: ReportLabels(language: Loc.localization(for: reportLocale))
                )
            )

            let pdf = try await ReportPdfPrinter().pdfData(html: html)
            // Atomic: the UI test ends the app after a time limit even if the report is
            // not done, and half a file would look like a report to the recipe.
            try pdf.write(to: report, options: .atomic)
        } catch {
            try? Data(error.localizedDescription.utf8).write(to: failure, options: .atomic)
        }
    }
}
