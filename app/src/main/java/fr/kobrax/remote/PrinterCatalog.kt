package fr.kobrax.remote

import java.util.Locale

/**
 * Modèles Anycubic disponibles dans l'assistant d'ajout.
 *
 * Les modèles avec une illustration exacte embarquent une vue détourée sur fond transparent
 * (ressources `res/drawable-nodpi/printer_*.webp`) afin de fonctionner hors ligne,
 * sans dépendre d'un CDN externe ni de bannières commerciales.
 * Les illustrations montrent la machine avec le plateau vide ; les sources des
 * vues retouchées sont référencées dans docs/printer-image-sources.md.
 * Les modèles sans vue exacte validée utilisent une silhouette neutre par technologie.
 * Voir aussi docs/printer-catalog-audit.md.
 */
data class AnycubicPrinterModel(
    val id: String,
    val name: String,
    /** "fdm" or "resin" */
    val technology: String,
    val imageUrl: String,
    val drawableRes: Int
)

object AnycubicPrinterCatalog {
    private const val CDN = "https://fr.anycubic3d.com/cdn/shop/files/"

    val models: List<AnycubicPrinterModel> = listOf(
        // FDM — Kobra X / S1 / 4 / 3
        AnycubicPrinterModel("kobra_x", "Anycubic Kobra X", "fdm",
            "https://eu.anycubic3d.com/cdn/shop/files/KX_ef8170a3-5ee4-456d-b475-b8e9bc15363a.jpg?v=1788763162&width=900",
            R.drawable.printer_kobra_x),
        AnycubicPrinterModel("kobra_x_combo", "Anycubic Kobra X Combo", "fdm",
            CDN + "KobraXCombo.jpg?v=1796350267&width=640",
            R.drawable.printer_kobra_x_combo),
        AnycubicPrinterModel("kobra_s1", "Anycubic Kobra S1", "fdm",
            CDN + "kobra-s1_c5de4400-2730-45b6-8070-1f3ef4365839.jpg?v=1788427476&width=640",
            R.drawable.printer_kobra_s1),

        AnycubicPrinterModel("kobra_s1_combo", "Anycubic Kobra S1 Combo", "fdm",
            "https://store.anycubic.com/cdn/shop/files/S1CV2_ACE_2_Pro_3f3a6f16-b408-4518-af80-55d7a8997eba.jpg?v=1779332982&width=1500",
            R.drawable.printer_kobra_s1_combo),
        AnycubicPrinterModel("kobra_s1_ace_2_pro_combo", "Anycubic Kobra S1 ACE 2 Pro Combo", "fdm",
            "https://de.anycubic.com/cdn/shop/files/S1_ACE2Pro_8693245d-2241-4176-86a5-5cf4d8ed324f.jpg?v=1777446934&width=1500",
            R.drawable.printer_kobra_s1_ace_2_pro_combo),
        AnycubicPrinterModel("kobra_s1_max", "Anycubic Kobra S1 Max", "fdm",
            CDN + "S1Max.jpg?v=1796350249&width=640",
            R.drawable.printer_kobra_s1_max),
        AnycubicPrinterModel("kobra_s1_max_combo", "Anycubic Kobra S1 Max Combo", "fdm",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/files/5_785bdb01-df65-4a17-9393-5ea63a83b3c9.jpg?v=1773219239&width=640",
            R.drawable.printer_kobra_s1_max_combo),
        AnycubicPrinterModel("kobra_3_max_v2", "Anycubic Kobra 3 Max V2", "fdm",
            CDN + "K3MaxV2.jpg?v=1796350370&width=640",
            R.drawable.printer_kobra_3_max_v2),
        AnycubicPrinterModel("kobra_3_max_v2_combo", "Anycubic Kobra 3 Max V2 Combo", "fdm",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/files/Kobra_3_Max_V2_Combo_4_colors.jpg?v=1787835165&width=640",
            R.drawable.printer_kobra_3_max_v2_combo),
        AnycubicPrinterModel("kobra_4", "Anycubic Kobra 4", "fdm",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/files/K4_4KG_PETG.jpg?v=1778825779&width=640",
            R.drawable.printer_kobra_4),

        AnycubicPrinterModel("kobra_4_combo", "Anycubic Kobra 4 Combo", "fdm",
            "https://eu.anycubic.com/cdn/shop/files/K4C.jpg?v=1780457521",
            R.drawable.printer_kobra_4_combo),
        AnycubicPrinterModel("kobra_3", "Anycubic Kobra 3", "fdm",
            "https://cdn.shopify.com/s/files/1/0816/2551/4211/files/1_299ab3dd-da14-4bc5-9b7d-60bdcd630eac.png?v=1788415658&width=640",
            R.drawable.printer_kobra_3),

        AnycubicPrinterModel("kobra_3_combo", "Anycubic Kobra 3 Combo", "fdm",
            "https://store.anycubic.com/cdn/shop/files/K3C-Graybackground2.png?v=1746012088&width=1946",
            R.drawable.printer_kobra_3_combo),
        AnycubicPrinterModel("kobra_3_v2", "Anycubic Kobra 3 V2", "fdm", "", R.drawable.printer_kobra_3_v2_bare),
        AnycubicPrinterModel("kobra_3_v2_combo", "Anycubic Kobra 3 V2 Combo", "fdm",
            "https://store.anycubic.com/cdn/shop/files/Kobra3V2-8colors_f756a550-c33f-492f-bd34-2b9af6073535.jpg?v=1757078798&width=1500",
            R.drawable.printer_kobra_3_v2_combo),
        AnycubicPrinterModel("kobra_3_max", "Anycubic Kobra 3 Max", "fdm", "", R.drawable.printer_kobra_3_max_bare),
        AnycubicPrinterModel("kobra_3_max_combo", "Anycubic Kobra 3 Max Combo", "fdm",
            "https://de.anycubic.com/cdn/shop/files/Kobra3Max4colorswithpla.png?v=1766731825&width=1000",
            R.drawable.printer_kobra_3_max_combo),
        AnycubicPrinterModel("kobra_2_neo", "Anycubic Kobra 2 Neo", "fdm",
            CDN + "Kobra2Neo.png?v=1788415305&width=640",
            R.drawable.printer_kobra_2_neo),
        AnycubicPrinterModel("kobra_2_pro", "Anycubic Kobra 2 Pro", "fdm",
            CDN + "Kobra2Pro.png?v=1788415303&width=640",
            R.drawable.printer_kobra_2_pro),
        AnycubicPrinterModel("kobra_2", "Anycubic Kobra 2", "fdm",
            "https://store.anycubic.com/cdn/shop/files/Kobra2_7b374dfc-1c70-4ec0-ba4d-dc207cdb1842.png?v=1725243648&width=640",
            R.drawable.printer_kobra_2),
        AnycubicPrinterModel("kobra_2_plus", "Anycubic Kobra 2 Plus", "fdm",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/files/Kobra2Plus_1.jpg?v=1748419225&width=640",
            R.drawable.printer_kobra_2_plus),
        AnycubicPrinterModel("kobra_2_max", "Anycubic Kobra 2 Max", "fdm",
            "https://uk.anycubic.com/cdn/shop/files/Kobra2Max_6.jpg?v=1741159621&width=640",
            R.drawable.printer_kobra_2_max),
        AnycubicPrinterModel("kobra_go", "Anycubic Kobra Go", "fdm",
            "https://fr.anycubic.com/cdn/shop/files/Kobra2Neo_1_a5043bbe-d0a7-4b89-a461-bfd4e156f9d9.jpg?v=1701236480&width=640",
            R.drawable.printer_kobra_go),
        AnycubicPrinterModel("kobra_original", "Anycubic Kobra", "fdm",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/products/AnycubicKobra_3.jpg?v=1703484671&width=640",
            R.drawable.printer_kobra_original),
        AnycubicPrinterModel("kobra_neo", "Anycubic Kobra Neo", "fdm",
            "https://store.anycubic.com/cdn/shop/files/Kobra2Neo_1_5f0bab06-36dd-4fb1-ba8c-6369d990c606.jpg?v=1699869521&width=640",
            R.drawable.printer_kobra_neo),
        AnycubicPrinterModel("kobra_plus", "Anycubic Kobra Plus", "fdm",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/products/KobraPlus_1.jpg?v=1712649424&width=640",
            R.drawable.printer_kobra_plus),
        AnycubicPrinterModel("kobra_max", "Anycubic Kobra Max", "fdm",
            "https://store.anycubic.com/cdn/shop/products/KobraMax_1.jpg?v=1770002251&width=640",
            R.drawable.printer_kobra_max),
        AnycubicPrinterModel("vyper", "Anycubic Vyper", "fdm",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/files/Vyper.png?v=1712649635&width=640",
            R.drawable.printer_vyper),

        // FDM — anciennes générations (aucune substitution photographique)
        AnycubicPrinterModel("4max_pro", "Anycubic 4Max Pro", "fdm",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/products/4MAX_PRO_14.jpg?v=1558417974", R.drawable.printer_4max_pro),
        AnycubicPrinterModel("4max_pro_2", "Anycubic 4Max Pro 2.0", "fdm",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/products/4MaxPro2.0_5.jpg?v=1638072545", R.drawable.printer_4max_pro_2),
        legacy("4max_metal", "4Max Metal", "fdm"),
        legacy("4max", "4Max", "fdm"),
        AnycubicPrinterModel("chiron", "Anycubic Chiron", "fdm",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/products/Chiron_1_02b0c109-e795-47ce-9b7b-585e5c9c0bab.jpg?v=1770001967", R.drawable.printer_chiron),
        AnycubicPrinterModel("mega_x", "Anycubic Mega X", "fdm",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/products/02_a61d20a1-1be3-43c0-bcd4-f205bd6dfc2c.jpg?v=1654067392", R.drawable.printer_mega_x),
        AnycubicPrinterModel("mega_pro", "Anycubic Mega Pro", "fdm",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/products/MegaPro_4.jpg?v=1654067661", R.drawable.printer_mega_pro),
        AnycubicPrinterModel("mega_zero_2", "Anycubic Mega Zero 2.0", "fdm",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/products/MegaZero2_1.jpg?v=1638072764", R.drawable.printer_mega_zero_2),
        AnycubicPrinterModel("mega_zero", "Anycubic Mega Zero", "fdm",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/products/01_2c17504f-5954-4f7c-a230-060f528aa333.jpg?v=1581935544", R.drawable.printer_mega_zero),
        AnycubicPrinterModel("mega_se", "Anycubic Mega SE", "fdm",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/products/MegaSE_6.jpg?v=1635318223", R.drawable.printer_mega_se),
        AnycubicPrinterModel("i3_mega_s", "Anycubic i3 Mega S", "fdm",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/products/MegaS_4.jpg?v=1659687587", R.drawable.printer_i3_mega_s),
        AnycubicPrinterModel("i3_mega", "Anycubic i3 Mega", "fdm",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/products/Mega_8.jpg?v=1558405691", R.drawable.printer_i3_mega),
        AnycubicPrinterModel("predator", "Anycubic Predator", "fdm",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/products/Predator_1.jpg?v=1562731178", R.drawable.printer_predator),
        legacy("kossel", "Kossel", "fdm"),
        AnycubicPrinterModel("kossel_plus", "Anycubic Kossel Plus", "fdm",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/products/Kossel_Plus_1.jpg?v=1558420052", R.drawable.printer_kossel_plus),

        // Résine — Photon
        AnycubicPrinterModel("photon_p1", "Anycubic Photon P1", "resin",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/files/1_9a88ad99-f8b8-4260-a0f3-788309e3667a.jpg?v=1774332940&width=640",
            R.drawable.printer_photon_p1),
        AnycubicPrinterModel("photon_p1_max", "Anycubic Photon P1 Max", "resin",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/files/6391ace427ade714b70fb966024ae804_cfdff6be-e36d-4699-8bc1-d302ed580387.jpg?v=1783787372&width=640",
            R.drawable.printer_photon_p1_max),
        AnycubicPrinterModel("photon_mono_m7_pro", "Anycubic Photon Mono M7 Pro", "resin",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/files/PhotonMonoM7Pro_1.jpg?v=1772183925&width=640",
            R.drawable.printer_photon_mono_m7_pro),
        AnycubicPrinterModel("photon_mono_m7_max", "Anycubic Photon Mono M7 Max", "resin",
            CDN + "PhotonM7Max_4e1ad8a6-3c1f-48b4-acd4-f7df9ab4a870.jpg?v=1796367695&width=640",
            R.drawable.printer_photon_mono_m7_max),
        AnycubicPrinterModel("photon_mono_m7", "Anycubic Photon Mono M7", "resin",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/files/PhotonMonoM7_2.jpg?v=1772682343&width=640",
            R.drawable.printer_photon_mono_m7),
        AnycubicPrinterModel("photon_mono_4", "Anycubic Photon Mono 4", "resin",
            CDN + "PhotonMono4_7b54e678-d2bc-4129-8553-7b8608f9551d.jpg?v=1796367709&width=640",
            R.drawable.printer_photon_mono_4),
        AnycubicPrinterModel("photon_mono_4_ultra", "Anycubic Photon Mono 4 Ultra", "resin",
            CDN + "PhotonMono4ultra_391af61f-0437-4907-9951-ec80cdc62e93.jpg?v=1796367729&width=640",
            R.drawable.printer_photon_mono_4_ultra),
        AnycubicPrinterModel("photon_mono_x", "Anycubic Photon Mono X", "resin",
            "https://store.anycubic.com/cdn/shop/products/PhotonMonoX_1.jpg?v=1682043040&width=1000",
            R.drawable.printer_photon_mono_x),
        AnycubicPrinterModel("photon_mono_x2", "Anycubic Photon Mono X2", "resin",
            "https://fr.anycubic.com/cdn/shop/files/PhotonMonoX2.png?v=1723012593&width=640",
            R.drawable.printer_photon_mono_x2),
        AnycubicPrinterModel("photon_mono_2", "Anycubic Photon Mono 2", "resin",
            "https://eu.anycubic3d.com/cdn/shop/files/Mono2_fd88fc1b-921b-428b-9c10-75b1c1d16bd6.png?v=1788762668",
            R.drawable.printer_photon_mono_2),
        AnycubicPrinterModel("photon_mono_m5s", "Anycubic Photon Mono M5s", "resin",
            "https://uk.anycubic.com/cdn/shop/files/M5s_a717748d-3466-416c-830b-2db7e5a789ad.png?v=1725759030&width=640",
            R.drawable.printer_photon_mono_m5s),
        AnycubicPrinterModel("photon_mono_m5s_pro", "Anycubic Photon Mono M5s Pro", "resin",
            "https://uk.anycubic.com/cdn/shop/files/1_2d5a9820-2ff4-4a59-8aa3-5ae4f13df6b4.jpg?v=1725243532&width=640",
            R.drawable.printer_photon_mono_m5s_pro),
        AnycubicPrinterModel("photon_m3_plus", "Anycubic Photon M3 Plus", "resin",
            "https://us.anycubic3d.com/cdn/shop/files/AnycubicPhotonM3Plus_3.jpg?v=1778487987&width=640",
            R.drawable.printer_photon_m3_plus),
        AnycubicPrinterModel("photon_m3_max", "Anycubic Photon M3 Max", "resin",
            "https://d3mk240zzrnosz.cloudfront.net/assets/TL4640_anycubic-photon-m3-max-7k-resin-3d-printer_121661.jpg",
            R.drawable.printer_photon_m3_max),
        AnycubicPrinterModel("photon_mono_x_6ks", "Anycubic Photon Mono X 6Ks", "resin",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/files/PhotonMonoX6ks.png?v=1725266614&width=640",
            R.drawable.printer_photon_mono_x_6ks),
        AnycubicPrinterModel("photon_mono_4k", "Anycubic Photon Mono 4K", "resin",
            "https://fr.anycubic3d.com/cdn/shop/files/PhotonMono4K_1.jpg?v=1788405193",
            R.drawable.printer_photon_mono_4k),
        AnycubicPrinterModel("photon_m3_premium", "Anycubic Photon M3 Premium", "resin",
            "https://store.anycubic.com/cdn/shop/products/PhotonM3Premium_1.jpg?v=1682831424&width=640",
            R.drawable.printer_photon_m3_premium),
        AnycubicPrinterModel("photon_mono_m5", "Anycubic Photon Mono M5", "resin",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/files/PhotonM5_1.jpg?v=1770001480", R.drawable.printer_photon_mono_m5),
        legacy("photon_original", "Photon", "resin"),
        legacy("photon_s", "Photon S", "resin"),
        legacy("photon_zero", "Photon Zero", "resin"),
        legacy("photon_x", "Photon X", "resin"),
        legacy("photon_mono", "Photon Mono", "resin"),
        legacy("photon_mono_se", "Photon Mono SE", "resin"),
        legacy("photon_mono_sq", "Photon Mono SQ", "resin"),
        legacy("photon_ultra", "Photon Ultra", "resin"),
        AnycubicPrinterModel("photon_d2", "Anycubic Photon D2", "resin",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/products/7_c000494c-957f-44e8-912e-de91282f31ab.jpg?v=1735197027", R.drawable.printer_photon_d2),
        legacy("photon_mono_x_6k", "Photon Mono X 6K", "resin"),
        AnycubicPrinterModel("photon_m3", "Anycubic Photon M3", "resin",
            "https://cdn.shopify.com/s/files/1/0245/5519/2380/products/AnycubicPhotonM3_6.jpg?v=1682831214", R.drawable.printer_photon_m3)
    )

    private fun legacy(id: String, name: String, technology: String): AnycubicPrinterModel =
        AnycubicPrinterModel(id, "Anycubic $name", technology, "", fallbackDrawableRes(technology))

    fun fallbackDrawableRes(technology: String?): Int =
        if (technology.equals("resin", ignoreCase = true)) {
            R.drawable.ic_printer_fallback_resin
        } else {
            R.drawable.ic_printer_fallback_fdm
        }

    /** Bare-printer fallback when no external accessory is verified. Runtime
     * Combo presentation is derived separately; saved model/profile IDs never change. */
    fun standaloneDrawable(model: AnycubicPrinterModel?, technology: String?): Int {
        if (model == null) return fallbackDrawableRes(technology)
        val bareId = AceAccessoryDiscovery.standaloneModelId(model.id)
        return find(bareId)?.drawableRes ?: fallbackDrawableRes(technology)
    }

    fun find(id: String): AnycubicPrinterModel? =
        models.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) }

    /** Exact canonical model names, ids and explicit same-machine commercial aliases only.
     * A custom profile name or future/unknown model must be selected explicitly. */
    private fun modelKey(value: String): String =
        value.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "").removePrefix("anycubic")

    private val aliases: Map<String, String> = mapOf(
        "4maxpro2" to "4max_pro_2",
        "megazero2" to "mega_zero_2",
        "megas" to "i3_mega_s",
        "kobraoriginal" to "kobra_original",
        "kobras1ace2pro" to "kobra_s1_ace_2_pro_combo",
        // Explicit shorthand used by Anycubic for the Photon families.
        "monom7pro" to "photon_mono_m7_pro",
        "monom7max" to "photon_mono_m7_max",
        "monom7" to "photon_mono_m7",
        "monom5spro" to "photon_mono_m5s_pro",
        "monom5s" to "photon_mono_m5s",
        "monom5" to "photon_mono_m5",
        "mono4ultra" to "photon_mono_4_ultra",
        "mono4k" to "photon_mono_4k",
        "mono4" to "photon_mono_4",
        "monox6ks" to "photon_mono_x_6ks",
        "monox6k" to "photon_mono_x_6k",
        "monox2" to "photon_mono_x2",
        "monox" to "photon_mono_x",
        "mono2" to "photon_mono_2",
        "monose" to "photon_mono_se",
        "monosq" to "photon_mono_sq",
        "m3premium" to "photon_m3_premium",
        "m3plus" to "photon_m3_plus",
        "m3max" to "photon_m3_max",
        "m3" to "photon_m3",
        "photonmonox6klimitededition" to "photon_mono_x_6k",
        "photonp1withdualcolormaterialprintingplatform" to "photon_p1",
        "photonp1withdualcolorandmaterialprintingplatform" to "photon_p1"
    )

    fun infer(profileName: String): AnycubicPrinterModel? {
        val key = modelKey(profileName)
        if (key.isEmpty()) return null
        aliases[key]?.let { return find(it) }
        return models.firstOrNull {
            key == modelKey(it.id) || key == modelKey(it.name)
        }
    }
}
