<!-- vim: set et ts=4:
=============================================================================
Libellus Potionis - Privacy-Friendly Alcohol Tracker
Copyright (c) 2026-2027 Martin A. Godisch <martin@godisch.de>
=============================================================================

This program is free software: you can redistribute it and/or modify it under
the terms of the GNU General Public License as published by the Free Software
Foundation, either version 3 of the License, or (at your option) any later
version.

This program is distributed in the hope that it will be useful, but WITHOUT
ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
FOR A PARTICULAR PURPOSE.  See the GNU General Public License for more
details.

You should have received a copy of the GNU General Public License along with
this program.  If not, see <https://www.gnu.org/licenses/>.

In addition, as permitted by section 7 of the GNU General Public License,
this program may carry additional permissions; any such permissions that
apply to it are stated in the accompanying COPYING.md file.

=============================================================================
-->

# Building the Android debug APK from a blank Debian install

This guide takes a **fresh Debian GNU/Linux stable** system with nothing but a
shell and builds the **debug APK** of Libellus Potionis. It is written to be
followed top to bottom by someone who has never built an Android app before;
each step says not just *what* to type but *why* it is needed.

**Scope.** This document stops at a working, installable debug APK. Signing a
release build and publishing to F-Droid or the Play Store are **out of scope**
on purpose.

**What you will have at the end.** A file at

    android/app/build/outputs/apk/debug/app-debug.apk

that you can install on any Android 11 (API 30) or newer device or emulator.

`make help`, run from the repository root, is the one-line index of every
target; this guide walks the build path in order and says why each step exists.

## 1. Why these tools, and nothing else

An Android build has three moving parts, and it helps to know which one each
tool belongs to before installing anything.

| Tool | Version | Why it is needed | Installed how |
|------|---------|------------------|---------------|
| **JDK** | **21** (LTS) | Gradle and the Kotlin/Java compiler run on the JVM. The build pins Java 21 (`JAVA_VERSION := 21` in `android/Makefile`; `sourceCompatibility`/`targetCompatibility = VERSION_21` in `app/build.gradle.kts`). | `apt` |
| **Android SDK** | platform-tools, build-tools, `platforms;android-37.1` | The compiled bytecode is linked against a platform (`compileSdk` 37.1) and packaged with `build-tools`; `platform-tools` provides `adb`. | `android sdk` (manual) |
| **Gradle** | **9.9.4** | The build system. You do **not** install it: the repository ships a *Gradle wrapper* (`./gradlew`) that downloads exactly the pinned version on first use. | automatic |
| **Android Gradle Plugin / Kotlin** | AGP **9.5.3**, Kotlin **2.4.21** | The plugins that turn Kotlin into an APK. Declared in `android/gradle/libs.versions.toml`; Gradle fetches them from Maven Central on the first build. | automatic |
| **git, unzip, curl** | any | Clone the source; unpack the SDK command-line tools; download them. | `apt` |
| **python3, make, bash** | any | The `make` targets regenerate a couple of bundled text files (the in-app copyright notice and the localized user guides) with small Python helpers before compiling. | `apt` |
| **osv-scanner** | **2.8.1** | Only needed for `make release-android`, whose SCA gate scans the CycloneDX SBOM against the OSV database. The version is pinned in `make/release.mk` and `.gitlab-ci.yml`. Prebuilt binaries: <https://github.com/google/osv-scanner/releases>. **Not required** to build or run the app. | manual (optional) |

Two things are deliberately **not** on the list. There is **no NDK** — the app
is pure Kotlin/Java, and the one-line `stripDebugDebugSymbols` warning a release
build may print is harmless. And **nothing installs Gradle, AGP or Kotlin by
hand**: pinning them in the repository is what makes every checkout compile with
the same versions.

`minSdk = 30` (Android 11) is the oldest device the APK will run on;
`targetSdk = 36` (Android 16) is the behaviour level it is optimised for.

## 2. Install the system packages

Everything except the Android SDK comes from Debian's own repositories, so a
single `apt` line covers it. `sudo` is only needed here.

    sudo apt update
    sudo apt install --no-install-recommends \
        openjdk-21-jdk git unzip curl python3 make ca-certificates

Confirm the JDK is exactly version 21 — the build refuses any other major
version:

    java -version
    # openjdk version "21.0.x" ...

If your Debian release does not carry `openjdk-21-jdk`, install a standalone
Temurin/Adoptium **21** JDK instead and make sure it is the `java` on your
`PATH`; the build only checks that the major version is 21, not its vendor.

## 3. Install the Android SDK command-line tools

The SDK is not in Debian; you fetch Google's **"Command line tools only"**
package and let its `android` command pull the rest. Install it under a
user-owned directory so no step needs root.

`android` is Google's successor to `sdkmanager`, which is deprecated: from
version 23 of the command-line tools on, `sdkmanager` only prints a warning and
hands over to `android`. If your tools are older than version 22, replace them as
shown below. They have no `android` command, and up to version 20 they warn about
the format of Google's package list ("only understands SDK XML versions up to 3").

