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
package de.godisch.potillus

// =============================================================================
// MainActivity.kt – Single Activity; biometric gate; ViewModel factory
// =============================================================================
//
// SINGLE-ACTIVITY PATTERN:
//   The entire app lives in one Activity. Screens are Compose composables
//   managed by the Navigation component, NOT separate Activities or Fragments.
//   This avoids the overhead of activity transitions and simplifies state sharing.
//
// STARTUP SEQUENCE:
//   1. onCreate() reads the biometric preference from DataStore (one-shot read).
//      If the settings cannot be read, UiGate becomes UNREADABLE: the app shows a
//      message with a "Try again" button and stays closed, because it does not
//      know whether a lock is set. The button repeats this step.
//      Steps 2 and 3 wait until the Activity is started; see openGate().
//   2. If biometric is enabled:
//      a. Set UiGate to BIOMETRIC (blank screen – no UI shown yet).
//      b. Show the BiometricPrompt — WITHOUT first asking whether the device
//         can still authenticate. If it cannot (the user removed every
//         biometric and the screen lock after arming the lock), the prompt
//         reports an error and step d applies: the app does not open. That is
//         the FAIL-CLOSED rule SECURITY.md states for both platforms; the iOS
//         port leaves its cover up in the same case.
//      c. On success: set UiGate to READY.
//      d. On error/cancel: finish() the Activity.
//   3. If biometric is disabled: set UiGate to READY immediately — unless the app
//      was locked from the menu and not unlocked since. That lock is stored
//      (IAppPreferences.isLockedByHand) and leads to step 2 as well.
//   4. setContent observes UiGate; only renders MainContent when READY.
//      LOADING: shows a centered CircularProgressIndicator.
//      BIOMETRIC: shows a blank surface (no data visible behind the prompt).
//      UNREADABLE: shows the message from step 1.
//      READY: renders the full AppNavigation.
//
// RE-AUTHENTICATION AFTER BACKGROUNDING:
//   When biometric lock is enabled the app should not display data if the
//   user returns after a period of inactivity. Two sub-problems are solved:
//
//   a) Double-prompt on rotation:
//      `_uiGate` resets to LOADING on every Activity recreation. Without a
//      guard, `onCreate` would call showBiometricPrompt() again on rotation,
//      producing two overlapping system dialogs. The companion-object flag
//      `isAuthenticatedThisSession` persists across recreations (it is tied
//      to the class, not the instance) and prevents the second prompt.
//
//   b) Re-auth after inactivity:
//      `onStop` records `backgroundedAt` (unless it is a config change – that
//      would incorrectly count a rotation as an inactivity period). `onStart`
//      checks the elapsed time; once it reaches AppLock.REAUTH_THRESHOLD_MS
//      the flag is cleared and the prompt is shown again.
//
//   Two pictures of the old content can reach the screen on such a return, before
//   the blank surface of the gate does:
//
//   c) The system's picture. Android photographs the app when it goes to the
//      background and shows that picture until the app has drawn its first frame.
//      With FLAG_SECURE set the picture is empty, but "Allow screenshots" clears
//      the flag. See protectWindow().
//
//   d) The app's own first frame. The screens and open dialogs are still composed,
//      and Compose replaces them only when it gets to the next recomposition. See
//      discardContent().
//
// VIEWMODEL FACTORY (MainContent):
//   Jetpack's ViewModelProvider needs a Factory to create ViewModels that have
//   constructor parameters (repositories, preferences). The anonymous Factory
//   object maps each ViewModel class to its constructor. This is the manual
//   alternative to Hilt/Koin dependency injection.
//
// "by lazy" AND "by remember":
//   - `remember { factory }` keeps the Factory instance across recompositions
//     so it is not recreated on every render.
//   - `viewModel<T>(factory = factory)` retrieves or creates the ViewModel from
//     the ViewModelStore (which survives configuration changes).
// =============================================================================

