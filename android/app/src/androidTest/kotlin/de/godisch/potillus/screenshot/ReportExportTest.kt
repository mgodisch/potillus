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
package de.godisch.potillus.screenshot

// =============================================================================
// ReportExportTest.kt — per-locale PDF report export through the print dialog
// =============================================================================
//
// WHAT THIS PRODUCES
//   The two report pages that the store pipeline needs (07_report_page_1 /
//   08_report_page_2) are rasterized by `make screenshots-pdf-android` from a per-locale
//   source PDF `fastlane/report-pdf/android/potillus_report_<locale>.pdf`. Extracting them
//   by hand is tedious. This test drives the export ONCE per locale and confirms
//   the two system dialogs itself. The file name is pre-filled with the locale
//   (see WHY THE LOCALE FILE NAME below).
//
// WHY THROUGH THE SYSTEM DIALOGS (and not silently)
//   The production export goes through the platform print framework on purpose:
//   a WebView produces a PrintDocumentAdapter and PrintManager.print() hands it
//   to the SYSTEM print UI, where the user picks "Save as PDF" (see
//   util/WebViewPdfPrinter). Driving that adapter silently to a file needs a
//   non-public-API hack.
//
// HOW THE DIALOGS ARE CONFIRMED
//   Two taps lead to the file: the round button of the print dialog, then "Save" in
//   the file picker. Both are found by their RESOURCE ID, so no label has to be
//   known in any language. The labels do not change during the run either: the
//   report's language comes from a Context, the device keeps its own.
//
//   A vendor may ship dialogs of its own, where the ids lead nowhere. The test then
//   leaves the dialog open and waits for a human to confirm it, and the run goes on
//   once the app is in the foreground again.
//
// WHY THE LOCALE FILE NAME (test-only, production untouched)
//   The print framework offers the print-job name as the default file name in the
//   "Save as PDF" dialog. Production (StatsViewModel.exportPdf) uses a timestamped
//   name via PdfReportBuilder.jobName(Instant.now()) and is NOT changed. This test
//   instead calls the print path directly with jobName = "potillus_report_<loc>.pdf",
//   so the dialog pre-fills exactly the name the store pipeline expects. The locale name therefore lives entirely in this
//   androidTest source set.
//
// HOW IT IS INVOKED (and why it is inert otherwise)
//   Only `make report-pdfs-android` runs it, once per locale. That target is a step
//   of `make screenshots-android` and can be run alone:
//
//       adb shell am instrument -w \
//         -e class de.godisch.potillus.screenshot.ReportExportTest \
//         -e reportExport true -e testLocale <locale> \
//         de.godisch.potillus.debug.test/androidx.test.runner.AndroidJUnitRunner
//
//   Because it takes over the device's print dialog, it must NEVER run in the ordinary
//   `connectedDebugAndroidTest` / `make device-tests-android` gate or during
//   the capture of the in-app shots (screengrab selects this whole package). The guard is a
//   single Assume in [setUp]: without `-e reportExport true` the test is SKIPPED
//   (a JUnit assumption failure, not an error), so no Activity is launched and no
//   dialog opens. That keeps the exclusion self-contained here — no build.gradle
//   or Screengrabfile change is needed.
//
// LOCALE + DATA
//   The report language comes from a Context configured for the requested
//   `testLocale` (PdfReportBuilder reads strings and the formatting locale from
//   the Context), so it is deterministic and independent of the device language.
//   The report content is the canonical demo fixture (../fastlane/demo-backup.json)
//   seeded exactly like ScreenshotTest, so these PDFs match the committed de/en
//   reports (two pages -> 07/08).
// =============================================================================

import android.content.Context
import android.content.res.Configuration
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import de.godisch.potillus.MainActivity
import de.godisch.potillus.PotillusApp
import de.godisch.potillus.data.repository.BackupDayChange
import de.godisch.potillus.domain.LocaleDetector
import de.godisch.potillus.domain.model.AppSettings
import de.godisch.potillus.l10n.SupportedLocales
import de.godisch.potillus.util.BackupManager
import de.godisch.potillus.util.PdfReportBuilder
import de.godisch.potillus.util.WebViewPdfPrinter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import java.util.regex.Pattern

