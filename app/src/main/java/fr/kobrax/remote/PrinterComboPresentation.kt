package fr.kobrax.remote

/** Tile-only representation of the printer and its registry-confirmed external ACEs.
 * A Combo choice in the catalogue is not evidence that the hardware is connected.
 * Never use a marketing bundle showing the wrong accessory or number of boxes. */
internal object PrinterComboPresentation {
    data class Accessory(val kind: AceAccessoryDiscovery.Kind, val count: Int, val drawable: Int?)
    data class Appearance(
        val modelName: String?,
        val printerDrawable: Int,
        val combo: Boolean,
        /** Nonempty for combinations without an exact bundled photograph. */
        val composition: List<Accessory> = emptyList()
    )
    private val photos = mapOf(
        ("kobra_x" to AceAccessoryDiscovery.Kind.ACE_2_PRO) to R.drawable.printer_kobra_x_combo,
        ("kobra_4" to AceAccessoryDiscovery.Kind.ACE_2_PRO) to R.drawable.printer_kobra_4_combo,
        ("kobra_3" to AceAccessoryDiscovery.Kind.ACE_PRO) to R.drawable.printer_kobra_3_combo,
        ("kobra_3_v2" to AceAccessoryDiscovery.Kind.ACE_PRO) to R.drawable.printer_kobra_3_v2_combo,
        ("kobra_3_max" to AceAccessoryDiscovery.Kind.ACE_PRO) to R.drawable.printer_kobra_3_max_combo,
        ("kobra_3_max_v2" to AceAccessoryDiscovery.Kind.ACE_2_PRO) to R.drawable.printer_kobra_3_max_v2_combo,
        ("kobra_s1" to AceAccessoryDiscovery.Kind.ACE_2_PRO) to R.drawable.printer_kobra_s1_ace_2_pro_combo
        // Other generations and multiple boxes use the correct separate illustrations.
    )

    fun resolve(model: AnycubicPrinterModel?, technology: String?, result: AceAccessoryDiscovery.Result?): Appearance {
        val bareId = model?.id?.let(AceAccessoryDiscovery::standaloneModelId)
        val bare = bareId?.let(AnycubicPrinterCatalog::find)
        val base = Appearance(bare?.name ?: model?.name, AnycubicPrinterCatalog.standaloneDrawable(model, technology), false)
        if (bare == null || bare.technology != "fdm" ||
            result?.status != AceAccessoryDiscovery.Status.VERIFIED) return base

        val external = result.confirmed
            .filter { it.kind != AceAccessoryDiscovery.Kind.BUILT_IN }
            .distinctBy { it.deviceId }
        if (external.isEmpty()) return base
        val comboName = bare.name + if (bareId == "kobra_s1" && external.size == 1 &&
            external.single().kind == AceAccessoryDiscovery.Kind.ACE_2_PRO) " ACE 2 Pro Combo" else " Combo"
        if (external.size == 1) {
            photos[bare.id to external.single().kind]?.let { photograph ->
                return Appearance(comboName, photograph, true)
            }
        }
        val composition = external.groupingBy { it.kind }.eachCount().entries.sortedBy { it.key.ordinal }.map { (kind, count) ->
            Accessory(kind, count, when (kind) {
                AceAccessoryDiscovery.Kind.ACE_PRO -> R.drawable.accessory_ace_pro
                AceAccessoryDiscovery.Kind.ACE_2_PRO -> R.drawable.accessory_ace_2_pro
                else -> null // A registered but unidentified model must not masquerade as ACE 1/2.
            })
        }
        return Appearance(comboName, base.printerDrawable, true, composition)
    }
}
