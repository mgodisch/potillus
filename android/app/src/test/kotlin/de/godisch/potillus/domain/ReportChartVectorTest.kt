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

import de.godisch.potillus.l10n.abbreviateWeekday
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.YearMonth

// =============================================================================
// ReportChartVectorTest – the report's presentation arithmetic, pinned
// =============================================================================
//
// The same vectors drive Swift's ReportChartTests. Bar heights, axis-label
// thinning and the category palette decide what the PDF LOOKS like, and a
// difference here is a visible difference between two reports of the same
// drinking.
// =============================================================================

class ReportChartVectorTest {

    companion object {
        val VECTORS: JSONObject = SharedTestVectors.load("report-chart")
        const val EPS = 1e-9

        fun JSONArray.objects(): Sequence<JSONObject> =
            (0 until length()).asSequence().map { getJSONObject(it) }

        fun JSONArray.ints(): List<Int> = (0 until length()).map { getInt(it) }

        fun JSONArray.doubles(): List<Double> = (0 until length()).map { getDouble(it) }
    }

    /**
     * A bucket with no value and a bucket with a zero value both draw nothing;
     * anything above zero draws at least the two-percent floor. The Swift port
     * runs the same cases.
     */
    @Test
    fun `barHeight matches the shared vectors`() {
        VECTORS.getJSONArray("barHeight").objects().forEach { case ->
            val value = if (case.isNull("value")) null else case.getDouble("value")
            assertEquals(
                case.getString("description"),
                case.getDouble("expected"),
                ReportChart.barHeight(value, case.getDouble("ceiling")),
                EPS,
            )
        }
    }

    /** The 100 % mark of each chart: a `limit` in the case means the trend chart. */
    @Test
    fun `ceiling matches the shared vectors`() {
        VECTORS.getJSONArray("ceiling").objects().forEach { case ->
            val tallest = case.getDouble("tallest")
            val actual = if (case.has("limit")) {
                ReportChart.trendCeiling(tallest, case.getDouble("limit"))
            } else {
                ReportChart.barCeiling(tallest)
            }
            assertEquals(case.getString("description"), case.getDouble("expected"), actual, EPS)
        }
    }

    /**
     * The ring's three SVG attributes per slice. Strings, not numbers: the decimal
     * separator is part of what is pinned, because a comma turns one
     * `stroke-dasharray` into four values and paints the ring solid.
     */
    @Test
    fun `donutSlices matches the shared vectors`() {
        VECTORS.getJSONArray("donut").objects().forEach { case ->
            val expected = case.getJSONArray("expected").objects().toList()
            val actual = ReportChart.donutSlices(case.getJSONArray("fractions").doubles())
            assertEquals(case.getString("description"), expected.size, actual.size)
            expected.forEachIndexed { index, slice ->
                val where = "${case.getString("description")} [slice $index]"
                assertEquals(where, slice.getString("dash"), actual[index].dash)
                assertEquals(where, slice.getString("gap"), actual[index].gap)
                assertEquals(where, slice.getString("offset"), actual[index].offset)
            }
        }
    }

    @Test
    fun `pct matches the shared vectors`() {
        VECTORS.getJSONArray("pct").objects().forEach { case ->
            assertEquals(
                case.getString("description"),
                case.getDouble("expected"),
                ReportChart.percent(case.getDouble("value"), case.getDouble("max")),
                EPS,
            )
        }
    }

    @Test
    fun `labelIndices matches the shared vectors`() {
        VECTORS.getJSONArray("labelIndices").objects().forEach { case ->
            assertEquals(
                case.getString("description"),
                case.getJSONArray("expected").ints(),
                ReportChart.labelIndices(case.getInt("count")).toList(),
            )
        }
    }

    @Test
    fun `sundayIndices matches the shared vectors`() {
        VECTORS.getJSONArray("sundayIndices").objects().forEach { case ->
            val dates = case.getJSONArray("dates")
            assertEquals(
                case.getString("description"),
                case.getJSONArray("expected").ints(),
                ReportChart.sundayIndices((0 until dates.length()).map { dates.getString(it) }),
            )
        }
    }

    /** Equal distances are what the Sundays are for; a leap year covers every month's length. */
    @Test
    fun `the labels of a month stand seven bars apart`() {
        (1..12).map { YearMonth.of(2028, it) }.forEach { month ->
            val dates = (1..month.lengthOfMonth()).map { month.atDay(it).toString() }
            val labelled = ReportChart.sundayIndices(dates)
            assertTrue(month.toString(), labelled.size >= 4)
            assertTrue(month.toString(), labelled.zipWithNext().all { (left, right) -> right - left == 7 })
        }
    }

    @Test
    fun `categoryColor matches the shared vectors`() {
        VECTORS.getJSONArray("categoryColor").objects().forEach { case ->
            assertEquals(
                case.getString("categoryName"),
                case.getString("expected"),
                ReportPalette.color(case.getString("categoryName")),
            )
        }
    }

    // ── abbreviateWeekday ────────────────────────────────────────────────────
    //
    // The unit of the two-character cut, not the CLDR names themselves: those come
    // from the platform and differ by OS version, so the vectors feed the function
    // fixed strings instead. The combining-accent and surrogate-pair cases are the
    // ones where a grapheme-based cut would disagree.

    @Test
    fun `abbreviateWeekday matches the shared vectors`() {
        VECTORS.getJSONArray("abbreviateWeekday").objects().forEach { case ->
            assertEquals(
                case.getString("description"),
                case.getString("expected"),
                abbreviateWeekday(case.getString("symbol")),
            )
        }
    }

    /**
     * The step is a 32-bit Float, and the truncation that follows lands on other
     * indices than the same arithmetic in Double would. Sixteen of the first four
     * hundred series lengths differ, `n = 32` — a month of daily buckets — among
     * them. If this test ever fails, someone widened the Float and the iOS report
     * now draws a different axis than this one.
     */
    @Test
    fun `the step is a Float and it matters`() {
        assertEquals(
            listOf(0, 4, 8, 13, 17, 22, 26, 30, 31),
            ReportChart.labelIndices(32).toList(),
        )

        val target = 8
        val doubleStep = ((32 - 1).toDouble() / (target - 1)).coerceAtLeast(1.0)
        val inDouble = (0 until target)
            .map { (it * doubleStep).toInt().coerceAtMost(31) }
            .toSortedSet()
            .apply { add(31) }

        assertNotEquals(
            "if these ever agree, the Float in labelIndices has been lost",
            inDouble.toList(),
            ReportChart.labelIndices(32).toList(),
        )
    }
}