The build looks for the SDK at `~/android-sdk` by default
(`ANDROID_HOME ?= $(HOME)/android-sdk` in `android/Makefile`). `android` finds it
through the `ANDROID_HOME` variable and not by its own location, so the export
below has to come first; without it, the packages end up in another directory.

    # 1. Create the SDK root and unpack the command-line tools into it.
    export ANDROID_HOME="$HOME/android-sdk"
    mkdir -p "$ANDROID_HOME/cmdline-tools"

    # Download "Command line tools only" (Linux) from
    #   https://developer.android.com/studio#command-line-tools-only
    # then unzip it. The archive unpacks to a folder named "cmdline-tools";
    # it must be renamed to "latest":
    unzip -q commandlinetools-linux-*_latest.zip -d "$ANDROID_HOME/cmdline-tools"
    mv "$ANDROID_HOME/cmdline-tools/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"

    # 2. Put android (and later adb) on PATH.
    export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$PATH"

    # 3. Turn off the usage statistics `android` otherwise sends to Google.
    echo "--no-metrics" >> ~/.androidrc

`~/.androidrc` holds options, one per line, that apply to every call of
`android`. If one line in it is invalid, `android` prints a warning and ignores
the whole file, `--no-metrics` included — so do not overlook that message.

Now install the exact components the build requires. They are the three component
families `android/Makefile` verifies before it will build:

    android sdk install platform-tools \
                        platforms/android-37.1 \
                        build-tools/36.0.0

    # If build-tools/36.0.0 is rejected, list what is available and install
    # the highest version offered that is not a release candidate (-rc):
    #   android sdk list --all "build-tools*"

Two things about this command are worth knowing. The package from step 1 contains
only a small launcher: the first call downloads the program itself (about 275 MB
under `~/.android`), always in its latest version. And there is no license prompt:
installing a package accepts the
[SDK license](https://developer.android.com/studio/terms), and the command records
that in `$ANDROID_HOME/licenses`, where Gradle looks for it.

Make the two environment variables permanent so future shells find the SDK —
add these to `~/.profile` (or `~/.bashrc`):

    export ANDROID_HOME="$HOME/android-sdk"
    export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$PATH"

> **Alternative:** if you keep the SDK somewhere else, you do not need the
> `ANDROID_HOME` export at all — you can pass the path to every build with
> `make ANDROID_HOME=/path/to/android-sdk ...`.

## 4. Get the source

    git clone <repository-url> potillus
    cd potillus

The repository holds both platforms side by side (`android/` and `ios/`); the
Android build lives under `android/`.

## 5. Build the debug APK

The project is driven by `make`. On Debian the system `make` **is** GNU Make,
so plain `make` works (only macOS needs a separate `gmake`).

    cd android
    make -C android debug-apk

The target does three things in order, and knowing them turns a failed build
into an obvious fix. It checks the prerequisites — Java 21 and the four SDK
component directories from step 3 — and regenerates two bundled text files with
`python3`. It then bootstraps the Gradle wrapper, which downloads the pinned
Gradle into `~/.gradle` on the first run. Finally `./gradlew assembleDebug`
fetches AGP, Kotlin and the app's dependencies from Maven Central, compiles and
packages. Every download happens once; all of it needs network the first time.

When it finishes you have:

    android/app/build/outputs/apk/debug/app-debug.apk

> **Just want the raw Gradle command?** Once steps 2–3 are done you can skip
> the Makefile and run `./gradlew assembleDebug` directly from `android/`. The
> `make` path exists so the SDK-component check and the generated text files
> are never forgotten; the underlying build is the same.

The first build is slow because of the one-time downloads; later builds reuse
the Gradle daemon and caches. If Gradle runs out of memory on a small machine,
raise its heap: `make -C android debug-apk GRADLE_OPTS="-Xmx4g"`.

## 6. (Optional) Run it

You do not need a device to have built the APK, but to *see* the app you need
one of the following.

**On a physical phone** (Developer options → USB debugging enabled):

    adb install -r android/app/build/outputs/apk/debug/app-debug.apk
    # (from the repo root, `make install-debug` instead copies that APK to
    #  ../downloads/ for manual sideloading -- it does NOT install to a device)

**On an emulator**, create one from the SDK you already have:

    android sdk install emulator system-images/android-36/google_apis/x86_64
    avdmanager create avd -n potillus -k "system-images;android-36;google_apis;x86_64"
    emulator -avd potillus &
    adb install -r android/app/build/outputs/apk/debug/app-debug.apk

## 7. Troubleshooting

- **`java -version` is not 21 / `prereq` fails on the java check.** Debian can
  have several JDKs installed at once. Point the default at 21 with
  `sudo update-alternatives --config java`.
- **"missing SDK component: `.../platforms/android-37.1`".** A required SDK
  component is missing — re-run the `android sdk install` line in step 3 and
  confirm `$ANDROID_HOME` points where you installed it (or pass
  `make ANDROID_HOME=...`). `android sdk list` shows what is installed there.
- **License / "not accepted" errors from Gradle.** The file
  `$ANDROID_HOME/licenses/android-sdk-license` is missing — re-run the
  `android sdk install` line in step 3.
- **`android: command not found`.** The `cmdline-tools/latest/bin` directory is
  not on `PATH`, the tools were unpacked one level too high (they must be at
  `cmdline-tools/latest/`, not `cmdline-tools/`), or they are older than
  version 22.
- **First build fails with network/timeout errors.** The initial build must be
  online to fetch Gradle, AGP, Kotlin and the dependencies; run it once with a
  connection, after which builds work offline.