import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.*
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.withStarted
import de.godisch.potillus.BuildConfig
import de.godisch.potillus.domain.AppLock
import de.godisch.potillus.ui.component.SettingsUnreadableNotice
import de.godisch.potillus.ui.nav.AppNavigation
import de.godisch.potillus.ui.screen.*
import de.godisch.potillus.ui.theme.PotillusTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    /**
     * Controls which UI layer is rendered before the app is ready.
     *
     * This enum drives a gate mechanism rather than just a boolean so that
     * future states (e.g. PIN entry) can be added without changing the `when`
     * structure in `setContent`.
     *
     * - [LOADING]   → blank screen with spinner while settings are read
     *                 asynchronously from DataStore (typically < 100 ms).
     * - [BIOMETRIC] → blank screen while the biometric/device-credential prompt
     *                 is displayed (no app data visible behind the system UI).
     * - [UNREADABLE] → a message and a retry button: the settings cannot be read,
     *                 so whether a lock is set is unknown.
     * - [READY]     → the main navigation UI is fully rendered.
     */
    private enum class UiGate { LOADING, BIOMETRIC, UNREADABLE, READY }

    private val _uiGate = MutableStateFlow(UiGate.LOADING)
    private val uiGate: StateFlow<UiGate> = _uiGate

    /**
     * Set to `true` once the user has authenticated in this process session.
     * Lives in the companion object so it survives Activity recreation on
     * configuration changes (e.g. screen rotation). Reset to `false` by the
     * re-auth logic in [onStart] after a sufficiently long background period.
     *
     * WHY @Volatile?
     *   All reads and writes in the current implementation happen on the main
     *   thread (in [onCreate], [onStart], and the BiometricPrompt callback which
     *   uses [ContextCompat.getMainExecutor]).  There is therefore no actual data
     *   race today.
     *
     *   @Volatile is added as a teaching aid and a defensive measure: it instructs
     *   the JVM to always read the field from main memory rather than from a
     *   CPU-register or thread-local cache, and to flush writes immediately.  Any
     *   future code path that touches this flag from a background thread (e.g. a
     *   deep-link handler or a WorkManager task) will be safe without requiring a
     *   separate code review.  The cost is negligible (a single memory barrier on
     *   every read/write).
     *
     *   Without @Volatile, a developer unfamiliar with this file might copy the
     *   companion-object `var` pattern into a multi-threaded context and introduce
     *   a visibility bug that is very hard to reproduce.
     */
    companion object {
        @Volatile
        private var isAuthenticatedThisSession = false

        /**
         * Monotonic timestamp (from [SystemClock.elapsedRealtime]) recorded in
         * [onStop] when the app is backgrounded; `0` means "not backgrounded /
         * already consumed". elapsedRealtime (not wall clock) is used because it
         * keeps counting during deep sleep and is immune to clock adjustments, so
         * the inactivity threshold holds across an overnight lock.
         *
         * CRITICAL — this lives in the companion object (process-global), NOT as an
         * Activity instance field. Android frequently destroys the Activity while
         * keeping the process cached for hours. With a per-instance timestamp, a
         * recreated Activity would start with `backgroundedAt == 0` while the static
         * [isAuthenticatedThisSession] is still `true`, so [onCreate] would
         * re-reveal the app WITHOUT a prompt no matter how long it had been
         * backgrounded. Keeping the timestamp process-global lets the staleness
         * check in [onCreate] and [onStart] work even across Activity recreation.
         */
        @Volatile
        private var backgroundedAt = 0L

        // The 30-second re-auth threshold is [AppLock.REAUTH_THRESHOLD_MS]:
        // there the arithmetic is testable on the JVM against the shared
        // `test-vectors/app-lock.json`, which the iOS suite asserts too.

        private const val TAG = "MainActivity"
    }

    /**
     * Whether the biometric app lock is currently enabled.
     *
     * Seeded from the initial DataStore read in [openGate] and then kept in sync
     * with the live preference by a [repeatOnLifecycle] collector (also in
     * [onCreate]). [onStart] reads this synchronously to decide whether to trigger
     * inactivity re-auth without an async read (which would be too slow before the
     * first frame). Keeping it reactive — rather than a one-shot cache — means a
     * lock the user switches ON during the same session arms the re-auth path
     * immediately, not only after the next cold start.
     */
    private var biometricEnabled = false

    /** The "Allow screenshots" setting, kept in sync like [biometricEnabled]. */
    private var allowScreenshots = false

    /** Whether the Activity is resumed; see [protectWindow]. */
    private var isInFront = false

    /**
     * Sets up window security, edge-to-edge rendering, the biometric gate and
     * the Compose content tree.
     *
     * Order matters: [WindowManager.LayoutParams.FLAG_SECURE] is applied before
     * [setContent] so the very first rendered frame is already excluded from
     * screenshots and the Recents thumbnail. The biometric decision is
     * made asynchronously from DataStore; until it resolves, the gate stays in
     * [UiGate.LOADING] and only a spinner is shown.
     *
     * @param savedInstanceState Standard Android saved-state bundle (unused here;
     *                           all UI state is held in ViewModels / DataStore).
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Prevent the app's content from appearing in screenshots,
        // screen recordings, and the Android Recents (app-switcher) thumbnail.
        //
        // This app stores health-sensitive data (alcohol consumption diary). Without
        // FLAG_SECURE a quick press of the Recents button exposes the last visible
        // screen to anyone who glances at the device. Screen-sharing tools (Scrcpy,
        // Google Meet screen share) also capture the window unless this flag is set.
        //
        // FLAG_SECURE must be applied BEFORE setContent() to take effect on the very
        // first frame. Applying it later leaves a single un-secured frame visible in
        // Recents during cold start.
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE,
        )

        // Opt into edge-to-edge rendering (mandatory on Android 15+ / API 35+).
        // The window extends behind system bars; composables use Modifier.imePadding()
        // and Modifier.navigationBarsPadding() to handle their own insets.
        // android:windowSoftInputMode="adjustResize" is deprecated and has no place
        // beside it.
        WindowCompat.setDecorFitsSystemWindows(window, false)

        val app = application as PotillusApp

        openGate(app)

        // Bring the stored language and the platform's per-app locale into
        // agreement. It has to run in an Activity, and after super.onCreate();
        // see PotillusApp.reconcileLanguage. A coroutine of its own, because the
        // gate above must not wait for it: the usual outcome is that nothing
        // changes, and if something does, this Activity is recreated anyway.
        lifecycleScope.launch { app.reconcileLanguage() }

        // Keep [biometricEnabled] in sync with the live preference for as long as
        // the Activity is at least STARTED. Without this, the flag would only ever
        // reflect the single value read by openGate, so a lock the user
        // switches ON during the same session would not arm the onStart inactivity
        // re-auth until the next cold start. repeatOnLifecycle cancels the
        // collection when the Activity stops and restarts it on the next start, so
        // it never collects while the app is in the background.
        //
        // FLAG_SECURE is also updated here, through protectWindow(): when the user
        // enables "allow screenshots" in Settings the flag is cleared immediately
        // without requiring a restart.
        // The cold-start default (FLAG_SECURE set unconditionally in onCreate above)
        // stays in place until this collector fires for the first time, so there is
        // never an un-secured frame even during first launch.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.appPreferences.settingsFlow.collect {
                    biometricEnabled = it.biometricEnabled
                    allowScreenshots = it.allowScreenshots
                    protectWindow()
                }
            }
        }

        setContent {
            val gate by uiGate.collectAsStateWithLifecycle()

            when (gate) {
                UiGate.UNREADABLE -> {
                    // The theme follows the system here: which one the user chose
                    // is among the settings that cannot be read.
                    PotillusTheme { SettingsUnreadableNotice(onRetry = { openGate(app) }) }
                }

                UiGate.LOADING, UiGate.BIOMETRIC -> {
                    Surface(Modifier.fillMaxSize()) {
                        if (gate == UiGate.LOADING) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator()
                            }
                        }
                    }
                }

                UiGate.READY -> {
                    MainContent(
                        app,
                        onAuthenticate = { onResult -> authenticateForToggle(onResult) },
                        onLockApp = { lockNow() },
                    )
                }
            }
        }
    }

    /**
     * Reads the settings and decides what the gate lets through: the app, the
     * unlock prompt, or a message that the settings cannot be read. Called once
     * from [onCreate], and again by the button under that message.
     *
     * WHY AN UNREADABLE STORE KEEPS THE APP CLOSED. The lock is a setting like any
     * other, so without the settings nobody knows whether there is one. Opening
     * would show the diary of a user who set a lock to whoever holds the phone.
     * Falling back to the defaults would do just that, because by default the lock
     * is off.
     *
     * WHY THE DECISION WAITS FOR THE ACTIVITY TO BE STARTED. Reading the settings
     * takes a moment, and the user can leave the app during it. Once the Activity
     * has saved its state, [BiometricPrompt] ignores a call to `authenticate` and
     * reports nothing back. The gate would stay at [UiGate.BIOMETRIC], a blank
     * surface without a prompt, and [onStart] would not repeat the call, because
     * [backgroundedAt] is only set for an authenticated session. [withStarted] runs
     * its block at once if the Activity is started, and otherwise when it returns.
     * The whole decision sits inside it, so that [isReauthDueToInactivity] measures
     * the time up to the return.
     *
     * @param app The [PotillusApp] singleton that owns the preferences.
     */
    private fun openGate(app: PotillusApp) {
        _uiGate.value = UiGate.LOADING
        lifecycleScope.launch {
            val settings = app.appPreferences.readOrNull()
            val lockedByHand = app.appPreferences.isLockedByHand()
            if (settings == null || lockedByHand == null) {
                _uiGate.value = UiGate.UNREADABLE
                return@launch
            }
            withStarted {
                biometricEnabled = settings.biometricEnabled

                // Require authentication when a lock is set AND either we have never
                // authenticated in this process OR the app has been backgrounded longer
                // than the inactivity threshold. The staleness term is what closes the
                // warm-start hole: a recreated Activity whose process kept the static
                // isAuthenticatedThisSession == true must still re-prompt once enough
                // time has passed (backgroundedAt is process-global — see its KDoc).
                // No isBiometricAvailable() term here, on purpose: an armed lock on a
                // device that can no longer authenticate must fail CLOSED (the prompt
                // errors, the Activity finishes), not open. See STARTUP SEQUENCE 2b.
                val promptFirst = AppLock.requiresPrompt(
                    lockEnabled = biometricEnabled,
                    lockedByHand = lockedByHand,
                    authenticated = isAuthenticatedThisSession,
                    expired = isReauthDueToInactivity(),
                )
                if (promptFirst) {
                    isAuthenticatedThisSession = false
                    backgroundedAt = 0L
                    _uiGate.value = UiGate.BIOMETRIC
                    showBiometricPrompt(app)
                } else {
                    // Lock off, or already authenticated and still fresh.
                    // Consume any pending background timestamp so a later configuration
                    // change (which skips onStop) cannot read it as stale and re-prompt.
                    backgroundedAt = 0L
                    _uiGate.value = UiGate.READY
                }
            }
        }
    }

    /**
     * Returns `true` if the device can authenticate with a strong biometric
     * OR the device credential (PIN / pattern / password).
     *
     * Combining [BIOMETRIC_STRONG] with [DEVICE_CREDENTIAL] means users without
     * enrolled biometrics can still unlock the app with their device PIN, so the
     * lock never becomes a dead end on hardware lacking a fingerprint sensor.
     *
     * Consulted only where a lock is about to be ARMED ([authenticateForToggle],
     * [lockNow]) — refusing to arm a lock the device cannot satisfy. It is NOT
     * consulted where an already-armed lock is enforced ([onCreate], [onStart]):
     * there the prompt runs regardless and fails closed.
     */
    private fun isBiometricAvailable(): Boolean {
        val mgr = BiometricManager.from(this)
        return mgr.canAuthenticate(BIOMETRIC_STRONG or DEVICE_CREDENTIAL) ==
            BiometricManager.BIOMETRIC_SUCCESS
    }

    /**
     * Shows the system [BiometricPrompt]; on success it lifts the gate to
     * [UiGate.READY], on error/cancel it finishes the Activity (no app data is
     * shown without authentication).
     *
     * @param app The [PotillusApp] singleton (passed through so the success path
     *            has access to shared state without re-reading the Application).
     */
    private fun showBiometricPrompt(app: PotillusApp) {
        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(getString(R.string.biometric_title))
            .setSubtitle(getString(R.string.biometric_subtitle))
            .setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL)
            .build()

        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                /** Authentication succeeded → mark the session authenticated and reveal the UI. */
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    isAuthenticatedThisSession = true
                    storeLockedByHand(app, false)
                    _uiGate.value = UiGate.READY
                }

                /**
                 * A terminal authentication error or user cancellation occurred.
                 * In every case the Activity is finished so no data is shown. The
                 * detailed code reference below documents the common [errorCode]s.
                 * This is also where the fail-closed rule lands when the device
                 * has no authenticator left: the prompt cannot be satisfied and
                 * reports NO_BIOMETRICS / NO_DEVICE_CREDENTIAL, and the app closes
                 * until a screen lock is set again.
                 */
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    // Log the error code in debug builds so developers can
                    // distinguish between expected cancellations and hardware/lockout
                    // problems without attaching a debugger.
                    //
                    // Common codes:
                    //   BIOMETRIC_ERROR_USER_CANCELED (10) – user pressed Cancel → finish() is correct.
                    //   BIOMETRIC_ERROR_NEGATIVE_BUTTON (13) – user tapped the negative button.
                    //   BIOMETRIC_ERROR_LOCKOUT (7) – too many failed attempts, 30-second cool-down.
                    //   BIOMETRIC_ERROR_LOCKOUT_PERMANENT (9) – too many lockouts, requires PIN to unlock.
                    //   BIOMETRIC_ERROR_HW_UNAVAILABLE (1) – sensor temporarily busy.
                    //   BIOMETRIC_ERROR_NO_BIOMETRICS (11) / _NO_DEVICE_CREDENTIAL (14) –
                    //     nothing enrolled at all: the fail-closed case, see above.
                    //
                    // In all cases we finish() the Activity. A future improvement could
                    // show a brief Toast for lockout errors ("Too many attempts – try again later")
                    // before calling finish().
                    if (BuildConfig.DEBUG) {
                        Log.w(TAG, "Biometric auth error $errorCode: $errString")
                    }
                    finish()
                }

                /**
                 * A single attempt was not recognised (e.g. wrong fingerprint).
                 * This is NOT a terminal error — the system prompt stays open and
                 * the user can retry — so we intentionally do nothing here.
                 */
                override fun onAuthenticationFailed() { /* user can retry */ }
            },
        )
        prompt.authenticate(promptInfo)
    }

    /**
     * Runs a [BiometricPrompt] to authorise a sensitive in-app action — currently
     * toggling the biometric app lock on or off — and reports the outcome via
     * [onResult].
     *
     * WHY A SEPARATE METHOD FROM [showBiometricPrompt]?
     *   [showBiometricPrompt] gates app start: on cancel/error it finishes the
     *   Activity, because no data may be shown without authentication. A settings
     *   toggle is different — cancelling must simply leave the setting unchanged and
     *   keep the user in the app. This variant therefore NEVER finishes the
     *   Activity; it only reports the result.
     *
     * If neither a biometric nor a device credential is enrolled, authentication is
     * impossible, so [onResult] is invoked with [AppLock.ToggleResult.UNAVAILABLE]
     * immediately; the caller leaves the toggle unchanged and says why. (Without an
     * authenticator the lock could not be satisfied at app start anyway, so refusing
     * to arm it is the correct outcome.)
     *
     * A successful authentication also marks the session authenticated, mirroring
     * the unlock path, so the inactivity gate does not immediately re-prompt.
     *
     * @param onResult Invoked on the main thread with the outcome.
     */
    fun authenticateForToggle(onResult: (AppLock.ToggleResult) -> Unit) {
        if (!isBiometricAvailable()) {
            onResult(AppLock.ToggleResult.UNAVAILABLE)
            return
        }

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(getString(R.string.biometric_title))
            .setSubtitle(getString(R.string.biometric_subtitle))
            .setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL)
            .build()

        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                /** Authorised → mark the session authenticated and report success. */
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    isAuthenticatedThisSession = true
                    onResult(AppLock.ToggleResult.AUTHORISED)
                }

                /** Terminal error or user cancellation → report failure, but stay in the app. */
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (BuildConfig.DEBUG) Log.w(TAG, "Toggle auth error $errorCode: $errString")
                    onResult(AppLock.ToggleResult.DECLINED)
                }

                /** A single non-terminal mismatch; the prompt stays open for a retry. */
                override fun onAuthenticationFailed() { /* user can retry */ }
            },
        )
        prompt.authenticate(promptInfo)
    }

    // ── Inactivity re-authentication ─────────────────────────────────────────

    /**
     * True when the lock should re-engage because the app has been backgrounded
     * for at least [AppLock.REAUTH_THRESHOLD_MS]. Reads the process-global
     * [backgroundedAt]; `backgroundedAt == 0` (not backgrounded / already consumed)
     * maps to `null` — nothing can have expired then.
     *
     * The arithmetic itself lives in [AppLock.requiresReauth] so the JVM suite
     * can pin it against the shared `app-lock.json` vectors alongside the iOS
     * suite. The comparison is `>=` — "exactly at the threshold: prompt" — the
     * boundary the vectors fix for both platforms.
     */
    private fun isReauthDueToInactivity(): Boolean = AppLock.requiresReauth(
        backgroundedAtMillis = backgroundedAt.takeIf { it > 0L },
        nowMillis = SystemClock.elapsedRealtime(),
    )

    /**
     * Manually locks the app — the overflow-menu "Lock app" action.
     *
     * It clears the authenticated state and shows the prompt immediately,
     * INDEPENDENTLY of the auto-lock setting ([biometricEnabled]), because the user
     * has explicitly asked to lock. It only proceeds when an authenticator
     * (biometric or device credential) is available — otherwise locking would strand
     * the user with no way back in, so the call is a no-op (and the menu entry is
     * hidden in that case; see AppOverflowMenu). On a cancelled prompt the gate's
     * usual policy applies (the Activity finishes), consistent with start-up.
     *
     * The lock is also stored, so that it holds until someone unlocks the app: the
     * flags of this class end with the process, and [openGate] would otherwise find
     * no lock at the next start.
     */
    fun lockNow() {
        if (!isBiometricAvailable()) return
        val app = application as PotillusApp
        storeLockedByHand(app, true)
        isAuthenticatedThisSession = false
        backgroundedAt = 0L
        _uiGate.value = UiGate.BIOMETRIC
        showBiometricPrompt(app)
    }

    /**
     * Stores whether the app is locked by hand.
     *
     * In the application's scope, because a cancelled prompt finishes this Activity
     * and would cancel the write with it. On the main thread, so that locking and
     * unlocking are queued in the order they happened; DataStore does the file work
     * on its own threads.
     *
     * A failed write is logged in a debug build and otherwise ignored, as in
     * [PotillusApp.reconcileLanguage]: the app is locked or unlocked on the screen
     * either way.
     */
    private fun storeLockedByHand(app: PotillusApp, locked: Boolean) {
        app.applicationScope.launch(Dispatchers.Main) {
            try {
                app.appPreferences.setLockedByHand(locked)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (BuildConfig.DEBUG) Log.w(TAG, "the manual lock could not be stored", e)
            }
        }
    }

    // ── What others may see ──────────────────────────────────────────────────

    /**
     * Applies the two settings that decide who may see the window.
     *
     * Without "Allow screenshots", FLAG_SECURE keeps the window out of screenshots,
     * recordings and the system's own picture of the app. With it, screenshots work,
     * and so does that picture, which Android shows in the list of recent apps and
     * once more while the app returns. With the lock on, the second use would show
     * the diary before the prompt, so the picture alone is switched off then.
     *
     * Android 13 has a call for exactly that. On Android 11 and 12, FLAG_SECURE is set
     * for the time the app is not in front, which is when the picture is taken.
     */
    private fun protectWindow() {
        val hidePicture = biometricEnabled || !allowScreenshots
        var secure = !allowScreenshots
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(!hidePicture)
        } else {
            secure = secure || (hidePicture && !isInFront)
        }
        if (secure) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    override fun onResume() {
        super.onResume()
        isInFront = true
        protectWindow()
    }

    override fun onPause() {
        isInFront = false
        protectWindow()
        super.onPause()
    }

    /**
     * Takes everything Compose has on the screen away at once, open dialogs included.
     *
     * Setting [_uiGate] alone replaces the content at the next recomposition, and the
     * window may draw before that. Disposing of the composition is immediate, and the
     * view builds a new one, from the current gate, when it is laid out for its first
     * frame. Nothing is lost that the gate would have kept: the screens leave the
     * composition either way, and the ViewModels belong to the Activity.
     *
     * Only for [onStart]. A lock from the menu needs no such haste, and there the
     * call would dispose of the composition whose click handler is still running.
     */
    private fun discardContent() {
        val content = findViewById<ViewGroup>(android.R.id.content)
        (content.getChildAt(0) as? ComposeView)?.disposeComposition()
    }

    /**
     * Records the time at which the Activity became invisible.
     *
     * [isChangingConfigurations] is `true` during a rotation or other config
     * change; in that case we skip the recording so that a configuration change
     * does not trigger re-auth when the Activity immediately restarts.
     */
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations && isAuthenticatedThisSession) {
            backgroundedAt = SystemClock.elapsedRealtime()
        }
    }

    /**
     * Checks whether re-authentication is needed when the Activity becomes
     * visible again after a background period.
     *
     * Called before [onResume], so the gate is set before the first frame is
     * drawn. [discardContent] sees to it that this frame does not hold the content
     * from before; without it the diary would be visible for a moment.
     *
     * Only acts once [biometricEnabled] is known (it is `false` on the very first
     * onStart of a freshly created Activity, before the onCreate coroutine has read
     * it; that path is handled by onCreate's staleness check instead). When the app
     * returns within the threshold, the pending [backgroundedAt] is consumed so a
     * subsequent configuration change — which skips onStop — cannot read it as
     * stale and re-prompt spuriously.
     */
    override fun onStart() {
        super.onStart()
        if (!biometricEnabled || backgroundedAt == 0L) return
        if (isReauthDueToInactivity()) {
            isAuthenticatedThisSession = false
            backgroundedAt = 0L
            // Unconditionally, as in onCreate: without an authenticator the
            // prompt fails and the Activity finishes — fail closed. A guard on
            // isBiometricAvailable() would leave the gate READY here, and the
            // diary would stay visible.
            _uiGate.value = UiGate.BIOMETRIC
            discardContent()
            showBiometricPrompt(application as PotillusApp)
        } else {
            backgroundedAt = 0L
        }
    }
}

