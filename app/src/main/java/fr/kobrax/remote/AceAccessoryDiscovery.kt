package fr.kobrax.remote

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale

/** Read-only ACE recognition. The Anycubic integration may pre-register an unavailable
 * ACE 2 placeholder, so the registry model alone cannot prove a physical accessory. */
internal object AceAccessoryDiscovery {
    enum class Kind(val caption: String) {
        ACE_PRO("ACE Pro"), ACE_2_PRO("ACE 2 Pro"), BUILT_IN("Changeur multicolore intégré"), UNKNOWN("ACE · type non identifié")
    }
    enum class Status { VERIFIED, NO_ACCESSORY, UNAVAILABLE, UNVERIFIED, AMBIGUOUS }
    data class UnitInfo(val deviceId: String, val kind: Kind, val sensorIds: List<String>)
    data class Result(val status: Status, val confirmed: List<UnitInfo> = emptyList(), val unverified: Int = 0)
    data class Target(val modelName: String, val deviceId: String, val legacyStatusId: String = "")

    private val idPattern = Regex("^sensor\\.[a-z0-9_]+$")
    private val aceIdentifier = Regex("^(.+)_ace(-?\\d+)$")
    private val keys = listOf("ace_loaded_slot", "ace_humidity", "ace_box_temperature", "ace_slot",
        "ace_drying_remaining", "ace_slot_remaining")
    private fun normal(value: String) = value.trim().lowercase(Locale.ROOT)
        .replace(Regex("[^a-z0-9]+"), " ").trim().removePrefix("anycubic ").trim()

    fun supports(modelId: String): Boolean = listOf("kobra_x", "kobra_4", "kobra_3", "kobra_s1")
        .any { modelId == it || modelId.startsWith("${it}_") }

    fun standaloneModelId(modelId: String): String = when (modelId) {
        "kobra_s1_ace_2_pro_combo" -> "kobra_s1"
        else -> modelId.removeSuffix("_combo")
    }

    private fun kind(device: PrinterEntityDiscovery.Device): Kind? {
        val model = normal(device.model)
        val boxIds = device.identifiers.filter { it.first == "anycubic" }.mapNotNull {
            aceIdentifier.matchEntire(it.second)?.groupValues?.get(2)?.toIntOrNull()
        }
        // Kobra X's integrated box speaks the ACE 2 protocol, but is not an external ACE.
        if (boxIds.any { it < 0 } || model.endsWith(" built in") ||
            model in setOf("multi color unit", "multicolor unit", "built in changer")) return Kind.BUILT_IN
        return when (model) {
            "ace pro", "ace 1", "ace 1 pro", "ace1 pro", "40001" -> Kind.ACE_PRO
            "ace 2", "ace 2 pro", "ace2", "ace2 pro", "40002" -> Kind.ACE_2_PRO
            "ace", "ace unknown" -> Kind.UNKNOWN
            else -> if (boxIds.isNotEmpty()) Kind.UNKNOWN else null
        }
    }

    /** Do not trust a manual via_device reassignment if the integration's serial identifiers
     * explicitly point to a different printer. Registry snapshots from old HA may omit them. */
    private fun consistentOwnership(parent: PrinterEntityDiscovery.Device, child: PrinterEntityDiscovery.Device): Boolean {
        val parentIds = parent.identifiers.filter { it.first == "anycubic" }.map { it.second }.toSet()
        val childSerials = child.identifiers.filter { it.first == "anycubic" }
            .mapNotNull { aceIdentifier.matchEntire(it.second)?.groupValues?.get(1) }.toSet()
        return parentIds.isEmpty() || childSerials.isEmpty() || childSerials.all { it in parentIds }
    }

    private fun sensorRank(entity: PrinterEntityDiscovery.Entity): Int? {
        if (entity.disabled || !idPattern.matches(entity.id) ||
            entity.platform.isNotBlank() && entity.platform != "anycubic") return null
        val index = keys.indexOf(entity.translationKey)
        if (index >= 0) return index
        if (entity.translationKey.isNotBlank()) return null
        // Known old integration names, only inside an already verified device.
        val name = normal(entity.originalName)
        return when {
            name == "loaded slot" -> 0
            name == "humidity" -> 1
            name == "box temperature" -> 2
            name.matches(Regex("slot [1-4]")) -> 3
            name in setOf("drying remaining", "drying time remaining") -> 4
            name.matches(Regex("slot [1-4] remaining")) -> 5
            else -> null
        }
    }

    private fun resolveParent(target: Target, registry: HomeAssistantRegistry.Snapshot,
                              claimedByOther: Set<String>): PrinterEntityDiscovery.Device? {
        val matching = PrinterEntityDiscovery.candidates(target.modelName, registry.devices, claimedByOther)
        if (target.deviceId.isNotBlank()) return matching.singleOrNull { it.id == target.deviceId }
        // Legacy Kobra X can only be resolved through its exact configured status entity,
        // never merely because a matching model exists or an ACE prefix looks familiar.
        if (target.legacyStatusId.isNotBlank()) {
            val owners = registry.entities.filter { !it.disabled && it.id == target.legacyStatusId }
                .map { it.deviceId }.distinct()
            if (owners.size == 1) return matching.singleOrNull { it.id == owners.single() }
        }
        return null
    }

