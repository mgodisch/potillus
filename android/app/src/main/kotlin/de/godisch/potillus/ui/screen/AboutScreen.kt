// vim: set et ts=4 sw=4:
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
// =============================================================================

package de.godisch.potillus.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import de.godisch.potillus.BuildConfig
import de.godisch.potillus.R
import de.godisch.potillus.ui.component.MessageDialog
import de.godisch.potillus.ui.component.SectionCard

// =============================================================================
// AboutScreen — the app's name, version, privacy policy, and the licenses it must
// show.
//
// Reached from the overflow menu. The twin of the iOS AboutScreen: same
// chapters, same wording, same order. What differs is the component list, and
// only because the two packages genuinely contain different libraries.
//
// WHY THE WHOLE SCREEN IS ENGLISH, NOT LOCALISED
//   License text is a legal artifact: paraphrasing or machine-translating it
//   changes its meaning, and a translated license is not the license. Once the
//   license prose is fixed English, translating the labels AROUND it would give
//   a screen that switches language halfway down. So the whole body is fixed
//   English string literals — the same treatment the codebase gives fixed tokens
//   like Text("ml"). Only the TITLE IN THE OVERFLOW MENU is localised (R.string
//   .about, "Über" in German): that label is navigation, not license text, and a
//   user has to recognise it to get here. The screen's own top bar then says
//   "About", in English, because it is the first line of an English document.
//
// WHY THE LICENSE CHAPTER IS NOT THE FILE HEADER VERBATIM
//   The first three paragraphs are exactly the GPL notice every source file
//   carries. The fourth is not: the file headers end with a POINTER — "any such
//   permissions ... are stated in the accompanying COPYING.md file" — which
//   would send a reader to a file that is not on their phone. The actual App
//   Store Distribution Exception text from COPYING.md stands here instead: the
//   permission is stated where it is read, which is what GPL section 7 asks for.
//
// WHY THE COMPONENT LIST IS SHORTER THAN COPYING.md
//   Only what the APK REDISTRIBUTES is listed. Build- and test-time
//   dependencies carry no redistribution obligation, and the fonts and badge
//   artwork behind the store listing are rasterised into a PNG at build time —
//   the font files themselves never leave the repository. COPYING.md remains the
//   exhaustive inventory and travels with the source.
// =============================================================================

/**
 * The canonical source repository, offered on the License card so the GPL's
 * "you may study and redistribute this" is one tap away rather than a claim the
 * reader has to take on trust.
 *
 * GitLab, not the GitHub mirror: the mirror is push-only and carries no
 * development. The same address is the store listing's marketing and support URL
 * (`fastlane/metadata/android/<locale>/`), and the iOS twin holds it as
 * `AppInfo.sourceRepository`.
 *
 * The path is written with `<locale>` rather than a glob on purpose. A star
 * between two slashes reads as a comment OPENER, and Kotlin block comments
 * NEST: that opener would swallow the terminator below as its own, leaving this
 * comment running to the end of the file. The compiler reports that as an
 * unclosed comment on the file's last line — nowhere near the KDoc that causes
 * it.
 */
private const val SOURCE_REPOSITORY = "https://gitlab.com/godisch/potillus"

/**
 * The privacy policy. Both stores require a way to it inside the app, beside the
 * address in the store listing, and both must lead to the same document:
 * `AboutScreenLinksTest` compares this one with the listing's `privacy_url.txt`.
 * The iOS twin holds it as `AppInfo.privacyPolicy`.
 */
internal const val PRIVACY_POLICY = "https://gitlab.com/godisch/potillus/-/blob/main/PRIVACY.md"

