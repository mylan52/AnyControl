package fr.kobrax.remote

import org.json.JSONObject
import java.io.IOException

/** This confirmation belongs to one original 3MF request only, never preferences. */
internal data class SliceProjectOptions(
    val arrange: Boolean = true,
    val plate: Int = 0,
    val confirmSameFilamentAllSlots: Boolean = false
) {
    companion object {
        const val SAME_FILAMENT = "confirm_same_filament_all_slots"

        fun confirmationLabel(english: Boolean): String =
            if (english) "Apply the selected filament profile to every color / spool in the project (same material)"
            else "Appliquer le profil filament choisi à toutes les couleurs / bobines du projet (même matériau)"

        fun confirmationHint(english: Boolean): String =
            if (english) "Check only if every spool uses the same material and can use this filament profile. Colors and assignments are retained; this does not authorize mixed materials."
            else "Coche uniquement si toutes les bobines utilisent le même matériau et peuvent utiliser ce profil. Les couleurs et affectations sont conservées ; ce n’est pas une autorisation de mélange de matériaux."

        fun rejected(status: Int, rawBody: String, confirmed: Boolean, english: Boolean): String {
            val detail = try { JSONObject(rawBody).optString("detail").ifBlank { rawBody } } catch (_: Exception) { rawBody }
            val reason = if (english) "Slicing rejected (HTTP $status): " else "Tranchage refusé (HTTP $status) : "
            val boundedDetail = detail.take(600)
            val requiresConfirmation = detail.contains(SAME_FILAMENT, ignoreCase = true)
            return reason + boundedDetail + when {
                confirmed && status in listOf(400, 422) -> if (english)
                    "\nIf this option is not recognized, Any Slicer 0.6.17-alpha or newer is required."
                    else "\nSi cette option n’est pas reconnue, Any Slicer 0.6.17-alpha ou une version ultérieure est nécessaire."
                !confirmed && requiresConfirmation -> if (english)
                    "\nReopen the original 3MF preview and explicitly confirm only if all spools use the same material."
                    else "\nRouvre l’aperçu du 3MF original et confirme explicitement uniquement si toutes les bobines utilisent le même matériau."
                else -> ""
            }
        }
    }

    data class FilamentSlots(val count: Int, val colors: List<String>) {
        fun summary(english: Boolean): String =
            (if (english) "$count filament slot(s)" else "$count emplacement(s) de filament") +
                if (colors.isEmpty()) "" else " · " + colors.joinToString(", ")

        companion object {
            fun parse(response: JSONObject): FilamentSlots {
                val raw = response.opt("count") as? Number ?: throw IOException("Nombre de bobines non confirmé.")
                val count = raw.toInt()
                if (raw.toDouble() != count.toDouble() || count !in 1..19)
                    throw IOException("Nombre de bobines non confirmé.")
                val array = response.optJSONArray("colors") ?: throw IOException("Informations des bobines non confirmées.")
                if (array.length() > count) throw IOException("Informations des bobines incohérentes.")
                val colors = (0 until array.length()).mapNotNull { i ->
                    (array.opt(i) as? String)?.takeIf { it.matches(Regex("^#?[0-9a-fA-F]{6}([0-9a-fA-F]{2})?$")) }
                }
                return FilamentSlots(count, colors)
            }
        }
    }

    /** The server inspects the actual uploaded 3MF; a multi-slot project must stop
     * before slicing unless this exact request was explicitly confirmed in the UI. */
    fun requireSlotConfirmation(slots: FilamentSlots, english: Boolean) {
        if (slots.count > 1 && !confirmSameFilamentAllSlots) {
            throw IOException(slots.summary(english) + "\n" + if (english)
                "Reopen the original 3MF preview and explicitly confirm only if all spools use the same material."
                else "Rouvre l’aperçu du 3MF original et confirme explicitement uniquement si toutes les bobines utilisent le même matériau.")
        }
    }

    /** Reject a forged/misrouted confirmation for STL or transformed 3MF. */
    fun validateSource(extension: String, prepared: Boolean) {
        if (confirmSameFilamentAllSlots && (!extension.equals("3mf", true) || prepared))
            throw IOException("La confirmation des bobines concerne uniquement le projet 3MF original.")
    }

    fun requireSupportedMachine(supported: Boolean, english: Boolean) {
        if (confirmSameFilamentAllSlots && !supported)
            throw IOException(if (english) "Multi-slot slicing is validated only for Kobra X 0.4 mm."
                else "Tranchage multi-bobines validé uniquement pour Kobra X 0,4 mm.")
    }

    fun requireFilamentCapability(capabilities: JSONObject?, english: Boolean) {
        if (confirmSameFilamentAllSlots && capabilities?.opt(SAME_FILAMENT) != true) {
            throw IOException(if (english)
                "Any Slicer 0.6.17-alpha or newer is required to apply the selected filament profile to every spool."
                else "Cette option nécessite Any Slicer 0.6.17-alpha ou une version ultérieure.")
        }
    }

    fun applyFilamentConfirmation(payload: JSONObject, extension: String, prepared: Boolean) {
        validateSource(extension, prepared)
        if (confirmSameFilamentAllSlots) payload.put(SAME_FILAMENT, true)
        else payload.remove(SAME_FILAMENT)
    }
}
