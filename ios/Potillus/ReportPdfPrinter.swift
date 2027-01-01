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

import PDFKit
import PotillusKit
import UIKit
import WebKit

// =============================================================================
// ReportPdfPrinter – HTML into a paginated PDF
// =============================================================================
//
// Android hands its HTML to the system print framework, which loads it in a
// WebView and paginates it. This is the same road on iOS: a WKWebView renders the
// page, `viewPrintFormatter()` hands it to `UIPrintPageRenderer`, and the renderer
// draws one PDF page at a time. What comes out is what Safari would print.
//
// WHY NOT `WKWebView.createPDF`?
//   Because it is not printing. It captures a rectangle, and the rectangle is
//   usually the whole scroll height: one very long sheet. The template is written
//   as two A4 pages with `page-break` rules and a running footer, and a single
//   endless page would be a different document.
//
// PAPER SIZE WITHOUT KVC
//   `paperRect` and `printableRect` are read-only, and the recipes on the web all
//   set them with `setValue(_:forKey:)` — key-value coding, a contract Apple never
//   offered. They are also `open`, so a subclass may simply override the getters,
//   which is what `PaperSizedRenderer` below does. Same result, no reflection, and
//   the compiler checks it.
//
// What this file draws cannot be unit-tested: it needs a screen, a web engine and a
// run loop. Everything that can be tested sits outside it — the HTML into
// `ReportRenderer`, the file name into `ReportJob`. The one exception is the end of
// the web process, which `ReportPdfPrinterTests` reports to the delegate by hand.
// =============================================================================

@MainActor
final class ReportPdfPrinter: NSObject {

    enum Failure: Error, LocalizedError {
        case webViewFailed(String)
        case emptyDocument
        case truncated(pages: Int)

        var errorDescription: String? {
            switch self {
            case .webViewFailed(let reason): return "The report could not be laid out: \(reason)"
            case .emptyDocument: return "The report came out empty."
            case .truncated(let pages):
                return "The report was cut short at \(pages) page(s); its last sheet is missing."
            }
        }
    }

    // ── Paper, and the one number that decides everything ────────────────────
    //
    // The template measures in MILLIMETRES:
    //
    //     @page  { size: A4; margin: 14mm 12mm 16mm 12mm; }
    //     .sheet { min-height: 267mm; }        /* 297 − 14 − 16 */
    //
    // CSS resolves a millimetre at 96 dpi. `UIPrintPageRenderer` draws at 72. Left
    // alone, one CSS pixel prints as one point, every millimetre comes out 4/3 too
    // large, and each 267 mm sheet needs 356 mm of a 267 mm page. Two sheets, four
    // pages.
    //
    // THE WIDTH OF THE VIEW IS NOT THE LEVER. `UIViewPrintFormatter` does not SCALE
    // the view down to the printable width, it RE-LAYS-OUT the content for the page
    // width: sizing the view in CSS pixels so that a scale would land on 0.75 changes
    // the line breaks and nothing else. The type never looks too large, which makes
    // the mistake easy to miss. Insetting the printable box by some amount is no
    // answer either, because the scale then falls where it may.
    //
    // `pageZoom` does less than it seems. WebKit sets the zoom of a document that is
    // being printed to 1 (StyleResolveForDocument.cpp), so text and boxes on the
    // paper ignore it. What fits the sheets to their pages is `ReportPageBox`. The
    // value stays because the committed reports are laid out with it, and anything
    // that has to change the size on paper goes through CSS.

    /// Points per millimetre: 72 dpi over 25.4 mm per inch.
    private static let pointsPerMm: CGFloat = 72.0 / 25.4

    /// Points per CSS pixel: 72 over 96, which is 0.75.
    ///
    /// Given to `pageZoom`, it lays out the web view's own content in points. It does
    /// not change the size of the print; see above.
    private static let printScale: CGFloat = 72.0 / 96.0

