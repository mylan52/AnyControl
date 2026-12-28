package fr.kobrax.remote

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class PrinterLanBatchTest {
    private val endpoint = PrinterLanBatch.Endpoint("http://192.168.10.1", "test-token")
    private val kx = PrinterLanBatch.Profile("Kobra X", endpoint, "Anycubic Kobra X", "kx", "sensor.kx_status", false, true)
    private val k4 = PrinterLanBatch.Profile("Kobra 4", endpoint, "Anycubic Kobra 4", "k4", "sensor.k4_status", false, true)
    private val devices = listOf(
        PrinterEntityDiscovery.Device("kx", kx.model, "Anycubic", "KX", identifiers = setOf("anycubic" to "serial-x"),
            configurationUrl = "http://192.168.10.8"),
        PrinterEntityDiscovery.Device("k4", k4.model, "Anycubic", "K4", identifiers = setOf("anycubic" to "serial-4"),
            configurationUrl = "http://192.168.10.9")
    )
    private val entities = listOf(
        PrinterEntityDiscovery.Entity(kx.statusId, kx.deviceId, translationKey = "status", platform = "anycubic"),
        PrinterEntityDiscovery.Entity(k4.statusId, k4.deviceId, translationKey = "status", platform = "anycubic")
    )
    private val registry = HomeAssistantRegistry.Snapshot(devices, entities)

    @Test fun startupBatchReadsSharedRegistryOnceAndChecksBothPrinters() {
        val reads = AtomicInteger()
        val ports = mutableListOf<String?>()
        val sensors = mutableListOf<String>()
        val states = mutableMapOf<PrinterLanBatch.Profile, PrinterLanBatch.Result>()
        PrinterLanBatch.scan(listOf(kx, k4), { true }, { reads.incrementAndGet(); registry },
            { ep, entity ->
                assertEquals(endpoint, ep)
                sensors.add(entity)
                if (entity == kx.statusId) "idle" else "printing"
            }, { address ->
                ports.add(address)
                if (address == "192.168.10.8") PrinterLanStatus.Reachability.REACHABLE else PrinterLanStatus.Reachability.UNREACHABLE
            }) { profile, result -> states[profile] = result }
        assertEquals(1, reads.get())
        assertEquals(listOf("192.168.10.8", "192.168.10.9"), ports)
        assertEquals(listOf(kx.statusId, k4.statusId), sensors)
        assertEquals("idle", states[kx]?.state)
        assertEquals("printing", states[k4]?.state)
        assertEquals(PrinterLanStatus.Reachability.UNREACHABLE, states[k4]?.direct)
    }

    @Test fun anotherEndpointFailureDoesNotBlockCorrectResult() {
        val other = k4.copy(endpoint = PrinterLanBatch.Endpoint("http://192.168.10.2", "other"))
        val states = ConcurrentHashMap<PrinterLanBatch.Profile, PrinterLanBatch.Result>()
        val reads = AtomicInteger()
        PrinterLanBatch.scan(listOf(kx, other), { true }, { ep ->
            reads.incrementAndGet()
            if (ep == endpoint) registry else throw java.io.IOException()
        }, { _, _ -> "idle" }, { PrinterLanStatus.Reachability.REACHABLE }) { profile, result -> states[profile] = result }
        assertEquals(2, reads.get())
        assertEquals(PrinterLanBatch.Kind.OBSERVED, states[kx]?.kind)
        assertEquals(PrinterLanBatch.Kind.HA_UNAVAILABLE, states[other]?.kind)
    }

    @Test fun invalidUnboundAndDuplicateProfilesNeverProbe() {
        val invalid = kx.copy(name = "Invalid", configured = false)
        val unbound = k4.copy(name = "Unbound", deviceId = "", statusId = "")
        val duplicate = kx.copy(name = "X duplicate", endpoint = endpoint.copy(token = "other-token"))
        val results = ConcurrentHashMap<PrinterLanBatch.Profile, PrinterLanBatch.Result>()
        PrinterLanBatch.scan(listOf(kx, invalid, unbound, duplicate), { true }, { registry },
            { _, _ -> error("Should not read a state") }, { error("Should not probe") }) { profile, value -> results[profile] = value }
        assertEquals(PrinterLanBatch.Kind.NOT_CONFIGURED, results[invalid]?.kind)
        assertEquals(PrinterLanBatch.Kind.NOT_ASSOCIATED, results[unbound]?.kind)
        assertEquals(PrinterLanBatch.Kind.UNCONFIRMED, results[kx]?.kind)
        assertEquals(PrinterLanBatch.Kind.UNCONFIRMED, results[duplicate]?.kind)
        assertEquals(PrinterLanBatch.IdentityIssue.DUPLICATE_PROFILE, results[duplicate]?.identityIssue)
        assertTrue(PrinterLanBatch.describe(results.getValue(duplicate), false).contains("plusieurs profils"))
    }

    @Test fun historicalKobraXOnlyResolvesExactSensorOwner() {
        val legacy = kx.copy(deviceId = "", legacy = true, statusId = "sensor.anycubic_kobra_x_status")
        val verified = registry.copy(entities = listOf(entities[0].copy(id = legacy.statusId), entities[1]))
        var result: PrinterLanBatch.Result? = null
        PrinterLanBatch.scan(listOf(legacy), { true }, { verified }, { _, id ->
            assertEquals(legacy.statusId, id); "idle"
        }, { address -> assertEquals("192.168.10.8", address); PrinterLanStatus.Reachability.REACHABLE }) { _, value -> result = value }
        assertEquals(PrinterLanBatch.Kind.OBSERVED, result?.kind)
        val wrong = legacy.copy(statusId = k4.statusId)
        PrinterLanBatch.scan(listOf(wrong), { true }, { registry }, { _, _ -> error("cross profile") },
            { error("cross profile") }) { _, value -> result = value }
        assertEquals(PrinterLanBatch.Kind.UNCONFIRMED, result?.kind)
    }

    @Test fun cancelledBatchDoesNotReadStatusOrPublishLateResult() {
        var current = true
        var results = 0
        PrinterLanBatch.scan(listOf(kx, k4), { current }, { registry },
            { _, _ -> error("cancelled before GET") }, { current = false; PrinterLanStatus.Reachability.REACHABLE }) { _, _ -> results++ }
        assertEquals(0, results)
    }

    @Test fun readStateUsesOnlyAuthenticatedGetAndRejectsWrongSensor() {
        MockWebServer().use { server ->
            val ep = PrinterLanBatch.Endpoint(server.url("/").toString().trimEnd('/'), "fake-token")
            server.enqueue(MockResponse().setBody("""{"entity_id":"sensor.kx_status","state":"idle","attributes":{}}"""))
            assertEquals("idle", PrinterLanBatch.readState(OkHttpClient(), ep, kx.statusId))
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/api/states/sensor.kx_status", request.path)
            assertEquals("Bearer fake-token", request.getHeader("Authorization"))
            server.enqueue(MockResponse().setBody("""{"entity_id":"sensor.k4_status","state":"printing","attributes":{}}"""))
            assertNull(PrinterLanBatch.readState(OkHttpClient(), ep, kx.statusId))
            assertNull(PrinterLanBatch.readState(OkHttpClient(), ep, "../services/button/press"))
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun startupGateKeepsResultsAcrossRebuildAndRefreshesManually() {
        val gate = PrinterLanRefresh()
        val ticket = gate.begin(listOf(kx, k4))!!
        assertTrue(gate.checking(kx))
        assertTrue(gate.checking(k4))
        assertNull(gate.begin(listOf(kx, k4)))
        val result = PrinterLanBatch.Result(PrinterLanBatch.Kind.OBSERVED, state = "idle")
        assertTrue(gate.accept(ticket, kx, result))
        assertEquals(result, gate.result(kx))
        assertTrue(gate.checking(k4))
        assertTrue(gate.finish(ticket))
        assertNull(gate.begin(listOf(kx, k4)))
        assertEquals(result, gate.result(kx))
        val forced = gate.begin(listOf(kx, k4), force = true)!!
        assertNull(gate.result(kx))
        assertFalse(gate.accept(ticket, k4, result))
        assertTrue(gate.accept(forced, k4, result))
    }

    @Test fun onlyUnavailableHaResultsAreRetriedOnResume() {
        val gate = PrinterLanRefresh()
        val ticket = gate.begin(listOf(kx, k4))!!
        gate.accept(ticket, kx, PrinterLanBatch.Result(PrinterLanBatch.Kind.OBSERVED, state = "idle"))
        gate.accept(ticket, k4, PrinterLanBatch.Result(PrinterLanBatch.Kind.HA_UNAVAILABLE))
        assertFalse(gate.needsRetry())
        gate.finish(ticket)
        assertTrue(gate.needsRetry())
        val retry = gate.begin(listOf(kx, k4), force = gate.needsRetry())!!
        gate.accept(retry, k4, PrinterLanBatch.Result(PrinterLanBatch.Kind.NOT_ASSOCIATED))
        gate.finish(retry)
        assertFalse(gate.needsRetry())
    }

    @Test fun editedOrDeletedProfileAndOfflineRejectOldCallbacks() {
        val gate = PrinterLanRefresh()
        val first = gate.begin(listOf(kx, k4))!!
        val changed = k4.copy(endpoint = endpoint.copy(token = "new-token"))
        val second = gate.begin(listOf(changed))!!
        val value = PrinterLanBatch.Result(PrinterLanBatch.Kind.OBSERVED, state = "idle")
        assertFalse(gate.accept(first, kx, value))
        assertFalse(gate.accept(second, k4, value))
        assertTrue(gate.accept(second, changed, value))
        gate.reset()
        assertFalse(gate.accept(second, changed, value))
        assertNull(gate.result(changed))
        assertNotNull(gate.begin(listOf(changed)))
    }
}
