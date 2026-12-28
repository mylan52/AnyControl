package fr.kobrax.remote

import java.util.Locale

/** Presentation only: never mutates the telemetry consumed by monitoring, history,
 * availability checks or printer commands. A job name left in HA at idle is not
 * evidence of an active print. */
internal object PrinterDashboardPresentation {
    data class View(val text: String, val showProgress: Boolean)

    private val resting = setOf("idle", "ready", "standby", "au repos", "prêt", "prete", "prête")
    private val jobFields = setOf("Progression", "Temps restant", "Temps écoulé", "Fichier",
        "Fin estimée", "Filament consommé", "Couche actuelle", "Couches totales")
    private val missing = setOf("", "unknown", "unavailable", "null", "none", "—")
    private val namesEn = mapOf(
        "État" to "Status", "Progression" to "Progress", "Buse" to "Nozzle",
        "Plateau" to "Bed", "Temps restant" to "Time remaining", "Temps écoulé" to "Elapsed time",
        "Fichier" to "File", "Filament consommé" to "Filament used", "Ventilateur pièce" to "Part fan",
        "Ventilateur auxiliaire" to "Auxiliary fan", "Fin estimée" to "Estimated finish",
        "Filament" to "Filament", "Couche actuelle" to "Current layer", "Couches totales" to "Total layers"
    )

    private fun normalized(raw: String?) = raw.orEmpty().trim().lowercase(Locale.ROOT)

    fun stateLabel(raw: String?, english: Boolean = false): String {
        val key = normalized(raw)
        val pair = when (key) {
            "idle", "ready", "standby", "au repos", "prêt", "prete", "prête" -> "Au repos" to "Idle"
            "printing", "impression", "impression en cours" -> "Impression en cours" to "Printing"
            "paused", "pause" -> "En pause" to "Paused"
            "pausing" -> "Mise en pause" to "Pausing"
            "resuming", "resumed" -> "Reprise" to "Resuming"
            "preheating", "heating" -> "Préchauffage" to "Heating"
            "auto_leveling", "leveling" -> "Nivellement" to "Levelling"
            "vibrating" -> "Calibration des vibrations" to "Vibration calibration"
            "flow_calibrating" -> "Calibration du débit" to "Flow calibration"
            "busy" -> "Occupée" to "Busy"
            "finished", "completed", "complete", "success" -> "Impression terminée" to "Print finished"
            "stopped", "stop", "cancelled", "canceled" -> "Impression arrêtée" to "Print stopped"
            "error", "failed", "fault" -> "Erreur" to "Error"
            "offline", "disconnected", "unavailable" -> "Indisponible" to "Unavailable"
            in missing -> "Non vérifié" to "Not verified"
            else -> return raw.orEmpty().trim()
        }
        return if (english) pair.second else pair.first
    }

    /** Status shown by the persistent notification and widget, not used for monitoring decisions. */
    fun monitorSummary(raw: String?, progress: Int?, english: Boolean = false): String {
        val headline = if (english) "Status" else "État"
        val status = normalized(raw)
        val label = "$headline : ${stateLabel(raw, english)}"
        if (status in resting || status in missing || status in setOf("offline", "disconnected")) return label
        return label + (progress?.takeIf { it in 0..100 }?.let { " · $it %" }
            ?: if (english) " · progress unavailable" else " · progression indisponible")
    }

    private fun temperatureLabel(raw: String, unit: String?): String {
        val value = raw.trim().toDoubleOrNull()?.takeIf { it.isFinite() } ?: return "—"
        // Anycubic native temperatures use Celsius; when HA declares another
        // temperature unit, convert only the display, never the raw telemetry.
        return when (unit.orEmpty().trim()) {
            "", "°C", "℃" -> "${raw.trim()} °C"
            "°F", "℉" -> String.format(Locale.ROOT, "%.1f °C", (value - 32.0) / 1.8)
            "K" -> String.format(Locale.ROOT, "%.1f °C", value - 273.15)
            else -> "—"
        }
    }

    fun render(values: Map<String, String>, english: Boolean = false,
               temperatureUnits: Map<String, String> = emptyMap()): View {
        val isResting = normalized(values["État"]) in resting
        val rows = mutableListOf<String>()
        fun label(key: String) = if (english) namesEn[key] ?: key else key
        if ("État" in values) {
            rows.add("${label("État")} : ${stateLabel(values["État"], english)}")
        }
        for ((key, raw) in values) {
            if (key == "État" || (isResting && key in jobFields)) continue
            val keyValue = normalized(raw)
            val presented = when {
                keyValue in missing || (key != "Fichier" && keyValue in resting) -> "—"
                key == "Buse" || key == "Plateau" -> temperatureLabel(raw, temperatureUnits[key])
                else -> raw.trim()
            }
            rows.add("${label(key)} : $presented")
        }
        val reportedProgress = values["Progression"]?.trim()?.toDoubleOrNull()
        return View(rows.joinToString("\n"),
            !isResting && reportedProgress != null && reportedProgress.isFinite() && reportedProgress in 0.0..100.0)
    }
}
