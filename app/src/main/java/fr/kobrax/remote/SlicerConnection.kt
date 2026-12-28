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

    fun base(savedUrl: String?, haUrl: String): String {
        val saved = savedUrl.orEmpty().trim().trimEnd('/')
        if (saved.isNotBlank() && saved != "http://100.119.86.121:8098") return saved
        return try {
            val uri = URI(haUrl.trim())
            val candidate = "${uri.scheme?.lowercase()}://${uri.host}:8098"
            candidate.takeIf { allowed(it) }.orEmpty()
        } catch (_: Exception) { "" }
    }

    fun configured(base: String, haConfigured: Boolean): Boolean = haConfigured && allowed(base)
}