    /// The scales tried in turn until every sheet fits its page.
    ///
    /// WHY ONE SCALE IS NOT ENOUGH
    ///   A sheet's height depends on the font, and the font on the language. The
    ///   Japanese report prints with taller lines than a Latin one, and its period
    ///   needs two of them. Sheet one ran past the page by a few points.
    ///   `numberOfPages` still said two, the last sheet fell off,
    ///   `verifyLastSheetReachedThePaper` refused the document, and the export failed.
    ///
    /// WHY SHRINK RATHER THAN SET A LINE HEIGHT
    ///   Which face the system picks, and how tall its lines are, is Apple's to
    ///   change with every release. Shrinking until the document is complete does
    ///   not need to know. The languages that fit at full size are left alone: they
    ///   never get past the first entry.
    ///
    /// WHERE IT STOPS
    ///   WebKit prints the template's 9 pt body text at 10.8 pt, so 80 % is still
    ///   8.7 pt on paper. A report that does not fit by then has another problem,
    ///   and the export reports it.
    private static let fitSteps: [Double] = [1.0, 0.95, 0.9, 0.85, 0.8]

    /// A4: 210 × 297 mm, in points.
    private static let a4Paper = CGRect(
        x: 0, y: 0, width: 210 * pointsPerMm, height: 297 * pointsPerMm
    )

    /// The template's `@page` margins, in millimetres: top, right, bottom, left.
    ///
    /// `UIViewPrintFormatter` ignores `@page`, so the margins are applied here
    /// instead. They are duplicated from the template, and `tools/check-report-paper.py`
    /// fails the build if the two ever disagree.
    private static let pageMarginsMm = (top: 14.0, right: 12.0, bottom: 16.0, left: 12.0)

    /// The margin box: what `@page` would have left to draw in.
    private static var printableBox: CGRect {
        CGRect(
            x: CGFloat(pageMarginsMm.left) * pointsPerMm,
            y: CGFloat(pageMarginsMm.top) * pointsPerMm,
            width: a4Paper.width
                - CGFloat(pageMarginsMm.left + pageMarginsMm.right) * pointsPerMm,
            height: a4Paper.height
                - CGFloat(pageMarginsMm.top + pageMarginsMm.bottom) * pointsPerMm
        )
    }

    /// Held for the duration of the render. A `WKWebView` with no owner is
    /// deallocated mid-load, and its delegate is never called.
    private var webView: WKWebView?
    private var continuation: CheckedContinuation<Data, Error>?

    /// Lays out `html` and returns the finished PDF.
    ///
    /// Tries the scales of `fitSteps` from full size downwards and returns the first
    /// document that has one page per sheet. An overflowing sheet shows in one of two
    /// ways, depending on what the formatter counted: the document is truncated, or it
    /// is complete with a page too many. Both ask for the next smaller scale. Any other
    /// failure would repeat itself and is thrown at once.
    ///
    /// If no scale gives one page per sheet, a complete document with extra pages is
    /// still a usable report and is returned; only a truncated one is an error.
    func pdfData(html: String) async throws -> Data {
        // Counted in the document rather than written down here, so the template can
        // gain a sheet without this file hearing of it.
        let sheets = html.components(separatedBy: "class=\"sheet\"").count - 1
        var complete: Data?
        var drawnPages = 0
        for step in Self.fitSteps {
            do {
                let data = try await pdfData(html: html, scale: step)
                if PDFDocument(data: data)?.pageCount == sheets { return data }
                complete = complete ?? data
            } catch Failure.truncated(let pages) {
                drawnPages = pages
            }
        }
        guard let complete else { throw Failure.truncated(pages: drawnPages) }
        return complete
    }

