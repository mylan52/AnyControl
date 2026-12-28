package fr.kobrax.remote

import org.json.JSONArray
import org.json.JSONObject

/** A printer profile is an association inside the one shared HA instance, not a connection. */
internal object CentralHaProfiles {
    const val BINDING_EPOCH = "ha_binding_epoch"
    const val REGISTRY_EPOCH = "ha_registry_epoch"

    fun sanitize(profiles: JSONArray, resetBindings: Boolean = false): JSONArray = JSONArray().apply {
        for (i in 0 until profiles.length()) {
            val original = profiles.optJSONObject(i) ?: continue
            val copy = JSONObject(original.toString())
            // Never retain an old URL/token anywhere inside the printer profile.
            val legacy = copy.has("ha_host") || copy.has("ha_token")
            copy.remove("ha_host"); copy.remove("ha_token")
            if (legacy || resetBindings) {
                copy.remove(BINDING_EPOCH)
                copy.put("isolated_entities", true)
            }
            put(copy)
        }
    }

    fun bound(profile: JSONObject?, epoch: String): Boolean =
        profile != null && epoch.isNotBlank() && profile.optString(BINDING_EPOCH) == epoch &&
            profile.optString("ha_device_id").isNotBlank() && profile.optJSONObject("entities")?.length()?.let { it > 0 } == true

    /** Exact device, exact model, manufacturer/integration identity and every retained
     * mapped entity belonging to that device. Never reconstruct a missing device. */
    fun verified(profile: JSONObject, modelName: String, registry: HomeAssistantRegistry.Snapshot,
                 otherDeviceIds: Set<String> = emptySet(), otherEntityIds: Set<String> = emptySet()): Boolean {
        val id = profile.optString("ha_device_id")
        if (id.isBlank() || id in otherDeviceIds || modelName.isBlank()) return false
        val device = registry.devices.singleOrNull { it.id == id && !it.disabled } ?: return false
        if (!device.manufacturer.equals("Anycubic", true) || device.viaDeviceId.isNotBlank() ||
            device.identifiers.none { it.first == "anycubic" } ||
            !PrinterEntityDiscovery.samePrinterModel(device.model, modelName)) return false
        val mappings = profile.optJSONObject("entities") ?: return false
        if (mappings.length() == 0) return false
        val ids = mutableSetOf<String>()
        val own = registry.entities.filter { it.deviceId == id && !it.disabled && it.platform == "anycubic" }
        return mappings.keys().asSequence().all { role ->
            val entity = ProfileCapabilities.mappedEntity(profile, role)
            entity != null && entity !in otherEntityIds && ids.add(entity) && own.count { it.id == entity } == 1 &&
                (role !in CameraAccessoryDiscovery.roles || CameraAccessoryDiscovery.matchesRole(device, own.single { it.id == entity }, role))
        }
    }

    fun deviceEligible(device: PrinterEntityDiscovery.Device, model: String): Boolean =
        !device.disabled && device.viaDeviceId.isBlank() && device.manufacturer.equals("Anycubic", true) &&
            device.identifiers.any { it.first == "anycubic" } &&
            PrinterEntityDiscovery.samePrinterModel(device.model, model)

    /** Existing explicitly configured slicer overrides remain local to the printer.
     * The central slicer default is only used when the profile has no explicit override. */
    fun slicerSaved(profile: JSONObject?, defaultUrl: String?): Pair<String, Boolean?> {
        val saved = profile?.optString("slicer_url").orEmpty().trim().trimEnd('/')
        val mode = profile?.takeIf { it.has("slicer_url_explicit") }?.optBoolean("slicer_url_explicit")
        val global = defaultUrl.orEmpty().trim().trimEnd('/')
        return if (saved.isNotBlank() && (mode == true || global.isBlank())) saved to mode
        else global to null
    }
}
