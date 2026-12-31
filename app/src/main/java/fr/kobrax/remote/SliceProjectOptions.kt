package fr.kobrax.remote

import org.json.JSONObject
import java.io.IOException

/** This confirmation belongs to one original 3MF request only, never preferences. */
internal data class SliceProjectOptions(
    val arrange: Boolean = true,
    val plate: Int = 0,
    val confirmSameFilamentAllSlots: Boolean = false,
    val printSequence: PrintSequence = PrintSequence.BY_LAYER
) {
    enum class PrintSequence(val wire: String) { BY_LAYER("by layer"), PROJECT("project") }
    enum class ColorMode(val wire: String) { KEEP("keep"), MONO("monochrome") }
    companion object {
        const val SEQUENCE_CAPABILITY = "print_sequence_override"
        const val COLOR_CAPABILITY = "color_mode"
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

    data class FilamentSlots(val count: Int, val colors: List<String>, val sourceProfiles: List<String?> = emptyList(), val sourceColorsBySlot: List<String?> = emptyList()) {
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
                val sourceProfiles = response.optJSONArray("source_profiles")?.let { names ->
                    if (names.length() != count) throw IOException("Profils filament source incohérents.")
                    (0 until count).map { SlicerEnhancements.safeProfile(names.opt(it)) }
                }.orEmpty()
                val orderedColors = response.optJSONArray("source_colors")?.let { values ->
                    if (values.length() != count) throw IOException("Couleurs source incohérentes.")
                    (0 until count).map { i -> (values.opt(i) as? String)?.takeIf { it.matches(Regex("^#?[0-9a-fA-F]{6}([0-9a-fA-F]{2})?$")) } }
                } ?: colors.takeIf { it.size == count }.orEmpty()
                return FilamentSlots(count, colors, sourceProfiles, orderedColors)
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


/** Immutable per-job negotiated contract. Legacy omissions are deliberate; an unsupported
 * by-layer request or monocouleur conversion never silently drops its fields. */
internal data class SliceRequestContract(
    val printSequence: SliceProjectOptions.PrintSequence?,
    val colorMode: SliceProjectOptions.ColorMode?,
    val sourceSlots: Int?,
    val sameFilamentConfirmed: Boolean,
    val sourceColors: List<String> = emptyList(),
    val arrange: Boolean = true,
    val plate: Int = 0
) {
    companion object {
        fun create(options: SliceProjectOptions, capabilities: JSONObject?, original3mf: Boolean,
                   sameMachine: Boolean, slots: SliceProjectOptions.FilamentSlots?,
                   colorMode: SliceProjectOptions.ColorMode?, english: Boolean): SliceRequestContract {
            val sequenceSupported = capabilities?.opt(SliceProjectOptions.SEQUENCE_CAPABILITY) == true
            val colorSupported = capabilities?.opt(SliceProjectOptions.COLOR_CAPABILITY) == true
            if (options.printSequence == SliceProjectOptions.PrintSequence.BY_LAYER && !sequenceSupported)
                throw IOException(if (english) "By-layer printing requires Any Slicer 0.6.20-alpha or newer." else
                    "L’ordre par couche nécessite Any Slicer 0.6.20-alpha ou une version ultérieure.")
            if (colorMode != null && (!original3mf || slots == null || slots.count < 2))
                throw IOException("Conversion / confirmation des couleurs hors projet 3MF original multi-emplacements.")
            if (original3mf && (capabilities?.opt(SliceProjectOptions.SAME_FILAMENT) == true || colorSupported) && slots == null)
                throw IOException("Emplacements de filament non vérifiés.")
            if (colorMode == SliceProjectOptions.ColorMode.MONO && !colorSupported)
                throw IOException(if (english) "Single-color conversion requires Any Slicer 0.6.20-alpha or newer."
                    else "Le mode monocouleur nécessite Any Slicer 0.6.20-alpha ou une version ultérieure.")
            val multi = (slots?.count ?: 1) > 1
            if (multi && colorMode != SliceProjectOptions.ColorMode.MONO) {
                if (colorMode != SliceProjectOptions.ColorMode.KEEP)
                    throw IOException("Choisis explicitement le mode de couleurs du projet.")
                if (!sameMachine) throw IOException("Conservation multi-bobines validée uniquement pour Kobra X 0,4 mm.")
                options.requireSlotConfirmation(slots!!, english)
                options.requireFilamentCapability(capabilities, english)
            }
            if (options.confirmSameFilamentAllSlots && (!multi || colorMode == SliceProjectOptions.ColorMode.MONO))
                throw IOException("Confirmation filament incompatible avec la demande.")
            return SliceRequestContract(
                options.printSequence.takeIf { sequenceSupported },
                colorMode.takeIf { colorSupported },
                slots?.count,
                multi && colorMode != SliceProjectOptions.ColorMode.MONO && options.confirmSameFilamentAllSlots,
                slots?.colors.orEmpty(), options.arrange, options.plate
            )
        }

        fun fromPending(item: JSONObject): SliceRequestContract? {
            val data = item.optJSONObject("slice_contract") ?: return null
            val seq = data.optString("print_sequence").takeIf(String::isNotBlank)?.let { wire ->
                SliceProjectOptions.PrintSequence.entries.singleOrNull { it.wire == wire } ?: throw IOException("Ordre enregistré invalide.")
            }
            val color = data.optString("color_mode").takeIf(String::isNotBlank)?.let { wire ->
                SliceProjectOptions.ColorMode.entries.singleOrNull { it.wire == wire } ?: throw IOException("Couleurs enregistrées invalides.")
            }
            val count = if (data.has("source_slots")) exactCount(data, "source_slots") else null
            val colors = data.optJSONArray("source_colors")?.let { array -> (0 until array.length()).map { array.optString(it) } }.orEmpty()
            return SliceRequestContract(seq, color, count, data.opt("same_filament") == true, colors,
                data.optBoolean("arrange", true), data.optInt("plate", 0))
        }

        private fun exactCount(response: JSONObject, field: String): Int {
            val value = response.opt(field) as? Number ?: throw IOException("Nombre de bobines non confirmé.")
            val count = value.toInt()
            if (count !in 1..19 || count.toDouble() != value.toDouble()) throw IOException("Nombre de bobines incohérent.")
            return count
        }
    }

    fun apply(payload: JSONObject) {
        payload.remove("print_sequence")
        payload.remove("color_mode")
        payload.remove(SliceProjectOptions.SAME_FILAMENT)
        printSequence?.let { payload.put("print_sequence", it.wire) }
        colorMode?.let { payload.put("color_mode", it.wire) }
        if (sameFilamentConfirmed) payload.put(SliceProjectOptions.SAME_FILAMENT, true)
    }

    fun requireResult(result: JSONObject) {
        if (!arrange && result.opt("arrange") != false)
            throw IOException("Disposition du projet non confirmée.")
        if (plate != 0 && result.optInt("requested_plate", -1) != plate)
            throw IOException("Plateau demandé non confirmé.")
        if (plate != 0) {
            val gcodes = result.optJSONArray("gcodes")
            if (gcodes?.length() != 1 || gcodes?.optJSONObject(0)?.optInt("plate", -1) != plate)
                throw IOException("G-code du plateau demandé non confirmé.")
        }
        if (printSequence != null && result.optString("print_sequence_requested") != printSequence.wire)
            throw IOException("Ordre d’impression demandé non confirmé par Any Slicer.")
        if (printSequence == SliceProjectOptions.PrintSequence.BY_LAYER && result.optString("print_sequence_confirmed") != "by layer")
            throw IOException("Any Slicer n’a pas confirmé le G-code par couche.")
        if (colorMode != null && result.optString("color_mode") != colorMode.wire)
            throw IOException("Mode de couleurs non confirmé par Any Slicer.")
        if (sourceSlots != null) {
            val expected = if (colorMode == SliceProjectOptions.ColorMode.MONO) 1 else sourceSlots
            // Legacy 0.6.17-19 publishes only the effective count. New modules
            // must confirm both counts when applying a color choice.
            if (exactCount(result, "filament_slot_count") != expected)
                throw IOException("Nombre de bobines du G-code incompatible.")
            if (colorMode != null && exactCount(result, "source_filament_slot_count") != sourceSlots)
                throw IOException("Nombre de bobines source non confirmé.")
            fun colors(field: String): List<String> = result.optJSONArray(field)?.let { array ->
                (0 until array.length()).map { array.optString(it) }
            } ?: throw IOException("Couleurs du G-code non confirmées.")
            if (sourceColors.isNotEmpty() && colorMode != null && colors("source_filament_colors") != sourceColors)
                throw IOException("Couleurs source non confirmées.")
            if (sourceColors.isNotEmpty() && sameFilamentConfirmed && colors("filament_colors") != sourceColors)
                throw IOException("Couleurs originales non conservées.")
        }
        if (colorMode == SliceProjectOptions.ColorMode.MONO && result.opt("monochrome_confirmed") != true)
            throw IOException("G-code monocouleur non confirmé.")
    }

    fun toPending(): JSONObject = JSONObject().apply {
        printSequence?.let { put("print_sequence", it.wire) }
        colorMode?.let { put("color_mode", it.wire) }
        sourceSlots?.let { put("source_slots", it) }
        put("same_filament", sameFilamentConfirmed)
        put("arrange", arrange)
        put("plate", plate)
        if (sourceColors.isNotEmpty()) put("source_colors", org.json.JSONArray(sourceColors))
    }

    fun summary(english: Boolean): String = when (printSequence) {
        SliceProjectOptions.PrintSequence.BY_LAYER -> if (english) "Order: by layer" else "Ordre : par couche"
        SliceProjectOptions.PrintSequence.PROJECT -> if (english) "Order: project settings" else "Ordre : paramètres du projet"
        null -> if (english) "Order: legacy module (not verified)" else "Ordre : ancien module (non vérifié)"
    } + when (colorMode) {
        SliceProjectOptions.ColorMode.MONO -> if (english) " · One physical filament (single color)" else " · Une seule bobine (monocouleur)"
        SliceProjectOptions.ColorMode.KEEP -> if (english) " · Original colors retained" else " · Couleurs d’origine conservées"
        null -> if (sameFilamentConfirmed) {
            if (english) " · Original colors, common material confirmed" else " · Couleurs d’origine, matériau commun confirmé"
        } else ""
    }
}
