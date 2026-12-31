/* vim: set et ts=4:
 * =============================================================================
 * Libellus Potionis - Privacy-Friendly Alcohol Tracker
 * Copyright (c) 2026-2027 Martin A. Godisch <martin@godisch.de>
 * =============================================================================
 *
 * This program is free software: you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free Software
 * Foundation, either version 3 of the License, or (at your option) any later
 * version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 * FOR A PARTICULAR PURPOSE.  See the GNU General Public License for more
 * details.
 *
 * You should have received a copy of the GNU General Public License along with
 * this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * In addition, as permitted by section 7 of the GNU General Public License,
 * this program may carry additional permissions; any such permissions that
 * apply to it are stated in the accompanying COPYING.md file.
 *
 * =============================================================================
 */
package de.godisch.potillus.domain
import de.godisch.potillus.domain.model.DrinkDefinition

// =============================================================================
// DrinkMerge.kt – which local drink a backup drink stands for in a MERGE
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
//   The duplicate check of the import runs on (timestamp, drink). If the two "Pils"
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
// The Swift twin is PotillusKit's `DrinkMerge`; `test-vectors/drink-merge.json`
// holds the two to the same answers (`DrinkMergeVectorTest` on each side).
// =============================================================================

/** Matches the drinks of a backup against the local catalogue; see the file header. */
object DrinkMerge {

    /** Where the entries of one backup drink go. */
    sealed interface Target {

        /** The drink exists on this device, as the row [id]. */
        data class Existing(val id: Long) : Target

        /**
         * The drink is new and has to be inserted.
         *
         * @param index Position in the backup's list of the drink to insert. Drinks
         *              that are the same one carry the same index, and the caller
         *              inserts it once.
         */
        data class New(val index: Int) : Target
    }

    /** What makes two drinks the same one to the user. */
    private data class Identity(val name: String, val volumeMl: Int, val alcoholPercent: Double)

    private val DrinkDefinition.identity get() = Identity(name, volumeMl, alcoholPercent)

    /**
     * The target of every drink in [backup], in the order of that list.
     *
     * @param backup The drinks of the file, with the ids of the file.
     * @param local  The whole local catalogue, in any order.
     */
    fun targets(backup: List<DrinkDefinition>, local: List<DrinkDefinition>): List<Target> {
        // Sorted, so the answer does not depend on how the caller read the table.
        val free = local.sortedBy { it.id }.toMutableList()
        val targets = arrayOfNulls<Target>(backup.size)

        /**
         * Hands each still open drink among [indices] the first free local drink
         * that [matches] accepts, and takes that one out of the pool.
         */
        fun claim(
            indices: Iterable<Int>,
            matches: (DrinkDefinition, DrinkDefinition) -> Boolean,
        ) {
            indices.filter { targets[it] == null }.forEach { index ->
                val match = free.firstOrNull { matches(backup[index], it) }
                if (match != null) {
                    free.remove(match)
                    targets[index] = Target.Existing(match.id)
                }
            }
        }

        claim(backup.indices) { theirs, ours -> theirs.identity == ours.identity && theirs.id == ours.id }
        claim(backup.indices) { theirs, ours -> theirs.identity == ours.identity }

        // One drink of the file speaks for all that are identical to it. Those that
        // found a partner come first, so the rest of their kind follow them there.
        val spokesman = mutableMapOf<Identity, Int>()
        backup.indices.sortedBy { targets[it] == null }.forEach { index ->
            spokesman.getOrPut(backup[index].identity) { index }
        }

        val open = spokesman.values.sorted()
        claim(open) { theirs, ours -> theirs.name == ours.name && theirs.id == ours.id }
        claim(open) { theirs, ours -> theirs.name == ours.name }

        return backup.indices.map { index ->
            val speaker = spokesman.getValue(backup[index].identity)
            targets[index] ?: targets[speaker] ?: Target.New(speaker)
        }
    }
}