/**
 * The About screen: the app's name and version, the way to the privacy policy, its
 * license stated in full, and the licenses of the components compiled into the APK — each linking to its
 * verbatim text. Twin of the iOS AboutScreen.
 *
 * @param onOpenGpl3    Invoked for the "GNU General Public License" link in the
 *                      License chapter (pushes `R.raw.license_gpl3`).
 * @param onOpenApache2 Invoked for the "Apache License 2.0" link (pushes
 *                      `R.raw.license_apache2`).
 * @param onOpenGpl2    Invoked for the "GNU General Public License, version 2"
 *                      link (pushes `R.raw.license_gpl2`).
 * @param onBack        Invoked when the Up arrow is tapped.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(
    onOpenGpl3: () -> Unit = {},
    onOpenApache2: () -> Unit = {},
    onOpenGpl2: () -> Unit = {},
    onOpenBsd3: () -> Unit = {},
    onBack: () -> Unit = {},
) {
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                // "About", not stringResource(R.string.about): the screen body is
                // an English document, so its own title is too. The MENU entry
                // that leads here is localised.
                title = { Text("About") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                            tint = MaterialTheme.colorScheme.onPrimary,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    titleContentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            )
        },
    ) { paddingValues ->
        val scroll = rememberScrollState()
        // Resolved here rather than inside the card: a CompositionLocal is read
        // in the composable that uses it, and the links to the privacy policy and
        // the source code are the places on this screen that leave the app.
        val uriHandler = LocalUriHandler.current
        var unopenedAddress by rememberSaveable { mutableStateOf<String?>(null) }

        /**
         * Hands [address] to the browser, or shows it if there is none.
         *
         * On a phone without a browser, or with a disabled one, the handler throws,
         * which would end the app. Shown instead, the address can be copied and
         * opened elsewhere.
         */
        fun openAddress(address: String) {
            try {
                uriHandler.openUri(address)
            } catch (_: IllegalArgumentException) {
                unopenedAddress = address
            }
        }
        unopenedAddress?.let { address ->
            MessageDialog(
                title = "No app found that opens this link",
                message = address,
                onDismiss = { unopenedAddress = null },
            )
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(scroll)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Identity: the Latin title of the work and the version. The version
            // drops any build suffix, as the report footer does.
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
            )
            Text(
                text = "Version ${BuildConfig.VERSION_NAME.substringBefore("-")}",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
            )

            HorizontalDivider()

            // Ahead of the license, not among its links: a reader who looks for the
            // privacy policy must not have to read past four paragraphs of GPL.
            SectionHeading("Privacy")
            SectionCard(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                BodyText(
                    "Libellus Potionis collects no personal data and makes no " +
                        "network connections. Everything you enter stays on this " +
                        "device unless you decide otherwise.",
                )
                HorizontalDivider()
                CardLink("Privacy policy") { openAddress(PRIVACY_POLICY) }
            }

            SectionHeading("License", Modifier.padding(top = 12.dp))
            // spacedBy, because SectionCard's default Arrangement.Top butts the
            // paragraphs together with NO gap at all -- which reads as tighter
            // than the leading INSIDE a paragraph, so the text looks like one
            // block that occasionally starts a new line. A paragraph break has to
            // be wider than a line break to be a paragraph break.
            //
            // 12dp, matching the gap the enclosing Column puts BETWEEN the cards,
            // so the rhythm does not change when the eye crosses a card edge. The
            // value applies to every child alike, so the rule above the link is
            // held off the last paragraph by the same amount -- one number, not
            // two to keep in step.
            SectionCard(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // Paragraphs one to three: the GPL notice, word for word as every
                // source file carries it.
                BodyText(
                    "This program is free software: you can redistribute it and/or " +
                        "modify it under the terms of the GNU General Public License as " +
                        "published by the Free Software Foundation, either version 3 of " +
                        "the License, or (at your option) any later version.",
                )
                BodyText(
                    "This program is distributed in the hope that it will be useful, " +
                        "but WITHOUT ANY WARRANTY; without even the implied warranty of " +
                        "MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the " +
                        "GNU General Public License for more details.",
                )
                BodyText(
                    "You should have received a copy of the GNU General Public License " +
                        "along with this program. If not, see https://www.gnu.org/licenses/.",
                )
                // Paragraph four: the exception itself, from COPYING.md.
                BodyText(
                    "As an additional permission under section 7 of the GNU General " +
                        "Public License, version 3, you are allowed to distribute the " +
                        "software through an app store, even if that store has " +
                        "restrictive terms and conditions that are incompatible with the " +
                        "GPL, provided that the source is also available under the GPL " +
                        "with or without this permission through a channel without those " +
                        "restrictive terms and conditions.",
                )
                HorizontalDivider()
                // Above the license text's own link, because it answers the
                // question the four paragraphs raise: the GPL grants the right to
                // study and redistribute the source, and this is where the source
                // is. The label stays English like every other label on this card
                // -- see the file header on why the license chapter is not
                // localised.
                //
                // The URI handler hands the address to the system browser. The app
                // declares no INTERNET permission, and that stays true: opening a
                // URL is the system's work, not this app's.
                CardLink("Source code") { openAddress(SOURCE_REPOSITORY) }
                CardLink("GNU General Public License v3", onClick = onOpenGpl3)
            }

            SectionHeading("Open-source components", Modifier.padding(top = 12.dp))
            SectionCard(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                BodyText(
                    "Under the Apache License 2.0: AndroidX / Jetpack (Copyright © The " +
                        "Android Open Source Project); the Kotlin standard library and " +
                        "the kotlinx libraries (Copyright © JetBrains s.r.o. and " +
                        "contributors); Okio (Copyright © Square, Inc.); Guava " +
                        "ListenableFuture (Copyright © The Guava Authors); and JSpecify " +
                        "(Copyright © The JSpecify Authors).",
                )
                HorizontalDivider()
                CardLink("Apache License 2.0", onClick = onOpenApache2)
            }
            SectionCard(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                BodyText(
                    "Under the GNU General Public License, version 2, with the OpenJDK " +
                        "Classpath Exception: desugar_jdk_libs (Copyright © Oracle and/or " +
                        "its affiliates and The Android Open Source Project). Only the " +
                        "backported java.time classes selected by core-library desugaring " +
                        "are included. The Classpath Exception permits linking these " +
                        "classes into an independent work without extending the GPLv2 to " +
                        "it.",
                )
                HorizontalDivider()
                CardLink("GNU General Public License v2", onClick = onOpenGpl2)
            }
            SectionCard(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                BodyText(
                    "Under the BSD 3-Clause License: " +
                        "desugar_jdk_libs_configuration (Copyright © 2016, the R8 " +
                        "project authors). It ships beside desugar_jdk_libs above: " +
                        "besides the rewriting recipe D8 reads at build time, it " +
                        "carries the conversion classes that run on the device " +
                        "whenever desugared types meet a platform API.",
                    // Same reason as the link below: "BSD" is spoken as a currency.
                    spoken = "Under the Berkeley Software Distribution 3-Clause " +
                        "License: desugar_jdk_libs_configuration (Copyright © 2016, " +
                        "the R8 project authors). It ships beside desugar_jdk_libs " +
                        "above: besides the rewriting recipe D8 reads at build time, " +
                        "it carries the conversion classes that run on the device " +
                        "whenever desugared types meet a platform API.",
                )
                HorizontalDivider()
                // "BSD" reaches a speech synthesiser as the ISO currency code for
                // the Bahamian dollar — "three Bahamian dollar clause license".
                // Spelled out it is both unambiguous and the name the licence
                // actually carries.
                CardLink(
                    "BSD 3-Clause License",
                    spoken = "Berkeley Software Distribution 3-Clause License",
                    onClick = onOpenBsd3,
                )
            }
        }
    }
}