    /// Lays out `html` at one scale and returns the PDF.
    ///
    /// Suspends until the web view reports the page loaded. A load that fails
    /// resumes the continuation with the error rather than hanging the caller.
    ///
    /// The scale is part of the stylesheet, so each attempt is a load of its own, in a
    /// web view of its own, and ends in `didFinish` like the first.
    private func pdfData(html: String, scale: Double) async throws -> Data {
        // JavaScript stays OFF. The template ships no scripts, every substituted
        // value is HTML-escaped (vector-pinned), and the base URL below is nil —
        // but WKWebView's DEFAULT is JavaScript ON, unlike Android's WebView,
        // whose disabled default the report render there simply keeps. One line
        // makes the two platforms' stance identical and turns "escaping holds"
        // from the only line of defence into one of two.
        let configuration = WKWebViewConfiguration()
        configuration.defaultWebpagePreferences.allowsContentJavaScript = false

        // The view is exactly the printable box, in points.
        let webView = WKWebView(frame: Self.printableBox, configuration: configuration)
        webView.pageZoom = Self.printScale
        webView.navigationDelegate = self
        self.webView = webView

        defer {
            self.webView = nil
            self.continuation = nil
        }

        return try await withCheckedThrowingContinuation { continuation in
            self.continuation = continuation
            // `nil` base URL: the template is self-contained, and a base URL would
            // let a future edit reach the network from a report about drinking.
            // `ReportPageBox` frees the sheets from their fixed height. WebKit's print
            // layout inflates absolute lengths by a factor a little over 1.2 —
            // measured, not guessed — so a 267 mm sheet would not fit its page.
            // See ReportPageBox.swift.
            webView.loadHTMLString(ReportPageBox.inject(into: html, scale: scale), baseURL: nil)
        }
    }

    /// Draws every page the formatter produces into one PDF.
    private func render(_ webView: WKWebView) throws -> Data {
        let renderer = PaperSizedRenderer(paper: Self.a4Paper, printable: Self.printableBox)
        // THE FORMATTER HAS MARGINS OF ITS OWN, and they default to a full inch on
        // every side. 72 pt top and bottom is 50.8 mm taken out of a printable box
        // that already carries the template's `@page` margins — so a 267 mm sheet
        // would have to fit 216 mm, and print on two pages. The same inch on each
        // side would re-flow the text inside a narrower column of its own.
        //
        // `printableBox` is the margin box. Nothing else may add to it.
        let formatter = webView.viewPrintFormatter()
        formatter.perPageContentInsets = .zero
        renderer.addPrintFormatter(formatter, startingAtPageAt: 0)

        let output = NSMutableData()
        UIGraphicsBeginPDFContextToData(output, Self.a4Paper, nil)

        // THE CONTEXT MUST BE CLOSED BEFORE THE BUFFER IS READ, and `defer` is too
        // late: it runs after the return value has been evaluated. A PDF whose
        // context was never ended has a `%PDF-` header, page objects, and no
        // cross-reference table or `%%EOF` — a file every reader calls corrupt.
        //
        // The flag is not decoration. `drawPage` can throw its way out of the loop,
        // and a context left open leaks its drawing surface for the life of the
        // process, so the deferred close still has to exist for that path.
        var contextIsOpen = true
        defer { if contextIsOpen { UIGraphicsEndPDFContext() } }

        // `numberOfPages` is what the formatter decided, honouring the template's
        // page breaks. Asking is what makes it decide; nothing paginates before.
        let pages = renderer.numberOfPages
        guard pages > 0 else { throw Failure.emptyDocument }

        for page in 0..<pages {
            UIGraphicsBeginPDFPage()
            renderer.drawPage(at: page, in: renderer.paperRect)
        }

        UIGraphicsEndPDFContext()
        contextIsOpen = false

        // A file that starts `%PDF-` and ends `%%EOF` is not proof of a good report,
        // but the absence of either is proof of a broken one. `ReportJob` holds the
        // check because it is pure, and this file is the one place that can be wrong
        // about it.
        guard output.length > 0, ReportJob.isWellFormed(output as Data) else {
            throw Failure.emptyDocument
        }

        let data = output as Data
        try verifyLastSheetReachedThePaper(data)
        return data
    }

