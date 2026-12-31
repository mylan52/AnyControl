package fr.kobrax.remote

import java.text.Normalizer
import java.util.Locale

/** Conservative registry matching: ownership is never inferred from an entity prefix. */
object PrinterEntityDiscovery {
    data class Device(
        val id: String, val model: String, val manufacturer: String, val name: String,
        val disabled: Boolean = false, val viaDeviceId: String = "",
        val identifiers: Set<Pair<String, String>> = emptySet(), val configurationUrl: String = ""
    )
    data class Entity(val id: String, val deviceId: String, val originalName: String = "", val translationKey: String = "", val disabled: Boolean = false, val platform: String = "", val uniqueId: String = "", val displayName: String = "")
    data class Role(val domain: String, val aliases: List<String>, val extraDomains: Set<String> = emptySet()) {
        val domains: Set<String> get() = setOf(domain) + extraDomains
        fun acceptsDomain(value: String): Boolean = value in domains
    }
    data class Match(val entities: Map<String, String>, val ambiguous: Set<String>)
    private fun norm(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "_").trim('_')
    private fun modelKey(value: String): String = norm(value).removePrefix("anycubic_")
        .removeSuffix("_combo").removeSuffix("_ace_2_pro").replace("_", "")
    fun samePrinterModel(a: String, b: String): Boolean =
        modelKey(a).isNotBlank() && modelKey(a) == modelKey(b)
    fun candidates(modelName: String, devices: List<Device>, claimed: Set<String>): List<Device> {
        val expected = modelKey(modelName)
        if (expected.isBlank()) return emptyList()
        return devices.filter { !it.disabled && it.id.isNotBlank() && it.id !in claimed &&
            (norm(it.manufacturer) == "anycubic" || norm(it.model).startsWith("anycubic_")) &&
            modelKey(it.model) == expected }.distinctBy { it.id }.sortedBy { it.name }
    }
    private fun role(domain: String, vararg aliases: String) = Role(domain, aliases.toList())
    val roles = linkedMapOf(
        "status" to role("sensor", "status", "printer_status", "print_status", "printer_state", "print_state", "etat"),
        "progress" to role("sensor", "progress", "print_progress", "progression", "progress_percent"),
        "nozzle" to role("sensor", "nozzle_temperature", "nozzle_temp", "hotend_temperature", "temperature_buse"),
        "bed" to role("sensor", "bed_temperature", "bed_temp", "platform_temperature", "temperature_plateau"),
        "elapsed" to role("sensor", "elapsed_time", "print_elapsed_time", "elapsed_print_time", "time_elapsed"),
        "remaining" to role("sensor", "time_remaining", "remaining_time", "print_time_remaining", "temps_restant"),
        "file" to role("sensor", "file_name", "filename", "print_file_name", "current_file", "nom_du_fichier"),
        "printing" to role("binary_sensor", "printing", "is_printing"),
        "pause" to role("button", "pause", "pause_print", "pause_printing"),
        "resume" to role("button", "resume", "resume_print", "resume_printing"),
        "stop" to role("button", "stop", "stop_print", "stop_printing", "cancel_print"),
        "camera" to role("camera", "camera", "printer_camera", "camera_stream"),
        "camera_light" to Role("light", listOf("camera_light", "lumiere_camera", "camera_lamp", "camera_led", "lumiere_de_la_camera"), setOf("switch")),
        "chamber_light" to Role("light", listOf("chamber_light", "enclosure_light", "lumiere_enceinte", "chamber_led", "enclosure_lamp", "lumiere_de_l_enceinte"), setOf("switch")),
        "nozzle_target" to role("number", "nozzle_target", "nozzle_target_temperature", "target_nozzle_temperature"),
        "bed_target" to role("number", "bed_target", "bed_target_temperature", "target_bed_temperature"),
        "part_fan" to role("number", "fan_speed", "part_cooling_fan", "part_fan"),
        "aux_fan" to role("number", "auxiliary_fan", "aux_fan"),
        "filament_used" to role("sensor", "filament_used", "filament_consumed", "filament_usage"),
        "filament_runout" to role("binary_sensor", "filament_runout", "filament_out"),
        "speed" to role("select", "print_speed", "printing_speed", "speed_mode", "print_speed_mode")
    )
    private fun score(entity: Entity, role: Role): Int {
        if (!entity.id.matches(Regex("^[a-z_]+\\.[a-z0-9_]+$")) || entity.id.substringBefore('.') != role.domain) return 0
        val key = norm(entity.translationKey)
        if (key in role.aliases || norm(entity.originalName) in role.aliases) return 2
        if (key.isNotBlank()) return 0
        val id = entity.id.substringAfter('.')
        return if (role.aliases.any { id == it || id.endsWith("_$it") }) 1 else 0
    }
    fun match(deviceId: String, entities: List<Entity>, reservedEntityIds: Set<String> = emptySet()): Match {
        if (deviceId.isBlank()) return Match(emptyMap(), emptySet())
        val own = entities.filter { !it.disabled && it.deviceId == deviceId && it.id !in reservedEntityIds }.distinctBy { it.id }
        val chosen = linkedMapOf<String, String>(); val ambiguous = linkedSetOf<String>()
        for ((key, role) in roles) {
            val candidates = own.map { it to score(it, role) }.filter { it.second > 0 }
            val max = candidates.maxOfOrNull { it.second } ?: continue
            val best = candidates.filter { it.second == max }
            if (best.size == 1) chosen[key] = best.single().first.id else ambiguous.add(key)
        }
        val duplicates = chosen.values.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        chosen.filterValues { it in duplicates }.keys.toList().forEach { chosen.remove(it); ambiguous.add(it) }
        return Match(chosen, ambiguous)
    }
}
