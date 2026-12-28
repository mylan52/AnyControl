package fr.kobrax.remote

import org.junit.Assert.*
import org.junit.Test
import fr.kobrax.remote.AceAccessoryDiscovery as Ace
import fr.kobrax.remote.PrinterEntityDiscovery.Device
import fr.kobrax.remote.PrinterEntityDiscovery.Entity

class PrinterComboPresentationTest {
    private val catalog = AnycubicPrinterCatalog
    private fun unit(id: String, kind: Ace.Kind) = Ace.UnitInfo(id, kind, listOf("sensor.$id"))
    private fun verified(vararg units: Ace.UnitInfo) = Ace.Result(Ace.Status.VERIFIED, units.toList())
    private fun appearance(model: String, result: Ace.Result?) =
        PrinterComboPresentation.resolve(catalog.find(model), "fdm", result)

    @Test fun kobra4SwitchesImmediatelyBetweenBareAndExactAce2Combo() {
        val plain = appearance("kobra_4", null)
        assertFalse(plain.combo)
        assertEquals(R.drawable.printer_kobra_4, plain.printerDrawable)
        val connected = appearance("kobra_4", verified(unit("actual", Ace.Kind.ACE_2_PRO)))
        assertTrue(connected.combo)
        assertEquals("Anycubic Kobra 4 Combo", connected.modelName)
        assertEquals(R.drawable.printer_kobra_4_combo, connected.printerDrawable)
        assertTrue(connected.composition.isEmpty())
        assertEquals(plain, appearance("kobra_4_combo", Ace.Result(Ace.Status.UNAVAILABLE)))
        assertEquals(plain, appearance("kobra_4_combo", Ace.Result(Ace.Status.NO_ACCESSORY)))
    }

    @Test fun integratedUnitAloneIsNotAComboButExternalAceIs() {
        val builtIn = unit("native", Ace.Kind.BUILT_IN)
        assertFalse(appearance("kobra_x_combo", verified(builtIn)).combo)
        assertEquals(R.drawable.printer_kobra_x, appearance("kobra_x_combo", verified(builtIn)).printerDrawable)
        val extended = appearance("kobra_x", verified(builtIn,unit("attached", Ace.Kind.ACE_2_PRO)))
        assertTrue(extended.combo)
        assertEquals(R.drawable.printer_kobra_x_combo, extended.printerDrawable)
    }

    @Test fun exactGenerationAndModelPhotos() {
        val pairs = mapOf(
            "kobra_3" to (Ace.Kind.ACE_PRO to R.drawable.printer_kobra_3_combo),
            "kobra_3_v2" to (Ace.Kind.ACE_PRO to R.drawable.printer_kobra_3_v2_combo),
            "kobra_3_max" to (Ace.Kind.ACE_PRO to R.drawable.printer_kobra_3_max_combo),
            "kobra_3_max_v2" to (Ace.Kind.ACE_2_PRO to R.drawable.printer_kobra_3_max_v2_combo),
            "kobra_s1" to (Ace.Kind.ACE_2_PRO to R.drawable.printer_kobra_s1_ace_2_pro_combo)
        )
        for ((model,pair) in pairs) {
            val a=appearance(model,verified(unit("one",pair.first)))
            assertTrue(model,a.combo)
            assertEquals(model,pair.second,a.printerDrawable)
            assertTrue(model,a.composition.isEmpty())
        }
        assertEquals("Anycubic Kobra S1 ACE 2 Pro Combo",
            appearance("kobra_s1_combo",verified(unit("one",Ace.Kind.ACE_2_PRO))).modelName)
    }

    @Test fun wrongGenerationAndUncataloguedPairInsteadUseExactAccessoryComposition() {
        val wrong = appearance("kobra_4", verified(unit("pro", Ace.Kind.ACE_PRO)))
        assertTrue(wrong.combo)
        assertEquals(R.drawable.printer_kobra_4, wrong.printerDrawable)
        assertEquals(listOf(PrinterComboPresentation.Accessory(Ace.Kind.ACE_PRO,1,R.drawable.accessory_ace_pro)),wrong.composition)
        val s1 = appearance("kobra_s1_max", verified(unit("two", Ace.Kind.ACE_2_PRO)))
        assertTrue(s1.combo)
        assertEquals(R.drawable.printer_kobra_s1_max,s1.printerDrawable)
        assertEquals(R.drawable.accessory_ace_2_pro,s1.composition.single().drawable)
    }

    @Test fun multipleBoxesAndUnknownHaveHonestVisualCounts() {
        val a = appearance("kobra_4", verified(unit("a",Ace.Kind.ACE_2_PRO),unit("b",Ace.Kind.ACE_2_PRO),
            unit("c",Ace.Kind.ACE_PRO),unit("d",Ace.Kind.UNKNOWN),unit("b",Ace.Kind.ACE_2_PRO)))
        assertTrue(a.combo)
        assertEquals(R.drawable.printer_kobra_4,a.printerDrawable)
        assertEquals(mapOf(Ace.Kind.ACE_2_PRO to 2,Ace.Kind.ACE_PRO to 1,Ace.Kind.UNKNOWN to 1),
            a.composition.associate { it.kind to it.count })
        assertNull(a.composition.single { it.kind==Ace.Kind.UNKNOWN }.drawable)
    }

    @Test fun ambiguousUnavailableAndOfflineResultsCannotShowFalseCombo() {
        for (status in listOf(Ace.Status.AMBIGUOUS,Ace.Status.UNAVAILABLE,Ace.Status.UNVERIFIED,Ace.Status.NO_ACCESSORY)) {
            val a = appearance("kobra_4_combo",Ace.Result(status,listOf(unit("stale",Ace.Kind.ACE_2_PRO))))
            assertFalse(a.combo);assertEquals(R.drawable.printer_kobra_4,a.printerDrawable)
        }
        val resin = PrinterComboPresentation.resolve(catalog.find("photon_mono_m7"),"resin",
            verified(unit("incorrect",Ace.Kind.ACE_2_PRO)))
        assertFalse(resin.combo)
    }

    @Test fun scanWithTwoSameModelPrintersNeverTransfersComboToOtherTile() {
        val p1 = Device("p1","Anycubic Kobra 4","Anycubic","Printer 1",identifiers=setOf("anycubic" to "S1"))
        val p2 = Device("p2","Anycubic Kobra 4","Anycubic","Printer 2",identifiers=setOf("anycubic" to "S2"))
        val child = Device("ace","ACE 2","Anycubic","Renamed",viaDeviceId=p2.id,identifiers=setOf("anycubic" to "S2_ace0"))
        val e = Entity("sensor.renamed_slot",child.id,translationKey="ace_slot",platform="anycubic")
        val reg = HomeAssistantRegistry.Snapshot(listOf(p1,p2,child),listOf(e))
        val one = Ace.detect(Ace.Target(p1.model,p1.id),reg) { "PETG" }
        val two = Ace.detect(Ace.Target(p2.model,p2.id),reg) { "PETG" }
        assertFalse(appearance("kobra_4",one).combo)
        assertTrue(appearance("kobra_4",two).combo)
        val lost = Ace.detect(Ace.Target(p2.model,p2.id),reg) { "unavailable" }
        assertFalse(appearance("kobra_4",lost).combo)
        assertEquals("kobra_4",catalog.find("kobra_4")?.id)
    }
}