@RunWith(AndroidJUnit4::class)
@ScreenshotOnly
class ReportExportTest {

    private lateinit var app: PotillusApp
    private lateinit var device: UiDevice

    /**
     * Prepares the run and, first of all, GUARDS it: unless the caller passed
     * `-e reportExport true`, the Assume fails and the whole test is skipped
     * before anything else happens (no Activity, no dialog). This is what keeps
     * the export out of the ordinary test and screenshot runs.
     *
     * When the guard passes, the setup mirrors ScreenshotTest.setUp so the report
     * is filled with the same canonical demo data:
     *   1. Await the one-shot preset prepopulation, then seed the demo fixture via
     *      the real repository path (racing that async seeding would duplicate the
     *      preset drinks — see ScreenshotTest for the full rationale).
     *   2. Enable AppSettings.allowScreenshots so MainActivity clears FLAG_SECURE
     *      for the run (keeps the print preview/thumbnail from being a black
     *      secure-window capture; confined to the debug build and reset by
     *      screengrab's data-clear between locales).
     */
    @Before
    fun setUp() {
        // GUARD: only `make report-pdfs-android` sets this.
        assumeTrue(
            "ReportExportTest runs only when invoked with -e reportExport true",
            InstrumentationRegistry.getArguments().getString("reportExport")?.toBoolean() == true,
        )

        // Pin the report's logical "today" to the demo fixture's last day so the
        // date-relative report content (e.g. the current-abstinence streak) is
        // reproducible regardless of the physical device date. Cleared in
        // tearDown(). See ScreenshotClock.
        ScreenshotClock.pin()

        app = ApplicationProvider.getApplicationContext()
        device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

        val json = InstrumentationRegistry.getInstrumentation()
            .context.assets.open(SCREENSHOT_FIXTURE_ASSET)
            .bufferedReader()
            .use { it.readText() }
        val parsed = BackupManager.parseBackupJson(json)
        check(parsed.error == null) { "Demo backup fixture failed to parse: ${parsed.error}" }

        runBlocking {
            // Force the preset drinks to land before the import takes its
            // name-dedup snapshot, so presets are matched by name instead of
            // duplicated (identical to ScreenshotTest.setUp step 1a).
            withTimeout(READY_TIMEOUT_MS) {
                app.drinkRepository.drinks.first { it.size >= parsed.drinks.size }
            }
            // The boundary the fixture's `logicalDate` values were written under.
            // Only the repair of pre-0.85.0 calendar entries reads it; the days
            // themselves are re-derived after the import. The fixture carries a
            // settings block, so the fall-back arm is a guard, not a path.
            val fixtureDayChange = BackupDayChange(
                hour = parsed.settings?.dayChangeHour ?: AppSettings().dayChangeHour,
                minute = parsed.settings?.dayChangeMinute ?: AppSettings().dayChangeMinute,
            )
            app.backupRepository.importReplace(parsed.drinks, parsed.entries, fixtureDayChange)

            // Apply the fixture's settings. Without this step the report and the
            // screens would show whatever the device's store happens to hold - on
            // a reused emulator not the defaults a fresh install carries.
            val settings = checkNotNull(parsed.settings) {
                "$SCREENSHOT_FIXTURE_ASSET carries no settings block"
            }
            with(app.appPreferences) {
                setTheme(settings.themeMode)
                setDayChangeTime(settings.dayChangeHour, settings.dayChangeMinute)
                setDailyLimit(settings.dailyLimitGrams)
                setWeeklyLimit(settings.weeklyLimitGrams)
                setMaxDrinkDaysPerWeek(settings.maxDrinkDaysPerWeek)
                setStatsFromDate(settings.statsFromDate)
                setBiometric(settings.biometricEnabled)
                setAlternativeStatusSymbols(settings.alternativeStatusSymbols)
                setLanguage(settings.language)
                setWeightKg(settings.weightKg)
            }

            // Last, and NOT from the fixture: the capture needs FLAG_SECURE cleared
            // whatever the fixture says, and the fixture's own value would otherwise
            // decide it.
            app.appPreferences.setAllowScreenshots(true)
        }
    }

