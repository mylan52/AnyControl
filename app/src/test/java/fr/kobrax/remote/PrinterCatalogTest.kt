package fr.kobrax.remote

import org.junit.Assert.*
import org.junit.Test

class PrinterCatalogTest {
    @Test fun allModelsRoundTripByIdAndOfficialName() {
        val models = AnycubicPrinterCatalog.models
        assertTrue(models.size >= 72)
        assertEquals(models.size, models.map { it.id }.toSet().size)
        for (model in models) {
            assertEquals(model, AnycubicPrinterCatalog.find(model.id))
            assertEquals(model, AnycubicPrinterCatalog.infer(model.id))
            assertEquals(model, AnycubicPrinterCatalog.infer(model.name))
            assertTrue(model.drawableRes != 0)
        }
    }

    @Test fun similarMachinesAreNotSubstituted() {
        val names = mapOf(
            "Anycubic Kobra 3 Max" to "kobra_3_max",
            "Anycubic Kobra 3 Max V2" to "kobra_3_max_v2",
            "Kobra 3 MAX Combo" to "kobra_3_max_combo",
            "Kobra 3 V2" to "kobra_3_v2",
            "Kobra 3 V2 Combo" to "kobra_3_v2_combo",
            "Photon Mono X 6K" to "photon_mono_x_6k",
            "Photon Mono X 6Ks" to "photon_mono_x_6ks",
            "Photon Mono X" to "photon_mono_x",
            "Photon X" to "photon_x",
            "Photon Mono M5" to "photon_mono_m5",
            "Photon Mono M5s" to "photon_mono_m5s",
            "Photon M3" to "photon_m3",
            "Anycubic 4Max Pro 2.0" to "4max_pro_2",
            "Anycubic 4Max Pro" to "4max_pro",
            "Anycubic i3 Mega S" to "i3_mega_s",
            "Anycubic i3 Mega" to "i3_mega",
            "Anycubic Chiron" to "chiron",
            "Mega Zero 2.0" to "mega_zero_2",
            "Mega Zero" to "mega_zero",
            "Kossel Plus" to "kossel_plus",
            "Kossel" to "kossel"
        )
        for ((name, id) in names) assertEquals(name, id, AnycubicPrinterCatalog.infer(name)?.id)
    }

    @Test fun aliasesAndUnknownsAreSafe() {
        assertEquals("kobra_s1_ace_2_pro_combo", AnycubicPrinterCatalog.infer("Anycubic Kobra S1 ACE 2 Pro")?.id)
        assertEquals("photon_mono_x_6k", AnycubicPrinterCatalog.infer("Photon Mono X 6K (Limited Edition)")?.id)
        assertEquals("photon_p1", AnycubicPrinterCatalog.infer("Photon P1 with Dual-Color/-Material Printing Platform")?.id)
        assertEquals("i3_mega_s", AnycubicPrinterCatalog.infer("Mega S")?.id)
        for (name in listOf("Anycubic Kobra 5", "Kobra 3 Max V3", "Photon Mono Z", "Kobra X atelier", "Unknown", "")) {
            assertNull(name, AnycubicPrinterCatalog.infer(name))
        }
    }

    @Test fun comboTileUsesExactStandaloneImage() {
        val catalog = AnycubicPrinterCatalog
        for (id in listOf("kobra_3_max", "kobra_3_max_v2", "kobra_3_v2", "kobra_3", "kobra_x", "kobra_4", "kobra_s1", "kobra_s1_max")) {
            assertEquals(id, catalog.find(id)?.drawableRes,
                catalog.standaloneDrawable(catalog.find(id + "_combo"), "fdm"))
        }
        assertEquals(catalog.find("kobra_s1")?.drawableRes,
            catalog.standaloneDrawable(catalog.find("kobra_s1_ace_2_pro_combo"), "fdm"))
        assertEquals(R.drawable.ic_printer_fallback_resin, catalog.standaloneDrawable(null, "resin"))
    }
}
