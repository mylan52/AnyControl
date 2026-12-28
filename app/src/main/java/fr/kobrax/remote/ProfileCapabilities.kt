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
        val accepted = PrinterEntityDiscovery.roles[role] ?: return null
        return profile.optJSONObject("entities")?.optString(role)?.takeIf {
            it.matches(Regex("^[a-z_]+\\.[a-z0-9_]+$")) && accepted.acceptsDomain(it.substringBefore('.'))
        }
    }

    fun monitorTarget(profiles: JSONArray, name: String, epoch: String): MonitorTarget {
        val matches = (0 until profiles.length()).mapNotNull { profiles.optJSONObject(it) }
            .filter { it.optString("name").equals(name, true) }
        val p = matches.singleOrNull() ?: return MonitorTarget()
        if (!CentralHaProfiles.bound(p, epoch)) return MonitorTarget()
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
                val accepted = PrinterEntityDiscovery.roles[role]
                if (accepted != null && accepted.acceptsDomain(id.substringBefore('.')) && id in owned && id !in reserved &&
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
