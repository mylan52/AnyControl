package fr.kobrax.remote

/** Navigation is independent of model, entity registration and online state. */
object PrinterMenuPolicy {
    val pages = listOf("Accueil", "Impression", "Caméra", "Slicer", "Réglages")
    val dashboardSections = listOf("printers", "status", "tools", "alerts", "lan", "profile")

    enum class TileSettingsAction(val caption: String) {
        EDIT("Modifier le modèle / la photo"),
        DETECT("Détecter automatiquement les entités"),
        REMOVE("Supprimer de la configuration")
    }
    val tileSettingsActions = TileSettingsAction.entries.toList()

    fun shouldSelectTile(name: String, activeName: String): Boolean =
        name.isNotBlank() && !name.trim().equals(activeName.trim(), ignoreCase = true)

    enum class Route { LEGACY, MAPPED, UNAVAILABLE }

    fun route(legacy: Boolean, verifiedDevice: Boolean, mappedEntity: Boolean): Route =
        when {
            legacy -> Route.LEGACY
            verifiedDevice && mappedEntity -> Route.MAPPED
            else -> Route.UNAVAILABLE
        }

    fun canUploadGcode(legacy: Boolean, sharedEndpoint: Boolean): Boolean =
        legacy && !sharedEndpoint

    /** Bounds must come from the selected HA entity and use a recognized unit.
     * The app's conservative legacy ceiling is an additional cap, never an extension of HA limits. */
    fun numericRange(role: String, unit: String, min: Double, max: Double): ClosedFloatingPointRange<Double>? {
        val ceiling = when (role) {
            "part_fan", "aux_fan" -> if (unit == "%") 100.0 else return null
            "nozzle_target" -> if (unit in setOf("°C", "℃")) 300.0 else return null
            "bed_target" -> if (unit in setOf("°C", "℃")) 120.0 else return null
            else -> return null
        }
        if (!min.isFinite() || !max.isFinite() || min < 0.0 || min > max || min > ceiling) return null
        if (role in setOf("part_fan", "aux_fan") && max > ceiling) return null
        return min..minOf(max, ceiling)
    }

    fun dashboardOrder(saved: List<String>): List<String> =
        saved.filter { it in dashboardSections }.distinct() + dashboardSections.filter { it !in saved }
}
