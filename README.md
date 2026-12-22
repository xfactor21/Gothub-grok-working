# xIDE v9

Android IDE. Two parts:

- **Native app** (`native/xide`) — install on an ARM64 phone, tap Download SDK, then Assemble. This is the compiler.
- **Website** (`src`) — browser editor. It cannot compile on a phone.

## Install the phone app

1. On the phone, open the latest release and download **xide-native.apk**.
2. Allow install from that source if Android asks.
3. Open **xIDE** → Settings → **Download SDK** (~3 GB, Wi-Fi).
4. Create an Android project → **Assemble**. First Gradle run needs Wi-Fi for Maven.

Debug APK, not Play Store. ARM64 phones, Android 8+. User projects on-device use JDK 11 / Gradle 7.6 / compileSdk 33.

Native source is in `native/xide`. The APK on the GitHub release is already assembled.
## What's new in 9.08

- **Dependency downloads fixed (localhost Maven proxy).** The on-device
  JDK 11 TLS stack is rejected by Maven Central, so Gradle could not
  download plugins/dependencies. xIDE now runs a loopback-only proxy on an
  ephemeral port during Assemble: Gradle talks HTTP to `127.0.0.1`, xIDE
  fetches upstream over Android's verified HTTPS and caches artifacts on
  disk for fast/offline rebuilds. A generated init script rewrites
  pluginManagement, dependencyResolutionManagement, buildscript, and
  project repositories (Maven Central, Google, Gradle Plugin Portal, and
  any other https repo generically). A preflight fetch logs
  "Maven proxy ok" before Gradle starts.
- **Copyable terminal/build log.** Long-press to select log text, plus
  **Copy all** and **Share** buttons on the Terminal and Build screens.
  Log lines are no longer truncated at 400 characters.
- **Running status bar.** Animated spinner + dots pinned to the bottom of
  the Terminal and Build log while a task runs, with a clear
  finished/failed state afterwards.
- Version shown in the UI now comes from `BuildConfig.VERSION_NAME`
  (single source in `native/xide/app/build.gradle.kts`).
- Multiple-Java-version feasibility and the JDK 17 plan:
  [`docs/JAVA-VERSIONS.md`](docs/JAVA-VERSIONS.md).
