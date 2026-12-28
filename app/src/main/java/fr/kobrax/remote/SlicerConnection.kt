package fr.kobrax.remote

import java.net.URI

/** One source of truth for the settings screen, component status and diagnostics. */
internal object SlicerConnection {
    fun allowed(value: String): Boolean {
        return try {
            val uri = URI(value)
            if (uri.scheme !in listOf("http", "https") || uri.userInfo != null ||
                uri.query != null || uri.fragment != null || !uri.path.isNullOrEmpty() || uri.port != 8098) return false
            val parts = (uri.host ?: return false).split(".")
            if (parts.size != 4 || parts.any { part ->
                    val number = part.toIntOrNull()
                    part.isEmpty() || (part.length > 1 && part.startsWith("0")) ||
                        number == null || number !in 0..255
                }) return false
            val (a, b) = parts.map { it.toInt() }
            a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 100 && b in 64..127)
        } catch (_: Exception) { false }
    }

    /** The bundled add-on exposes plain HTTP directly on 8098, even when HA itself
     * is behind an HTTPS proxy. Explicit HTTPS overrides remain supported. */
    fun automatic(haUrl: String): String = try {
        val uri = URI(haUrl.trim().trimEnd('/'))
        if (uri.scheme !in listOf("http", "https") || uri.userInfo != null || uri.query != null ||
            uri.fragment != null || !uri.path.isNullOrEmpty()) "" else {
            val candidate = "http://${uri.host}:8098"
            candidate.takeIf { allowed(it) }.orEmpty()
        }
    } catch (_: Exception) { "" }

    fun base(savedUrl: String?, haUrl: String, explicitlyConfigured: Boolean? = null): String {
        val saved = savedUrl.orEmpty().trim().trimEnd('/')
        if (saved.isBlank()) return automatic(haUrl)
        // Older versions did not record the origin of a saved address. Preserve it
        // exactly; the user can choose automatic mode in the new connection panel.
        if (explicitlyConfigured == false) {
            val auto = automatic(haUrl)
            if (auto.isNotBlank() && saved == auto.replaceFirst("http://", "https://")) return auto
        }
        return saved
    }

    /** Only known automatic-origin cache entries may be forgotten after an HA change.
     * Legacy addresses without an origin flag and explicit overrides are preserved. */
    fun afterHaChange(savedUrl: String?, oldHaUrl: String, newHaUrl: String, explicitlyConfigured: Boolean?): String {
        val saved = savedUrl.orEmpty().trim().trimEnd('/')
        if (explicitlyConfigured != false || oldHaUrl.trimEnd('/') == newHaUrl.trimEnd('/')) return saved
        val oldAuto = automatic(oldHaUrl)
        val oldHttps = oldAuto.replaceFirst("http://", "https://")
        return if (saved == oldAuto || saved == oldHttps) "" else saved
    }

    fun configured(base: String, haConfigured: Boolean): Boolean = haConfigured && allowed(base)
}
