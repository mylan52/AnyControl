package fr.kobrax.remote

import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Explicit administrator mapping of a verified printer status entity to its cumulative
 * counter. Native Anycubic lifetime sensors may also be used. No fuzzy name inference,
 * no reuse of an elapsed-job sensor, no writes to HA. */
internal object CumulativePrintHours {
    const val CONFIG_ENTITY = "input_text.any_control_hours_sources"
    private val statusPattern = Regex("^sensor\\.[a-z0-9_]+$")
    private val sourcePattern = Regex("^(sensor|input_number)\\.[a-z0-9_]+$")
    private val lifetimeKeys = setOf("total_print_time","total_print_hours","lifetime_print_time","lifetime_print_hours","total_printing_time","total_printing_hours")
    data class Target(val profile: String, val deviceId: String, val epoch: String, val status: String)
    data class Reading(val target: Target, val entity: String, val hours: Double)

    fun targets(profiles: JSONArray, registry: HomeAssistantRegistry.Snapshot, epoch: String): List<Target> {
        val items = (0 until profiles.length()).mapNotNull { profiles.optJSONObject(it) }
        return items.mapNotNull { p ->
            val name = p.optString("name")
            val model = AnycubicPrinterCatalog.find(p.optString("model_id")) ?: AnycubicPrinterCatalog.infer(name) ?: return@mapNotNull null
            val status = ProfileCapabilities.mappedEntity(p,"status") ?: return@mapNotNull null
            val device = p.optString("ha_device_id")
            val others = items.filter { it !== p }
            if (name.isBlank() || !CentralHaProfiles.bound(p,epoch) ||
                others.any { it.optString("name").equals(name,true) || it.optString("ha_device_id") == device } ||
                !CentralHaProfiles.verified(p,model.name,registry,others.map { it.optString("ha_device_id") }.filter { it.isNotBlank() }.toSet(),
                    others.flatMap { it.optJSONObject("entities")?.let { obj -> obj.keys().asSequence().map { obj.optString(it) }.toList() }.orEmpty() }.toSet()))
                return@mapNotNull null
            Target(name,device,epoch,status)
        }
    }

    private fun accepted(entity: String) = sourcePattern.matches(entity) &&
        !Regex("(^|_)(elapsed|remaining|monthly|month|mois|dernier|last|job)(_|$)").containsMatchIn(entity.substringAfter('.'))

    fun configured(raw: JSONObject?): Map<String,String> {
        if (raw?.optString("entity_id") != CONFIG_ENTITY || raw.optJSONObject("attributes")?.optBoolean("restored") == true) return emptyMap()
        val obj = runCatching { JSONObject(raw.optString("state")) }.getOrNull() ?: return emptyMap()
        val result = obj.keys().asSequence().mapNotNull { key ->
            val value = obj.optString(key)
            if (statusPattern.matches(key) && accepted(value) && key != value) key to value else null
        }.toMap()
        return result.filterValues { value -> result.values.count { it == value } == 1 }
    }

    fun source(target: Target, registry: HomeAssistantRegistry.Snapshot, config: Map<String,String>): String? {
        // Explicit mappings may refer to a standalone HA helper; the verified status is its key.
        val configured = config[target.status]
        if (configured != null) {
            val entries = registry.entities.filter { it.id == configured }
            // YAML input_number helpers can exist without a registry entry. The explicit
            // admin mapping is sufficient for these, but not for arbitrary unregistered sensors.
            if (entries.isEmpty()) return configured.takeIf { it.startsWith("input_number.") && accepted(it) }
            val entry = entries.singleOrNull() ?: return null
            if (entry.disabled || (entry.deviceId.isNotBlank() && entry.deviceId != target.deviceId)) return null
            return configured.takeIf { accepted(it) && it != target.status }
        }
        return registry.entities.filter { it.deviceId == target.deviceId && !it.disabled && it.platform == "anycubic" &&
            it.id.startsWith("sensor.") && accepted(it.id) && it.translationKey in lifetimeKeys &&
            registry.entities.count { other -> other.id == it.id } == 1 }.singleOrNull()?.id
    }

    fun hours(raw: JSONObject, entity: String): Double? {
        if (raw.optString("entity_id") != entity || !accepted(entity)) return null
        val attrs = raw.optJSONObject("attributes") ?: return null
        if (attrs.optBoolean("restored")) return null
        val number = raw.optString("state").trim().replace(',','.').toDoubleOrNull() ?: return null
        val hours = when (attrs.optString("unit_of_measurement").trim().lowercase(Locale.ROOT)) {
            "h","hr","hrs","hour","hours","heure","heures" -> number
            "min","minute","minutes" -> number / 60
            "s","sec","second","seconds","seconde","secondes" -> number / 3600
            else -> return null
        }
        return hours.takeIf { it.isFinite() && it in 0.0..100000.0 }
    }

    fun scan(targets: List<Target>, registry: HomeAssistantRegistry.Snapshot,
             read: (String) -> JSONObject?): List<Reading> {
        if (targets.isEmpty()) return emptyList()
        val mapping = configured(read(CONFIG_ENTITY))
        val sources = targets.mapNotNull { t -> source(t,registry,mapping)?.let { t to it } }
        return sources.filter { (_,id) -> sources.count { it.second == id } == 1 }.mapNotNull { (target,id) ->
            read(id)?.let { hours(it,id) }?.let { Reading(target,id,it) }
        }
    }

    fun readState(client: OkHttpClient, credentials: HomeAssistantConnection.Credentials, entity: String): JSONObject? =
        runCatching {
            if (entity != CONFIG_ENTITY && !accepted(entity)) return null
            client.newBuilder().followRedirects(false).followSslRedirects(false).build()
                .newCall(HomeAssistantConnection.request(credentials,"/api/states/$entity")).execute().use { r ->
                    if (r.isSuccessful) JSONObject(r.body?.string().orEmpty()) else null
                }
        }.getOrNull()
}
