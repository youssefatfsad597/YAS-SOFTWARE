package com.edl.flasher.ui

import com.edl.flasher.BuildConfig

/**
 * Single source of truth for the application version everywhere it is shown:
 * the shell header, the top bar, the login/splash gate and the console boot log.
 *
 * Derived from [BuildConfig.VERSION_NAME] at runtime, so bumping
 * `versionName` in app/build.gradle.kts is the ONLY step needed to keep every
 * surface in sync -- hardcoded strings like the stale "v4.4" can never drift again.
 *
 *  full  -> "4.9.6-Exact-Glass-Shell" (plus the flavor's "-offline" suffix on the
 *           offline edition, applied automatically by Gradle)
 *  short -> "4.9.6" (the display form used in headers and the boot log line)
 */
object YasVersion {
    val full: String = BuildConfig.VERSION_NAME
    val short: String = full.substringBefore('-')
}