    /** Fetch evidence through callback only for enabled, ACE-specific, owned sensor IDs.
     * "None" (loaded-slot sensor) and "Empty" are valid telemetry values, not absence. */
    fun detect(target: Target, registry: HomeAssistantRegistry.Snapshot, claimedByOther: Set<String> = emptySet(),
               readState: (String) -> String?): Result {
        val parent = resolveParent(target, registry, claimedByOther)
            ?: return Result(Status.UNVERIFIED)
        val children = registry.devices.filter {
            it.id != parent.id && it.viaDeviceId == parent.id && !it.disabled &&
                it.manufacturer.equals("Anycubic", true) && kind(it) != null
        }
        if (children.isEmpty()) return Result(Status.NO_ACCESSORY)
        val confirmed = mutableListOf<UnitInfo>()
        var uncertain = 0
        var conflict = false
        for ((id, entries) in children.groupBy { it.id }.toSortedMap()) {
            val child = entries.singleOrNull()
            if (id.isBlank() || child == null || !consistentOwnership(parent, child)) {
                uncertain++
                conflict = true
                continue
            }
            val sensors = registry.entities.filter { it.deviceId == id }
                .mapNotNull { entity -> sensorRank(entity)?.let { it to entity.id } }
                .sortedWith(compareBy<Pair<Int, String>> { it.first }.thenBy { it.second })
                .map { it.second }.distinct()
            // Globally duplicate IDs with contradictory registry ownership are not reliable.
            val owned = sensors.filter { sensor -> registry.entities.count { it.id == sensor } == 1 }
            val available = owned.take(4).any { sensor ->
                val state = readState(sensor)?.trim()?.lowercase(Locale.ROOT)
                !state.isNullOrBlank() && state !in setOf("unavailable", "unknown", "null", "offline", "disconnected", "—")
            }
            if (available) confirmed.add(UnitInfo(id, kind(child)!!, owned))
            else uncertain++
        }
        val state = when {
            conflict -> Status.AMBIGUOUS
            confirmed.isNotEmpty() -> Status.VERIFIED
            else -> Status.UNAVAILABLE
        }
        return Result(state, confirmed, uncertain)
    }

    /** GET only, never service calls, and require the response's exact entity ID. */
    fun readState(client: OkHttpClient, base: String, token: String, entityId: String): String? {
        if (!idPattern.matches(entityId) || token.isBlank()) return null
        return try {
            val request = Request.Builder().url(base.trimEnd('/') + "/api/states/" + entityId)
                .header("Authorization", "Bearer $token").header("Accept", "application/json").get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) null else JSONObject(response.body?.string().orEmpty()).let {
                    if (it.optString("entity_id") == entityId && !it.isNull("state") &&
                        it.optJSONObject("attributes")?.optBoolean("restored", false) != true) it.optString("state") else null
                }
            }
        } catch (_: Exception) { null }
    }

    data class LoadedMaterials(val names: List<String>, val unknown: Int, val unavailable: Boolean)

    /** Read current material attributes only from verified owned slot entities. Empty slots
     * are excluded, offline/unknown slots do not manufacture a preset. */
    fun loadedMaterials(target: Target, registry: HomeAssistantRegistry.Snapshot,
                        claimedByOther: Set<String> = emptySet(), read: (String) -> JSONObject?): LoadedMaterials {
        val exactParent = resolveParent(target,registry,claimedByOther)?.takeIf {
            it.manufacturer.equals("Anycubic",true) && it.viaDeviceId.isBlank() && it.identifiers.any { id -> id.first == "anycubic" && id.second.isNotBlank() } &&
                registry.devices.count { device -> device.id == it.id } == 1
        } ?: return LoadedMaterials(emptyList(),0,true)
        val result = detect(target, registry, claimedByOther) { id -> read(id)?.takeIf { it.optString("entity_id") == id }?.optString("state") }
        val names = linkedMapOf<String,String>()
        var unknown = 0
        var unavailable = result.status in setOf(Status.UNVERIFIED, Status.UNAVAILABLE, Status.AMBIGUOUS) || result.unverified > 0
        val parent = exactParent
        val aceSlots = result.confirmed.flatMap { box -> box.sensorIds.filter { id ->
            registry.entities.singleOrNull { it.id == id }?.let { sensorRank(it) == 3 && it.platform == "anycubic" } == true
        } }
        val directSlots = parent?.let { device ->
            val serials = device.identifiers.filter { it.first == "anycubic" }.map { it.second }
            registry.entities.filter { entity ->
                entity.deviceId == device.id && !entity.disabled && entity.platform == "anycubic" && idPattern.matches(entity.id) &&
                    registry.entities.count { it.id == entity.id } == 1 &&
                    (entity.translationKey == "external_spool" || (entity.translationKey.isBlank() && normal(entity.originalName) == "external spool")) &&
                    (entity.uniqueId.isBlank() || serials.any { entity.uniqueId.equals("${it}_external_spool",true) })
            }.map { it.id }
        }.orEmpty()
        for (id in (aceSlots + directSlots).distinct()) {
            val state = read(id)
            if (state == null || state.optString("entity_id") != id || state.optJSONObject("attributes")?.optBoolean("restored", false) == true) { unavailable = true; continue }
            val value = state.optString("state").trim().lowercase(Locale.ROOT)
            if (value in setOf("empty","none","not loaded","no filament")) continue
            if (value in setOf("","unavailable","unknown","null","offline","disconnected","—")) { unavailable = true; continue }
            val material = state.optJSONObject("attributes")?.optString("material").orEmpty().trim()
            if (material.isEmpty() || material.lowercase(Locale.ROOT) in setOf("none","unknown","null","unavailable","empty") ||
                material.length > 50 || material.any { it.isISOControl() }) { unknown++; continue }
            names.putIfAbsent(material.uppercase(Locale.ROOT),material)
        }
        return LoadedMaterials(names.values.toList(),unknown,unavailable)
    }

    fun totals(result: Result): Map<Kind, Int> = result.confirmed.groupingBy { it.kind }.eachCount()
}
