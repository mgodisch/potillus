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

/// Drives `DrinkMerge` from the shared `drink-merge.json` vectors — the file
/// Android's `DrinkMergeVectorTest.kt` feeds to `domain/DrinkMerge.kt`, the Kotlin
/// twin.
final class DrinkMergeVectorTest: XCTestCase {

    func testTheTargetsMatchTheVectors() throws {
        for testCase in try TestVectors.load("drink-merge", as: DrinkMergeVectors.self).cases {
            XCTAssertEqual(
                DrinkMerge.targets(for: testCase.backupDrinks, in: testCase.localDrinks),
                testCase.targets,
                testCase.description
            )
        }
    }

    /// What the cases are for: whatever one says, merging the same file again must
    /// give the same answer and add no drink. The cases state the answer for one
    /// merge; this derives the catalogue after it.
    func testASecondMergeFindsEveryDrinkWhereTheFirstOnePutIt() throws {
        for testCase in try TestVectors.load("drink-merge", as: DrinkMergeVectors.self).cases {
            let backup = testCase.backupDrinks
            var merged = testCase.localDrinks

            // The rows the import inserts: fresh ids above every local one.
            var nextId = (merged.map(\.id).max() ?? 0) + 1
            var insertedIds: [Int: Int64] = [:]
            var expected: [DrinkMerge.Target] = []
            for target in DrinkMerge.targets(for: backup, in: merged) {
                guard case .new(let index) = target else {
                    expected.append(target)
                    continue
                }
                if insertedIds[index] == nil {
                    var row = backup[index]
                    row.id = nextId
                    merged.append(row)
                    insertedIds[index] = nextId
                    nextId += 1
                }
                expected.append(.existing(id: try XCTUnwrap(insertedIds[index])))
            }

            XCTAssertEqual(DrinkMerge.targets(for: backup, in: merged), expected, testCase.description)
        }
    }
}

/// `drink-merge.json` — which local drink a drink of the backup stands for.
struct DrinkMergeVectors: Decodable {
    let cases: [Case]

    struct Case: Decodable {
        let description: String
        let backup: [Row]
        let local: [Row]
        let expected: [Expected]

        var backupDrinks: [DrinkDefinition] { backup.map(\.drink) }
        var localDrinks: [DrinkDefinition] { local.map(\.drink) }
        var targets: [DrinkMerge.Target] { expected.map(\.target) }
    }

    struct Row: Decodable {
        let id: Int64
        let name: String
        let volumeMl: Int
        let alcoholPercent: Double

        var drink: DrinkDefinition {
            DrinkDefinition(id: id, name: name, volumeMl: volumeMl, alcoholPercent: alcoholPercent)
        }
    }

    /// Exactly one of the two is present: the id of a local row, or the position in
    /// the backup of the drink to insert.
    struct Expected: Decodable {
        let local: Int64?
        let new: Int?

        /// A case that names neither gets a position no backup has, so it fails.
        var target: DrinkMerge.Target {
            if let local { return .existing(id: local) }
            return .new(index: new ?? -1)
        }
    }
}
