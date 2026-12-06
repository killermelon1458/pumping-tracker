package app.pumping.ui

import android.content.Context
import android.content.pm.PackageManager
import app.pumping.BuildConfig

/**
 * Identification of a development build for on-screen display and diagnostic exports. The independent transport
 * build embeds its sequential owner-facing build number ("Transport-001") and exact source commit as manifest
 * metadata; other builds have neither and return null.
 */
internal object DevBuildInfo {
    private fun meta(context: Context, key: String): String? = runCatching {
        @Suppress("DEPRECATION")
        context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA).metaData?.getString(key)
    }.getOrNull()

    /** "Transport-001", "Transport-unnumbered", or null outside the transport build. */
    fun transportBuild(context: Context): String? = meta(context, "app.pumping.transportBuild")

    fun transportCommit(context: Context): String? = meta(context, "app.pumping.transportCommit")?.removePrefix("git:")

    /** One line naming the build, e.g. "Transport build 001 · 1.6.8-dev+xport.bt1 (code 35)". */
    fun label(context: Context): String {
        val build = transportBuild(context)?.let { if (it == "Transport-unnumbered") "Unnumbered transport build" else "Transport build ${it.removePrefix("Transport-")}" }
        val version = "${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})"
        return if (build == null) version else "$build · $version"
    }
}
