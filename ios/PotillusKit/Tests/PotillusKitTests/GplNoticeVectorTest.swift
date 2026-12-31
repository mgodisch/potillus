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

/// The lines a backup's `_comment` carries are the shared vector's, so an export
/// from either platform opens with the same text (Android: `GplNoticeTest`).
final class GplNoticeVectorTest: XCTestCase {

    func testHeaderLinesMatchTheVector() throws {
        let vectors = try TestVectors.load("gpl-notice", as: GplNoticeVectors.self)
        XCTAssertEqual(GplNotice.headerLines, vectors.headerLines)
        XCTAssertEqual(BackupWriter.commentLines, vectors.headerLines, "the writer embeds the same lines")
    }
}

/// `gpl-notice.json` — the licence notice, line by line.
struct GplNoticeVectors: Decodable {
    let headerLines: [String]
}