/**
 * Root composable shown once the [MainActivity.UiGate] is `READY`.
 *
 * Builds the single [AppViewModelFactory] (remembered so it survives
 * recomposition), wires every screen ViewModel through it, and wraps the
 * navigation graph in [PotillusTheme] using the user's selected theme mode.
 *
 * @param app The [PotillusApp] singleton that owns all shared dependencies.
 */
@Composable
private fun MainContent(
    app: PotillusApp,
    /**
     * Runs a biometric prompt to authorise a sensitive toggle and calls back with
     * the result. Supplied by [MainActivity] (which owns the [BiometricPrompt]) and
     * forwarded down to [SettingsScreen] for the biometric-lock switch.
     */
    onAuthenticate: (onResult: (AppLock.ToggleResult) -> Unit) -> Unit,
    /**
     * Locks the app immediately (the overflow-menu "Lock app" action). Supplied by
     * [MainActivity.lockNow] and forwarded to the four main screens' overflow menu.
     */
    onLockApp: () -> Unit,
) {
    // The ViewModelProvider.Factory is a named class (AppViewModelFactory)
    // rather than an anonymous object defined here. Benefits:
    //   - The dependency graph is centralised in AppViewModelFactory.kt and easy to find.
    //   - This composable stays focused on navigation layout, not on wiring dependencies.
    //   - remember { } still ensures the factory is created at most once per Activity
    //     lifecycle and is not re-instantiated on recomposition.
    val factory = remember { AppViewModelFactory(app) }

    val settingsVm = viewModel<SettingsViewModel>(factory = factory)
    val settingsUiState by settingsVm.uiState.collectAsStateWithLifecycle()

    PotillusTheme(themeMode = settingsUiState.settings.themeMode) {
        AppNavigation(
            todayVm = viewModel(factory = factory),
            calendarVm = viewModel(factory = factory),
            statsVm = viewModel(factory = factory),
            drinksVm = viewModel(factory = factory),
            settingsVm = settingsVm,
            onAuthenticate = onAuthenticate,
            onLockApp = onLockApp,
        )
    }
}
