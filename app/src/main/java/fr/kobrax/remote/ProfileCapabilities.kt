package fr.kobrax.remote

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Per-profile capabilities. A missing or invalid mapped role never resolves to a legacy entity. */
internal data class MonitorTarget(val legacy: Boolean = false, val deviceId: String = "", val entities: Map<String, String> = emptyMap()) {
    val canMonitor: Boolean get() = legacy || (deviceId.isNotBlank() && entities.containsKey("status"))
    fun entity(role: String, legacyId: String): String? =
        if (legacy) legacyId.takeIf { it.isNotBlank() } else entities[role]
}
internal object ProfileCapabilities {
    fun mappedEntity(profile: JSONObject, role: String): String? {
        val domain = PrinterEntityDiscovery.roles[role]?.domain ?: return null
        return profile.optJSONObject("entities")?.optString(role)?.takeIf {
            it.matches(Regex("^[a-z_]+\\.[a-z0-9_]+$")) && it.substringBefore('.') == domain
        }
    }

    fun monitorTarget(profiles: JSONArray, name: String, host: String, token: String): MonitorTarget {
        if (profiles.length() == 0) return MonitorTarget(legacy = true)
        val matches = (0 until profiles.length()).mapNotNull { profiles.optJSONObject(it) }
            .filter { it.optString("name").equals(name, true) }
        val p = matches.singleOrNull() ?: return MonitorTarget()
        val profileHost = HomeAssistantConnection.normalizeBase(p.optString("ha_host")) ?: p.optString("ha_host").trimEnd('/')
        val monitorHost = HomeAssistantConnection.normalizeBase(host) ?: host.trimEnd('/')
        if (!(profileHost == monitorHost || HomeAssistantConnection.sameOrigin(profileHost, monitorHost)) ||
            p.optString("ha_token").trim() != token.trim()) return MonitorTarget()
        val legacy = (p.optString("model_id") == "kobra_x" ||
            (p.optString("model_id").isBlank() && p.optString("name").trim().lowercase(Locale.ROOT) in setOf("kobra x", "anycubic kobra x"))) &&
            !p.optBoolean("isolated_entities") && p.optJSONObject("entities") == null && p.optString("ha_device_id").isBlank()
        if (legacy) return MonitorTarget(legacy = true)
        if (p.optString("ha_device_id").isBlank()) return MonitorTarget()
        val entities = PrinterEntityDiscovery.roles.keys.mapNotNull { key -> mappedEntity(p, key)?.let { key to it } }.toMap()
        if (entities.values.size != entities.values.toSet().size) return MonitorTarget()
        return MonitorTarget(deviceId = p.optString("ha_device_id"), entities = entities)
    }

    fun owned(target: MonitorTarget, devices: List<PrinterEntityDiscovery.Device>, entities: List<PrinterEntityDiscovery.Entity>): Set<String> {
        if (target.legacy || target.deviceId.isBlank() || devices.none { it.id == target.deviceId && !it.disabled }) return emptySet()
        return entities.filter { !it.disabled && it.deviceId == target.deviceId }.map { it.id }.toSet()
    }

    fun enrich(existing: Map<String, String>, detected: Map<String, String>, owned: Set<String>, reserved: Set<String>): Map<String, String> {
        val result = linkedMapOf<String, String>()
        fun add(values: Map<String, String>) {
            values.forEach { (role, id) ->
                val domain = PrinterEntityDiscovery.roles[role]?.domain
                if (domain != null && id.substringBefore('.') == domain && id in owned && id !in reserved &&
                    role !in result && id !in result.values) result[role] = id
            }
        }
        // Known valid associations win; newly detected roles fill empty slots only.
        add(existing)
        add(detected)
        return result
    }

    fun speedOption(requested: String, options: List<String>): String? {
        val aliases = when (requested) {
            "silent" -> setOf("silent", "quiet", "silencieux")
            "standard" -> setOf("standard", "normal")
            "sport" -> setOf("sport")
            else -> return null
        }
        return options.filter { it.trim().lowercase(Locale.ROOT) in aliases }.singleOrNull()
    }

    fun preferenceKey(key: String, profile: String, legacy: Boolean): String {
        if (legacy) return key
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(profile.toByteArray(Charsets.UTF_8))
        return key + "_printer_" + digest.take(8).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    fun isPrinting(state: String, legacy: Boolean = false): Boolean =
        state.trim().lowercase(Locale.ROOT) in setOf("printing", "impression", "impression en cours", "resuming", "resumed") ||
            (legacy && state.trim().equals("busy", true))
    fun isActive(state: String, legacy: Boolean = false): Boolean = isPrinting(state, legacy) ||
        state.trim().lowercase(Locale.ROOT) in setOf("paused", "pause", "pausing", "preheating", "auto_leveling", "vibrating", "flow_calibrating")

    /** An idle transition alone can also mean cancellation; mapped completion needs a positive signal. */
    fun observedCompletion(previous: String, current: String, progress: Int?, legacy: Boolean): Boolean {
        val previousPrinting = isPrinting(previous, legacy) || previous.trim().lowercase(Locale.ROOT) in setOf("paused", "pause", "pausing")
        if (!previousPrinting || !MonitorTransition.knownFinished(current)) return false
        if (legacy) return true
        val normalized = current.trim().lowercase(Locale.ROOT)
        return normalized !in setOf("idle", "ready") || progress == 100
    }
}