    /**
     * Clears the pinned capture clock so the fixed "today" cannot leak into other
     * instrumented tests sharing this process. Runs even when the `@Before` guard
     * skipped the test, which is harmless (it just re-nulls an already-null field).
     */
    @After
    fun tearDown() {
        ScreenshotClock.unpin()
    }

    /**
     * Builds the localized report HTML from the demo data, launches [MainActivity]
     * (the print dialog needs an Activity context and a foreground window), opens
     * the system "Save as PDF" dialog with a locale-named print job, and saves the
     * file through it. Once the app is in the foreground again, the instrumentation
     * returns and `make report-pdfs-android` advances to the next locale.
     */
    @Test
    fun exportLocalizedReport() {
        val loc = reportLocaleTag()
        val ctx = localizedContext()

        // Assemble the report exactly like StatsViewModel.exportPdf, but over the
        // FULL demo history (the report derives its period from the entries it is
        // given) and with a Context pinned to the target locale so strings and
        // number/date formatting are deterministic.
        val html = runBlocking {
            val settings = app.appPreferences.settingsFlow.first()
            val entries = app.entryRepository.getInRange(RANGE_FROM, RANGE_TO)
            check(entries.isNotEmpty()) { "Demo fixture produced no entries for '$loc'." }
            val drinks = app.drinkRepository.drinks.first()
            PdfReportBuilder.buildHtml(ctx, entries, drinks, settings)
        }

        val jobName = "potillus_report_$loc.pdf"

        ActivityScenario.launch(MainActivity::class.java).use {
            // A launched ActivityScenario is RESUMED; give the first frame a moment
            // to settle, then open the print dialog from the Activity (main thread).
            device.waitForIdle()
            it.onActivity { activity ->
                WebViewPdfPrinter.print(activity, html, jobName, onFailure = { failure -> throw failure })
            }
            saveThroughSystemDialogs(loc, jobName)
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /**
     * Confirms the print dialog and the file picker behind it, then blocks until the
     * app is in the foreground again.
     *
     *   1. After [WebViewPdfPrinter.print] the WebView lays the HTML out
     *      asynchronously and PrintManager opens the system print UI, which covers
     *      our Activity. Its round button appears once the preview is complete.
     *   2. That button opens the file picker with [jobName] filled in. "Save" writes
     *      the file and closes both dialogs, and our Activity returns.
     *
     * The button of the print dialog is tapped only while it offers a PDF. With a
     * real printer selected the same button would print the report. Its description
     * is localized, but "PDF" is part of it in nearly every language; where it is
     * not, the report is saved by hand.
     *
     * If a button is missing, the dialog stays open and a human can finish it; the
     * long timeout at the end leaves the time for that.
     */
    private fun saveThroughSystemDialogs(loc: String, jobName: String) {
        val saved = tap(PRINT_BUTTON) { it.contentDescription?.contains("PDF", ignoreCase = true) == true } &&
            tap(SAVE_BUTTON)
        if (!saved) {
            println("report-pdfs[$loc]: please save \"$jobName\" by hand; the dialog has no known button.")
        }
        val pkg = InstrumentationRegistry.getInstrumentation().targetContext.packageName
        device.wait(Until.hasObject(By.pkg(pkg)), HUMAN_TIMEOUT_MS)
        device.waitForIdle()
    }

    /**
     * Waits for [button], taps it and returns `true`, or returns `false` if it does
     * not show up in time.
     *
     * On a slow emulator the system may ask in between whether to close an app that
     * does not respond. That question covers the dialog, so it is answered with
     * "Wait" whenever it is seen.
     *
     * @param button     The button, described by its resource id.
     * @param isExpected Whether the button found does what the caller wants. While it
     *                   does not, the search goes on.
     */
    private fun tap(button: BySelector, isExpected: (UiObject2) -> Boolean = { true }): Boolean {
        val deadline = SystemClock.uptimeMillis() + DIALOG_TIMEOUT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            try {
                device.findObject(NOT_RESPONDING_WAIT)?.click()
                val found = device.findObject(button)
                if (found != null && isExpected(found)) {
                    found.click()
                    return true
                }
            } catch (_: StaleObjectException) {
                // The dialog was redrawn between finding and using the button. The
                // next round finds the new one.
            }
            SystemClock.sleep(POLL_MS)
        }
        return false
    }

    /**
     * The locale tag used BOTH for the file name and for content localization,
     * taken from the `testLocale` instrumentation argument that `make report-pdfs-android`
     * passes (one of the store-locale directory names, e.g. "de-DE", "fr",
     * "zh-CN"). screengrab-style callers may spell it "de_DE"; normalize to '-'.
     * Falls back to the device locale if the argument is somehow absent.
     */
    private fun reportLocaleTag(): String {
        val raw = InstrumentationRegistry.getArguments().getString("testLocale")
        return raw?.replace('_', '-') ?: Locale.getDefault().toLanguageTag()
    }

    /**
     * A Context whose resources resolve in the run's target APP language, so
     * [PdfReportBuilder.buildHtml] renders both its strings and its
     * locale-formatted numbers/dates exactly as the app itself would.
     *
     * The raw store code from [reportLocaleTag] names the OUTPUT FILE (it must
     * match the store-locale directory); the CONTENT is resolved through
     * [LocaleDetector.detect] — the same mapping the app applies — because the
     * two ecosystems differ for Norwegian (store `no-NO` vs resource tag `nb`),
     * a pair Android's resource matcher does not bridge: raw-code resolution
     * would silently produce an ENGLISH sample report for the Norwegian listing
     * (see ScreenshotTest.localizedContext).
     */
    private fun localizedContext(): Context {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val appTag = LocaleDetector.detect(
            Locale.forLanguageTag(reportLocaleTag()),
            SupportedLocales.TAGS,
        )
        val config = Configuration(base.resources.configuration)
        config.setLocale(Locale.forLanguageTag(appTag))
        return base.createConfigurationContext(config)
    }

    private companion object {
        /** Demo fixture file name inside the (generated) androidTest assets. */
        const val SCREENSHOT_FIXTURE_ASSET = "screenshot-fixture.json"

        /** Wide date window so getInRange returns the ENTIRE demo history. */
        const val RANGE_FROM = "0001-01-01"
        const val RANGE_TO = "9999-12-31"

        // ── System dialogs ────────────────────────────────────────────────────

        /** The round button of the print dialog (AOSP `print_activity.xml`). */
        val PRINT_BUTTON: BySelector = By.res("com.android.printspooler", "print_button").enabled(true)

        /**
         * "Save" in the file picker. The id is one that many Android dialogs share, so
         * the package has to match as well; Google's own builds put `google` into it.
         */
        val SAVE_BUTTON: BySelector = By.res("android", "button1")
            .pkg(Pattern.compile("com\\.(google\\.)?android\\.documentsui"))
            .enabled(true)

        /** "Wait" in the "isn't responding" dialog (AOSP `app_anr_dialog.xml`). */
        val NOT_RESPONDING_WAIT: BySelector = By.res("android", "aerr_wait")

        // ── Timing constants ──────────────────────────────────────────────────

        /** Preset-prepopulation await guard (matches ScreenshotTest). */
        const val READY_TIMEOUT_MS = 15_000L

        /** How long to look for one button; generous, for emulators on a slow host. */
        const val DIALOG_TIMEOUT_MS = 120_000L

        /** Pause between two looks at the screen. */
        const val POLL_MS = 500L

        /** How long saving may take, by hand if need be (no time pressure). */
        const val HUMAN_TIMEOUT_MS = 300_000L
    }
}