/**
 * A chapter heading, in the app's primary colour.
 *
 * @param text     The heading.
 * @param modifier Applied to the heading. Chapters after the first pass extra top
 *                 padding: the enclosing Column spaces every child by 12dp alike,
 *                 which is right BETWEEN cards but too tight for a new chapter
 *                 starting under the previous one's card. A heading needs more air
 *                 above it than below it to belong to what follows.
 */
@Composable
private fun SectionHeading(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
}

/**
 * One paragraph of the screen's fixed English prose.
 *
 * Body text, NOT monospaced: these are sentences to read, not a code listing.
 * And bodyMedium, matching [MarkdownText] — the license viewers this screen
 * links to render their text at that size, so tapping a link must not appear to
 * change the typeface.
 */
@Composable
private fun BodyText(text: String, spoken: String? = null) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        // clearAndSetSemantics is not needed: a Text without a stated description
        // speaks its own text, and a stated one replaces nothing — so the spoken
        // form goes on through `semantics` only when there IS one, and the plain
        // case stays untouched.
        modifier = spoken?.let { Modifier.clearAndSetSemantics { contentDescription = it } }
            ?: Modifier,
    )
}

/**
 * A tappable line at the foot of a card, opening the document or address it names.
 *
 * A [TextButton] rather than an inline `AnnotatedString` link: the paragraphs
 * above are fixed literals, and threading a `LinkAnnotation` through them would
 * mean splitting each sentence around its link. A button on its own line names
 * the target and is a bigger touch target.
 *
 * The name is deliberately not `LicenseLink`: the License card ends with two of
 * these, one pointing at the GPL text and one at the source repository, and only
 * the first of them opens a license.
 */
@Composable
// `spoken` before `onClick`, not after: a trailing lambda binds to the LAST
// parameter, so `CardLink("Source code") { … }` would hand the lambda to `spoken`
// and leave `onClick` unfilled. Kotlin's own convention puts the function last for
// exactly this reason.
private fun CardLink(text: String, spoken: String = text, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth()
            .semantics { contentDescription = spoken },
    ) {
        // Hidden, not cleared: a description on the button is read IN ADDITION
        // to the text inside it.
        Text(text, modifier = Modifier.semantics { hideFromAccessibility() })
    }
}
