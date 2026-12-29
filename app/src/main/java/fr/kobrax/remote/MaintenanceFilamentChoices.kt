package fr.kobrax.remote

/** Exact, printer-scoped catalogue shared by both maintenance assistants.
 * A loaded material proves neither its temperature nor that a finished part used it. */
internal object MaintenanceFilamentChoices {
    enum class Source { LOCAL, LOADED, SLICER }
    data class Choice(val name: String, val material: String?, val loaded: Boolean,
                      val source: Source, val remote: SmartPreheatPolicy.RemotePreset? = null)
    fun build(heating: SmartPreheatPolicy.Heating, loaded: List<String>,
              remote: List<SmartPreheatPolicy.RemotePreset>): List<Choice> {
        val known = if (heating == SmartPreheatPolicy.Heating.NOZZLE)
            PrinterMaintenancePolicy.materials.map { it.name } else PrinterMaintenancePolicy.bedMaterials.map { it.name }
        val names = loaded.map { it.trim() }.filter { it.isNotBlank() && it.length <= 50 && it.none(Char::isISOControl) }
            .distinctBy { it.uppercase(java.util.Locale.ROOT) }
        fun isLoaded(name: String?) = name != null && names.any { it.equals(name.trim(), true) }
        val local = known.map { Choice(it,it,isLoaded(it),Source.LOCAL) }
        val detected = names.filter { n -> known.none { it.equals(n,true) } }
            .map { Choice(it,it,true,Source.LOADED) }
        val exact = remote.map { Choice(it.name,it.material,isLoaded(it.material),Source.SLICER,it) }
        return (local + detected + exact).sortedByDescending { it.loaded }
    }

    /** Normal profile temperature only, never a hotter unclogging or release procedure.
     * Missing or invalid values require an explicitly entered manufacturer value. */
    fun suggested(choice: Choice, modelId: String?, heating: SmartPreheatPolicy.Heating): Int? {
        val raw = when (choice.source) {
            Source.LOCAL -> if (heating == SmartPreheatPolicy.Heating.NOZZLE)
                PrinterMaintenancePolicy.materials.singleOrNull { it.name == choice.name }?.suggested
            else PrinterMaintenancePolicy.bedMaterials.singleOrNull { it.name == choice.name }?.suggested
            Source.LOADED -> null
            Source.SLICER -> if (heating == SmartPreheatPolicy.Heating.NOZZLE) choice.remote?.nozzle else choice.remote?.bed?.takeIf { choice.remote.bedType != null }
        }
        return raw?.takeIf { choice.source == Source.LOCAL || permitted(choice.name, modelId, heating, it) }
    }
    fun permitted(name: String, modelId: String?, heating: SmartPreheatPolicy.Heating, value: Int): Boolean {
        if (heating == SmartPreheatPolicy.Heating.BOTH || name.isBlank()) return false
        if (heating.nozzle && value !in 150..280 || heating.bed && value !in 30..110) return false
        return SmartPreheatPolicy.manualPreset(name,value.takeIf { heating.nozzle },value.takeIf { heating.bed },modelId,heating) != null
    }

    data class Selection(val choice: Choice, val value: Int, val modelId: String?, val heating: SmartPreheatPolicy.Heating)
    fun resolve(choice: Choice?, modelId: String?, heating: SmartPreheatPolicy.Heating, entered: Int?, confirmed: Boolean): Selection? {
        if (choice == null || !confirmed || heating == SmartPreheatPolicy.Heating.BOTH) return null
        val reference = suggested(choice,modelId,heating)
        val value = reference ?: entered ?: return null
        if (choice.source != Source.LOCAL && !permitted(choice.name,modelId,heating,value)) return null
        if (choice.source == Source.LOCAL && reference == null) return null
        return Selection(choice,value,modelId,heating)
    }
    fun nozzle(selection: Selection): PrinterMaintenancePolicy.Material? {
        if (selection.heating != SmartPreheatPolicy.Heating.NOZZLE) return null
        return if (selection.choice.source == Source.LOCAL)
            PrinterMaintenancePolicy.materials.singleOrNull { it.name == selection.choice.name && it.suggested == selection.value }
        else if (resolve(selection.choice,selection.modelId,selection.heating,selection.value,true) == selection)
            PrinterMaintenancePolicy.Material(selection.choice.name,selection.value..selection.value,selection.value,selection)
        else null
    }
    fun bed(selection: Selection): PrinterMaintenancePolicy.BedMaterial? {
        if (selection.heating != SmartPreheatPolicy.Heating.BED) return null
        return if (selection.choice.source == Source.LOCAL)
            PrinterMaintenancePolicy.bedMaterials.singleOrNull { it.name == selection.choice.name && it.suggested == selection.value }
        else if (resolve(selection.choice,selection.modelId,selection.heating,selection.value,true) == selection)
            PrinterMaintenancePolicy.BedMaterial(selection.choice.name,selection.value..selection.value,selection.value,selection)
        else null
    }
}
