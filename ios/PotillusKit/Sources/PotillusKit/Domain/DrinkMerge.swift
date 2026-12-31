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

// =============================================================================
// DrinkMerge.swift – which local drink a backup drink stands for in a MERGE
// =============================================================================
//
// WHAT THIS DECIDES
//   A MERGE adds a backup to a catalogue that is already there, so every drink in
//   the file is either one of the local drinks or a new one. The ids do not help:
//   they are row ids of the device that wrote the file. What identifies a drink to
//   the user is its name, its volume and its alcohol content, and all three are
//   needed, because the name alone is not unique — a small and a large "Pils" are
//   two drinks.
//
// WHY A WRONG ANSWER HURTS MORE THAN IT SEEMS
//   The duplicate check of the import runs on (instant, drink). If the two "Pils"
//   of the file land on one local drink, the entries of the other one no longer
//   match the local rows they came from, and merging the same file again adds them
//   a second time.
//
// THE RULE, in this order; each local drink is handed out once
//   1. The same name, volume and alcohol content. Among several such drinks the
//      one with the same id wins, which pairs a device's own backup with its own
//      rows even if the user keeps two drinks that look alike.
//   2. The same name only: the user changed volume or alcohol content since the
//      backup was written, and it is still the same drink. Again the same id wins.
//   3. Otherwise the drink is new.
//   Two drinks of the file that agree in all three properties and find no partner
//   of their own share one target, so a file cannot add the same drink twice.
//
// WHY THE ORDER MATTERS
//   Step 1 runs for ALL drinks of the file before step 2 runs for any. Otherwise a
//   drink whose volume has changed could take the local row that another drink of
//   the file matches exactly.
//
// REPEATABLE
//   A second merge of the same file finds every drink the first one added in step
//   1, and step 2 sees the same remaining local drinks in the same order. So the
//   answer is the same, and nothing is added again.
//
// The Kotlin twin is `domain/DrinkMerge.kt`; `test-vectors/drink-merge.json` holds
// the two to the same answers (`DrinkMergeVectorTest` on each side).
// =============================================================================

/// Matches the drinks of a backup against the local catalogue; see the file header.
enum DrinkMerge {

    /// Where the entries of one backup drink go.
    enum Target: Equatable {
        /// The drink exists on this device, as the row `id`.
        case existing(id: Int64)
        /// The drink is new and has to be inserted. `index` is the position in the
        /// backup's list of the drink to insert. Drinks that are the same one carry
        /// the same index, and the caller inserts it once.
        case new(index: Int)
    }

    /// What makes two drinks the same one to the user.
    private struct Identity: Hashable {
        let name: String
        let volumeMl: Int
        let alcoholPercent: Double

        init(_ drink: DrinkDefinition) {
            name = drink.name
            volumeMl = drink.volumeMl
            alcoholPercent = drink.alcoholPercent
        }
    }

    /// The target of every drink in `backup`, in the order of that list.
    ///
    /// - Parameters:
    ///   - backup: The drinks of the file, with the ids of the file.
    ///   - local: The whole local catalogue, in any order.
    static func targets(for backup: [DrinkDefinition], in local: [DrinkDefinition]) -> [Target] {
        // Sorted, so the answer does not depend on how the caller read the table.
        var free = local.sorted { $0.id < $1.id }
        var targets = [Target?](repeating: nil, count: backup.count)

        // Hands each still open drink among `indices` the first free local drink
        // that `matches` accepts, and takes that one out of the pool.
        func claim(_ indices: [Int], where matches: (DrinkDefinition, DrinkDefinition) -> Bool) {
            for index in indices where targets[index] == nil {
                guard let position = free.firstIndex(where: { matches(backup[index], $0) }) else {
                    continue
                }
                targets[index] = .existing(id: free.remove(at: position).id)
            }
        }

        let all = Array(backup.indices)
        claim(all) { Identity($0) == Identity($1) && $0.id == $1.id }
        claim(all) { Identity($0) == Identity($1) }

        // One drink of the file speaks for all that are identical to it. Those that
        // found a partner come first, so the rest of their kind follow them there.
        var spokesman: [Identity: Int] = [:]
        for index in all.filter({ targets[$0] != nil }) + all.filter({ targets[$0] == nil })
        where spokesman[Identity(backup[index])] == nil {
            spokesman[Identity(backup[index])] = index
        }

        let open = spokesman.values.sorted()
        claim(open) { $0.name == $1.name && $0.id == $1.id }
        claim(open) { $0.name == $1.name }

        return all.map { index in
            // Every drink has a spokesman, itself if no other; the fallback only
            // spares the force unwrap.
            let speaker = spokesman[Identity(backup[index])] ?? index
            return targets[index] ?? targets[speaker] ?? .new(index: speaker)
        }
    }
}
