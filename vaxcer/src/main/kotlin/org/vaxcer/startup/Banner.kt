package org.vaxcer.startup

/** Render a startup banner for the application class, or "Vaxcer" for a standalone HTTP server. */
public fun interface Banner {
    public fun render(applicationName: String): String
}

/** Send a banner to standard output, log it as one INFO message, or skip it entirely. */
public enum class BannerMode { CONSOLE, LOG, OFF }
