package fr.kobrax.remote

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PrinterLanStatusTest {
    private val k4 = PrinterEntityDiscovery.Device("k4", "Anycubic Kobra 4", "Anycubic", "K4",
        identifiers = setOf("anycubic" to "serial-4"), configurationUrl = "http://192.168.10.8")
    private val kx = PrinterEntityDiscovery.Device("kx", "Anycubic Kobra X", "Anycubic", "KX",
        identifiers = setOf("anycubic" to "serial-x"), configurationUrl = "http://192.168.10.9")
    private val k4Status = PrinterEntityDiscovery.Entity("sensor.k4_status", "k4", translationKey = "status", platform = "anycubic")
    private val kxStatus = PrinterEntityDiscovery.Entity("sensor.kx_status", "kx", translationKey = "status", platform = "anycubic")
    private fun snapshot(devices: List<PrinterEntityDiscovery.Device> = listOf(k4, kx),
                         entities: List<PrinterEntityDiscovery.Entity> = listOf(k4Status, kxStatus)) =
        HomeAssistantRegistry.Snapshot(devices, entities)

    @Test fun resolvesEachPrinterWithoutCrossProfileFallback() {
        assertEquals(PrinterLanStatus.Target("192.168.10.8", k4Status.id),
            PrinterLanStatus.resolve(snapshot(), "k4", "Anycubic Kobra 4 Combo", k4Status.id))
        assertEquals(PrinterLanStatus.Target("192.168.10.9", kxStatus.id),
            PrinterLanStatus.resolve(snapshot(), "kx", "Kobra X", kxStatus.id))
        assertNull(PrinterLanStatus.resolve(snapshot(), "k4", "Kobra 4", kxStatus.id))
        assertNull(PrinterLanStatus.resolve(snapshot(), "k4", "Kobra X", k4Status.id))
    }

    @Test fun rejectsUnverifiedForeignOrChildDevice() {
        assertNull(PrinterLanStatus.resolve(snapshot(listOf(k4.copy(viaDeviceId = "kx"))), "k4", "Kobra 4", k4Status.id))
        assertNull(PrinterLanStatus.resolve(snapshot(listOf(k4.copy(identifiers = setOf("router" to "serial-4")))), "k4", "Kobra 4", k4Status.id))
        assertNull(PrinterLanStatus.resolve(snapshot(listOf(k4.copy(disabled = true))), "k4", "Kobra 4", k4Status.id))
        assertNull(PrinterLanStatus.resolve(snapshot(entities = listOf(k4Status.copy(platform = "template"))), "k4", "Kobra 4", k4Status.id))
        assertNull(PrinterLanStatus.resolve(snapshot(entities = listOf(k4Status.copy(disabled = true))), "k4", "Kobra 4", k4Status.id))
    }

    @Test fun duplicateAddressDoesNotProbeEitherDevice() {
        val registry = snapshot(devices = listOf(k4, kx.copy(configurationUrl = k4.configurationUrl)))
        assertNull(PrinterLanStatus.resolve(registry, "k4", "Kobra 4", k4Status.id)?.address)
        assertNull(PrinterLanStatus.resolve(registry, "kx", "Kobra X", kxStatus.id)?.address)
    }

    @Test fun duplicatedNativeHardwareIdentityIsNotConfirmed() {
        val registry = snapshot(devices = listOf(k4, kx.copy(identifiers = k4.identifiers)))
        assertNull(PrinterLanStatus.resolve(registry, "k4", "Anycubic Kobra 4", k4Status.id))
        assertNull(PrinterLanStatus.resolve(registry, "kx", "Anycubic Kobra X", kxStatus.id))
        val blank = snapshot(devices = listOf(k4.copy(identifiers=setOf("anycubic" to "")), kx))
        assertNull(PrinterLanStatus.resolve(blank, "k4", "Anycubic Kobra 4", k4Status.id))
    }

    @Test fun onlyPrivateLiteralAddressesAccepted() {
        for (valid in listOf("10.0.0.10", "172.16.0.1", "192.168.10.8")) {
            assertEquals(valid, PrinterLanStatus.privateAddress("http://$valid"))
        }
        for (invalid in listOf("http://8.8.8.8", "http://127.0.0.1", "http://169.254.169.254",
            "http://172.32.0.1", "http://192.168.10.255", "http://printer.local", "http://user@192.168.10.8",
            "http://192.168.10.8/info", "http://192.168.10.8?token=x", "http://192.168.10.08", "file:///test"))
            assertNull(invalid, PrinterLanStatus.privateAddress(invalid))
    }

    @Test fun probeUsesOneFixedPortAndDoesNotCallInvalidAddress() {
        var calls = 0
        val connect: (ByteArray, Int) -> Boolean = { bytes, port ->
            calls++
            assertArrayEquals(byteArrayOf(192.toByte(), 168.toByte(), 10, 8), bytes)
            assertEquals(18910, port)
            true
        }
        assertEquals(PrinterLanStatus.Reachability.UNKNOWN, PrinterLanStatus.probe("8.8.8.8", connect))
        assertEquals(PrinterLanStatus.Reachability.UNKNOWN, PrinterLanStatus.probe(null, connect))
        assertEquals(0, calls)
        assertEquals(PrinterLanStatus.Reachability.REACHABLE, PrinterLanStatus.probe("192.168.10.8", connect))
        assertEquals(1, calls)
        assertEquals(PrinterLanStatus.Reachability.UNREACHABLE, PrinterLanStatus.probe("192.168.10.8") { _, _ -> throw java.net.SocketTimeoutException() })
    }

    @Test fun restoredUnknownAndWrongEntityAreNotLiveState() {
        val json = JSONObject().put("entity_id", k4Status.id).put("state", "idle").put("attributes", JSONObject())
        assertEquals("idle", PrinterLanStatus.reportedState(json, k4Status.id))
        assertNull(PrinterLanStatus.reportedState(json, kxStatus.id))
        json.put("attributes", JSONObject().put("restored", true))
        assertNull(PrinterLanStatus.reportedState(json, k4Status.id))
        json.put("attributes", JSONObject()).put("state", "unavailable")
        assertNull(PrinterLanStatus.reportedState(json, k4Status.id))
    }

    @Test fun distinguishesDirectTransportAndHaState() {
        val text = PrinterLanStatus.describe("192.168.10.8", PrinterLanStatus.Reachability.UNREACHABLE, "idle", false)
        assertTrue(text.contains("port inaccessible depuis ce téléphone"))
        assertTrue(text.contains("Au repos"))
        assertTrue(text.contains("Identité : confirmée via Home Assistant"))
        val direct = PrinterLanStatus.describe("192.168.10.8", PrinterLanStatus.Reachability.REACHABLE, null, false)
        assertTrue(direct.contains("LAN direct : port réseau accessible"))
        assertFalse(direct.contains("Identité : confirmée"))
        assertTrue(direct.contains("état indisponible"))
    }
}
