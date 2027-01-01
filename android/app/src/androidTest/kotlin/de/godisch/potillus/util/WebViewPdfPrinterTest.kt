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
package de.godisch.potillus.util

import android.content.Context
import android.content.ContextWrapper
import android.util.AndroidRuntimeException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

// =============================================================================
// WebViewPdfPrinterTest – a device that cannot print must say so
// =============================================================================
//
// WHY ON-DEVICE?
//   The failures arise in WebView and PrintManager, which exist only on Android.
//
// HOW A CAPABLE DEVICE PLAYS AN INCAPABLE ONE
//   The printer reaches both system parts through the Context it is given. Each
//   test passes a Context that fails at one of them, so the emulator needs no
//   special image and no package has to be disabled.
//
// The contexts are fields rather than locals: the printer holds its context only
// weakly until the page has loaded, and gives up silently once it is gone.
// =============================================================================

@RunWith(AndroidJUnit4::class)
class WebViewPdfPrinterTest {

    private val target: Context = ApplicationProvider.getApplicationContext()

    /** Fails where the platform does without a WebView package: in the constructor call. */
    private val withoutWebView = object : ContextWrapper(target) {
        override fun getApplicationContext(): Context = throw AndroidRuntimeException("no WebView")
    }

    /** Offers every system service but the print service. */
    private val withoutPrintService = object : ContextWrapper(target) {
        override fun getSystemService(name: String): Any? = if (name == Context.PRINT_SERVICE) null else super.getSystemService(name)
    }

    /** Prints a minimal page with [context] and returns the failure reported for it. */
    private fun failureOf(context: Context): Exception {
        val failure = AtomicReference<Exception>()
        val reported = CountDownLatch(1)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            WebViewPdfPrinter.print(context, "<p>Report</p>", "report.pdf") {
                failure.set(it)
                reported.countDown()
            }
        }
        assertTrue("no failure was reported", reported.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
        return failure.get()
    }

    @Test fun aMissingWebViewIsReported() {
        assertTrue(failureOf(withoutWebView) is AndroidRuntimeException)
    }

    @Test fun aMissingPrintServiceIsReported() {
        assertTrue(failureOf(withoutPrintService) is IllegalStateException)
    }

    /**
     * The real print service refuses a Context that is no Activity, or returns null on
     * an image without printing support. Either way no dialog opens, and that is an
     * [IllegalStateException] here.
     */
    @Test fun aDialogThatDoesNotOpenIsReported() {
        assertTrue(failureOf(target) is IllegalStateException)
    }

    private companion object {
        /** Generous: the first WebView of a process loads its provider. */
        const val TIMEOUT_SECONDS = 30L
    }
}
