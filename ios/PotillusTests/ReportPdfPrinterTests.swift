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

import WebKit
import XCTest

@testable import Potillus

/// The PDF export ends even if the web process does not finish its work.
///
/// What the printer draws is checked by eye on the exported report. This covers the
/// one path that draws nothing and would leave the caller waiting.
@MainActor
final class ReportPdfPrinterTests: XCTestCase {

    /// Set by the export task when it ends, in either way.
    private var hasEnded = false

    /// WebKit offers no public way to end its process, so the test makes the call
    /// WebKit would make. It repeats the call, because one that comes before the
    /// printer has started to wait has nothing to end.
    func testTheEndOfTheWebProcessEndsTheExport() async {
        let printer = ReportPdfPrinter()
        let export = Task { () throws -> Data in
            defer { self.hasEnded = true }
            return try await printer.pdfData(html: "<p>Report</p>")
        }

        let webView = WKWebView()
        while !hasEnded {
            printer.webViewWebContentProcessDidTerminate(webView)
            await Task.yield()
        }

        do {
            _ = try await export.value
            XCTFail("the export must report the end of the web process")
        } catch ReportPdfPrinter.Failure.webViewFailed {
            // Expected: the Statistics screen shows this as a failed export.
        } catch {
            XCTFail("unexpected error: \(error)")
        }
    }
}