    /// Throws unless the document's last page carries the report's footer.
    ///
    /// WHAT THIS CATCHES
    ///   `numberOfPages` is the formatter's own count, and the loop above trusts it.
    ///   When it under-reports, the pages beyond it are never drawn and the file is
    ///   simply short — structurally perfect, `%%EOF` and all, with a whole sheet
    ///   missing. One line of overflow on sheet one is enough: everything moves down
    ///   a page, and the last page falls off the end. Nothing else says so — not the
    ///   printer, not `isWellFormed`, not the screenshot recipe, which rasterises the
    ///   empty page as readily as a full one.
    ///
    ///   A reader who exports a report in one of those languages loses the drink
    ///   categories, the time-of-day pattern, the weekday profile and the risk block,
    ///   silently. That is the reason this check exists at all: not the screenshots,
    ///   but the export.
    ///
    /// WHY THE FOOTER
    ///   It is the last element of the last sheet and it is English in every
    ///   language, so one substring settles the question for all 21. A page count
    ///   would not: the failure produced exactly the page count the renderer
    ///   expected, and a report over a long period may legitimately need more pages.
    ///
    ///   The text comes back from the page's glyphs, not from the HTML, and PDFKit
    ///   may lose a letter on the way. `ReportLabels.footerMarker` says which words
    ///   are safe to look for.
    ///
    /// WHY IT READS THE OUTPUT
    ///   The fault is a disagreement between what the renderer measured and what it
    ///   drew. Only the drawn document can settle that, so this asks the bytes that
    ///   are about to be handed out, not the renderer that produced them.
    private func verifyLastSheetReachedThePaper(_ data: Data) throws {
        guard let document = PDFDocument(data: data), document.pageCount > 0 else {
            throw Failure.emptyDocument
        }
        let last = document.page(at: document.pageCount - 1)?.string ?? ""
        guard last.contains(ReportLabels.footerMarker) else {
            throw Failure.truncated(pages: document.pageCount)
        }
    }
}

// ── The web view's side of the conversation ──────────────────────────────────

extension ReportPdfPrinter: WKNavigationDelegate {

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        guard let continuation else { return }
        self.continuation = nil

        do {
            continuation.resume(returning: try render(webView))
        } catch {
            continuation.resume(throwing: error)
        }
    }

    func webView(
        _ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error
    ) {
        continuation?.resume(throwing: Failure.webViewFailed(error.localizedDescription))
        continuation = nil
    }

    func webView(
        _ webView: WKWebView,
        didFailProvisionalNavigation navigation: WKNavigation!,
        withError error: Error
    ) {
        continuation?.resume(throwing: Failure.webViewFailed(error.localizedDescription))
        continuation = nil
    }

    /// iOS has ended the process that lays out the page, usually for lack of memory.
    ///
    /// None of the three methods above is called then. Without this one the caller
    /// would wait forever, and the export menu would stay disabled until the app is
    /// started again.
    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        continuation?.resume(throwing: Failure.webViewFailed("the web content process ended"))
        continuation = nil
    }
}

// =============================================================================
// PaperSizedRenderer
// =============================================================================
//
// A renderer not driven by a print job has no paper, and `UIPrintPageRenderer`
// exposes `paperRect` and `printableRect` as read-only. The usual advice is to
// write them through key-value coding. That works by reflection, silently, and
// stops working silently.
//
// Both properties are `open`, so overriding the getters says the same thing to the
// compiler, which then checks it. No private symbol, no undeclared selector, no
// string that has to stay spelled right.
// =============================================================================

private final class PaperSizedRenderer: UIPrintPageRenderer {

    private let paper: CGRect
    private let printable: CGRect

    init(paper: CGRect, printable: CGRect) {
        self.paper = paper
        self.printable = printable
        super.init()
    }

    override var paperRect: CGRect { paper }
    override var printableRect: CGRect { printable }
}
