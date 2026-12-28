package fr.kobrax.remote

import org.json.JSONObject
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.Locale

/** Independent reachability of a verified registry address, not printer authentication.
 * The only direct network operation is connect/close on a fixed TCP port; no payload. */
internal object PrinterLanStatus {
    const val PORT = 18910
    enum class Reachability { REACHABLE, UNREACHABLE, UNKNOWN }
    data class Target(val address: String?, val statusEntity: String)

    private fun octets(address: String): List<Int>? {
        val parts = address.split('.')
        if (parts.size != 4 || parts.any { !it.matches(Regex("0|[1-9][0-9]{0,2}")) }) return null
        val numbers = parts.map { it.toInt() }
        if (numbers.any { it !in 0..255 } || numbers.last() in setOf(0, 255)) return null
        if (!(numbers[0] == 10 || (numbers[0] == 172 && numbers[1] in 16..31) ||
                    (numbers[0] == 192 && numbers[1] == 168))) return null
        return numbers
    }

    fun privateAddress(configurationUrl: String): String? {
        val url = runCatching { URI(configurationUrl) }.getOrNull() ?: return null
        if (url.scheme !in setOf("http", "https") || url.rawUserInfo != null ||
            url.rawQuery != null || url.rawFragment != null || url.rawPath !in setOf("", "/")) return null
        val host = url.host ?: return null
        return host.takeIf { octets(it) != null }
    }

    fun resolve(registry: HomeAssistantRegistry.Snapshot, deviceId: String, model: String, statusId: String): Target? {
        if (deviceId.isBlank() || statusId.isBlank()) return null
        val device = registry.devices.singleOrNull { it.id == deviceId } ?: return null
        val identity = device.identifiers.filter { it.first == "anycubic" && it.second.isNotBlank() }.toSet()
        if (device.disabled || device.viaDeviceId.isNotBlank() || !device.manufacturer.equals("Anycubic", true) ||
            identity.isEmpty() || !PrinterEntityDiscovery.samePrinterModel(device.model, model)) return null
        // A duplicated native hardware identity is ambiguous, even if the registry exposes two device IDs.
        if (registry.devices.any { other -> other.id != deviceId && !other.disabled &&
                    other.viaDeviceId.isBlank() && other.identifiers.any { it in identity } }) return null
        val entity = registry.entities.singleOrNull { it.id == statusId } ?: return null
        if (entity.disabled || entity.deviceId != deviceId || entity.platform != "anycubic" ||
            PrinterEntityDiscovery.match(deviceId, registry.entities).entities["status"] != statusId) return null
        val address = privateAddress(device.configurationUrl)
        // Do not probe a shared/ambiguous address belonging to another primary Anycubic device.
        val unique = address?.takeUnless { ip -> registry.devices.any {
            it.id != deviceId && !it.disabled && it.viaDeviceId.isBlank() &&
                it.identifiers.any { id -> id.first == "anycubic" } && privateAddress(it.configurationUrl) == ip
        } }
        return Target(unique, statusId)
    }

    fun probe(address: String?, connect: (ByteArray, Int) -> Boolean = { bytes, port ->
        Socket().use { socket ->
            socket.connect(InetSocketAddress(InetAddress.getByAddress(bytes), port), 1800)
            true
        }
    }): Reachability {
        val ip = address?.let(::octets) ?: return Reachability.UNKNOWN
        return if (runCatching { connect(ip.map { it.toByte() }.toByteArray(), PORT) }.getOrDefault(false))
            Reachability.REACHABLE else Reachability.UNREACHABLE
    }

    fun reportedState(json: JSONObject, expectedEntity: String): String? {
        if (json.optString("entity_id") != expectedEntity ||
            json.optJSONObject("attributes")?.optBoolean("restored", false) == true) return null
        val state = json.optString("state").trim()
        return state.takeIf { it.lowercase(Locale.ROOT) !in setOf("", "unknown", "unavailable", "offline", "disconnected", "none", "null", "—") }
    }

    fun describe(address: String?, direct: Reachability, state: String?, english: Boolean): String {
        val lines = mutableListOf<String>()
        if (address != null) lines.add(if (english) "Local address: $address" else "Adresse locale : $address")
        lines.add(when (direct) {
            Reachability.REACHABLE -> if (english) "Direct LAN: network port reachable" else "LAN direct : port réseau accessible"
            Reachability.UNREACHABLE -> if (english) "Direct LAN: port unreachable from this phone" else "LAN direct : port inaccessible depuis ce téléphone"
            Reachability.UNKNOWN -> if (english) "Direct LAN: no confirmed private address" else "LAN direct : aucune adresse privée confirmée"
        })
        lines.add(if (state == null) {
            if (english) "Identity: device linked via Home Assistant; live state unavailable" else "Identité : appareil associé via Home Assistant ; état indisponible"
        } else {
            val label = PrinterDashboardPresentation.stateLabel(state, english)
            if (english) "Identity: verified via Home Assistant (device and state) · $label" else "Identité : confirmée via Home Assistant (appareil et état) · $label"
        })
        return lines.joinToString("\n")
    }
}
