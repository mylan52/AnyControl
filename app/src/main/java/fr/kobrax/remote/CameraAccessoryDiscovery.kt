package fr.kobrax.remote

import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

/** Camera and lighting roles require the actual Anycubic printer registry owner.
 * The upstream integration uses serial_camera, serial_camera_light, serial_chamber_light;
 * user-renamed labels and areas are not identity evidence. */
internal object CameraAccessoryDiscovery {
    val roles = listOf("camera", "camera_light", "chamber_light")
    private val idPattern = Regex("^[a-z_]+\\.[a-z0-9_]+$")

    data class Candidate(val id: String, val label: String)
    data class Plan(val selected: Map<String, String>, val ambiguous: Map<String, List<Candidate>>)

    private fun norm(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "_").trim('_')

    private fun aliases(role: String): Set<String> =
        PrinterEntityDiscovery.roles[role]?.aliases?.map(::norm)?.toSet().orEmpty()

    private fun ownerVerified(device: PrinterEntityDiscovery.Device): Boolean =
        !device.disabled && device.viaDeviceId.isBlank() && device.manufacturer.equals("Anycubic", true) &&
            device.identifiers.any { it.first == "anycubic" && it.second.isNotBlank() }

    /** Domain camera proves its function on a verified integration/device when the
     * registry has no stronger metadata. Switches, however, must match the exact
     * Anycubic serial-role unique ID: a generic switch or outlet is never a lamp. */
    fun matchesRole(device: PrinterEntityDiscovery.Device, entity: PrinterEntityDiscovery.Entity, role: String): Boolean {
        if (role !in roles || !ownerVerified(device) || entity.disabled || entity.deviceId != device.id ||
            entity.platform != "anycubic" || !idPattern.matches(entity.id)) return false
        val domain = entity.id.substringBefore('.')
        val definition = PrinterEntityDiscovery.roles.getValue(role)
        if (!definition.acceptsDomain(domain)) return false
        val accepted = aliases(role)
        val translation = norm(entity.translationKey)
        val original = norm(entity.originalName)
        val serials = device.identifiers.filter { it.first == "anycubic" }.map { it.second }
        val exactUnique = serials.any { serial ->
            accepted.any { suffix -> entity.uniqueId.equals("${serial}_$suffix", ignoreCase = true) }
        }
        // If a unique ID is present, accept only the device's exact known role; no prefix guessing.
        if (entity.uniqueId.isNotBlank() && !exactUnique) return false
        if (translation.isNotBlank() && translation !in accepted) return false
        if (domain == "switch") return exactUnique
        if (exactUnique || translation in accepted || original in accepted) return true
        // Native camera domain on an exact owned Anycubic device is itself camera evidence.
        return role == "camera" && domain == "camera" && entity.uniqueId.isBlank() && translation.isBlank()
    }

    /** All viable alternatives are shown rather than selecting a favorite by prefix/area.
     * The previous explicitly saved association survives if still valid and unique. */
    fun plan(device: PrinterEntityDiscovery.Device, entities: List<PrinterEntityDiscovery.Entity>,
             previous: Map<String, String> = emptyMap(), reserved: Set<String> = emptySet()): Plan {
        val unique = entities.groupBy { it.id }.values.filter { it.size == 1 }.map { it.single() }
        val candidates = roles.associateWith { role ->
            unique.filter { it.id !in reserved && matchesRole(device, it, role) }
                .map { Candidate(it.id, it.displayName.ifBlank { it.originalName }.ifBlank { it.id }) }
                .sortedBy { it.id }
        }
        val chosen = linkedMapOf<String, String>()
        val ambiguous = linkedMapOf<String, List<Candidate>>()
        for (role in roles) {
            val options = candidates.getValue(role)
            val old = previous[role]
            when {
                old != null && options.any { it.id == old } -> chosen[role] = old
                options.size == 1 -> chosen[role] = options.single().id
                options.size > 1 -> ambiguous[role] = options
            }
        }
        // A single entity must not be used by two different controls.
        val duplicates = chosen.values.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        for (role in chosen.filterValues { it in duplicates }.keys.toList()) {
            chosen.remove(role)
            ambiguous[role] = candidates.getValue(role)
        }
        return Plan(chosen, ambiguous)
    }

    fun available(role: String, state: JSONObject): Boolean {
        val value = state.optString("state").trim().lowercase(Locale.ROOT)
        return when (role) {
            "camera" -> value in setOf("idle", "streaming", "recording", "on")
            "camera_light", "chamber_light" -> value in setOf("on", "off")
            else -> false
        }
    }

    fun lightService(entityId: String, service: String): String? {
        val domain = entityId.substringBefore('.')
        if (!idPattern.matches(entityId) || domain !in setOf("light", "switch") ||
            service !in setOf("turn_on", "turn_off", "toggle")) return null
        return "/api/services/$domain/$service"
    }
}
