package fr.kobrax.remote

import org.json.JSONArray
import org.json.JSONObject

/** Plan all pending profiles against one registry snapshot. No name/area-based guessing,
 * no first-wins assignment, and no replacement of a previously selected HA device. */
internal object AutomaticPrinterBinding {
    enum class State { WAITING, AMBIGUOUS, MISSING_ENTITIES, BOUND }
    data class Plan(val bindings: Map<String, JSONObject>, val states: Map<String, State>)

    fun plan(profiles: JSONArray, registry: HomeAssistantRegistry.Snapshot, epoch: String): Plan {
        if (epoch.isBlank()) return Plan(emptyMap(), emptyMap())
        val items = (0 until profiles.length()).mapNotNull { profiles.optJSONObject(it) }
        fun model(p: JSONObject) = AnycubicPrinterCatalog.find(p.optString("model_id"))
            ?: AnycubicPrinterCatalog.infer(p.optString("name"))
        val reserved = items.flatMap { p ->
            p.optJSONObject("entities")?.let { obj -> obj.keys().asSequence().map { obj.optString(it) }.toList() }.orEmpty()
        }.filter { it.isNotBlank() }.toSet()
        val claimed = items.map { it.optString("ha_device_id") }.filter { it.isNotBlank() }.toSet() +
            registry.entities.filter { it.id in reserved }.map { it.deviceId }
        // Existing mapped or legacy profiles are never silently migrated to a different device.
        val pending = items.filter {
            it.optBoolean("isolated_entities") && it.optString("ha_device_id").isBlank() &&
                (it.optJSONObject("entities")?.length() ?: 0) == 0 &&
                it.optString("name").isNotBlank() && model(it) != null
        }
        val candidates = pending.associateWith { p ->
            val name = model(p)!!.name
            registry.devices.filter { it.id.isNotBlank() && it.id !in claimed &&
                registry.devices.count { other -> other.id == it.id } == 1 &&
                CentralHaProfiles.deviceEligible(it, name) }
        }
        val result = linkedMapOf<String, JSONObject>()
        val states = linkedMapOf<String, State>()
        for (profile in pending) {
            val name = profile.optString("name")
            val possible = candidates.getValue(profile)
            val device = possible.singleOrNull()
            if (possible.isEmpty()) { states[name] = State.WAITING; continue }
            if (device == null || candidates.values.count { group -> group.any { it.id == device.id } } != 1 ||
                items.count { it.optString("name").equals(name, true) } != 1) {
                states[name] = State.AMBIGUOUS; continue
            }
            val unique = registry.entities.groupBy { it.id }.values.filter { it.size == 1 }.map { it.single() }
            val found = PrinterEntityDiscovery.match(device.id, unique.filter { it.platform == "anycubic" }, reserved)
            val mappings = JSONObject()
            found.entities.filterKeys { it !in CameraAccessoryDiscovery.roles }.forEach { (role, id) -> mappings.put(role, id) }
            CameraAccessoryDiscovery.plan(device, unique, reserved = reserved).selected.forEach { (role, id) -> mappings.put(role, id) }
            val duplicated = mappings.keys().asSequence().groupBy { mappings.optString(it) }.values.filter { it.size > 1 }.flatten()
            duplicated.forEach { mappings.remove(it) }
            val next = JSONObject(profile.toString()).put("ha_device_id", device.id).put("entities", mappings)
                .put("isolated_entities", true).put(CentralHaProfiles.BINDING_EPOCH, epoch)
            // Do not mark an incomplete device registry as a configured printer without status.
            if (!mappings.has("status") || !CentralHaProfiles.verified(next, model(profile)!!.name, registry, claimed, reserved)) {
                states[name] = State.MISSING_ENTITIES; continue
            }
            result[name] = next
            states[name] = State.BOUND
        }
        return Plan(result, states)
    }
}
