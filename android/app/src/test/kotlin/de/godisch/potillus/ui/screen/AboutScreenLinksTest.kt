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
package de.godisch.potillus.ui.screen

import de.godisch.potillus.domain.SharedTestVectors
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The addresses the About screen opens in the browser.
 *
 * The store listing names the privacy policy too, and the reviewers of both stores
 * compare what they find there with what the app shows. Two copies of an address
 * drift apart unnoticed, because a wrong one still opens a page.
 */
class AboutScreenLinksTest {

    @Test fun `the privacy policy is the one the store listing names`() {
        val listed = SharedTestVectors.repositoryFile("fastlane/metadata/ios/en-US/privacy_url.txt").trim()
        assertEquals(listed, PRIVACY_POLICY)
    }
}
