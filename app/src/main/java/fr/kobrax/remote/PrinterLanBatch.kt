package fr.kobrax.remote

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.Executors

/** Read-only LAN diagnostics for every configured profile, regardless of UI selection.
 * Each HA endpoint+credential is read once per batch. No LAN credentials or commands. */
internal object PrinterLanBatch {
    data class Endpoint(val base: String, val token: String) {
        override fun toString() = "Endpoint(redacted)"
    }

    data class Profile(val name: String, val endpoint: Endpoint, val model: String, val deviceId: String,
                       val statusId: String, val legacy: Boolean, val configured: Boolean) {
        override fun toString() = "Profile(redacted)"
    }

    enum class Kind { NOT_CONFIGURED, NOT_ASSOCIATED, HA_UNAVAILABLE, UNCONFIRMED, OBSERVED }
    enum class IdentityIssue { DUPLICATE_PROFILE, MISSING_IDENTITY, REGISTRY_MISMATCH }
    data class Result(val kind: Kind, val address: String? = null,
                      val direct: PrinterLanStatus.Reachability = PrinterLanStatus.Reachability.UNKNOWN,
                      val state: String? = null, val identityIssue: IdentityIssue? = null)

    private fun resolveDevice(profile: Profile, registry: HomeAssistantRegistry.Snapshot): String? {
        if (profile.deviceId.isNotBlank()) return profile.deviceId
        if (!profile.legacy || profile.statusId != "sensor.anycubic_kobra_x_status") return null
        return registry.entities.singleOrNull { it.id == profile.statusId && !it.disabled && it.platform == "anycubic" }
            ?.deviceId?.takeIf { it.isNotBlank() }
    }

    fun scan(profiles: List<Profile>, current: () -> Boolean,
             readRegistry: (Endpoint) -> HomeAssistantRegistry.Snapshot?,
             readState: (Endpoint, String) -> String?,
             probe: (String?) -> PrinterLanStatus.Reachability,
             result: (Profile, Result) -> Unit) {
        fun publish(profile: Profile, observation: Result) {
            if (current()) result(profile, observation)
        }
        val candidates = profiles.filter {
            when {
                !it.configured || it.endpoint.base.isBlank() || it.endpoint.token.isBlank() -> {
                    publish(it, Result(Kind.NOT_CONFIGURED)); false
                }
                (it.deviceId.isBlank() && !it.legacy) || it.statusId.isBlank() -> {
                    publish(it, Result(Kind.NOT_ASSOCIATED)); false
                }
                else -> true
            }
        }
        val groups = candidates.groupBy { it.endpoint }
        if (groups.isEmpty() || !current()) return
        val workers = Executors.newFixedThreadPool(minOf(3, groups.size))
        try {
            val jobs = groups.map { (endpoint, group) ->
                workers.submit {
                    if (!current()) return@submit
                    val registry = try { readRegistry(endpoint) } catch (_: Exception) { null }
                    if (!current()) return@submit
                    for (profile in group) {
                        if (!current()) break
                        if (registry == null) {
                            publish(profile, Result(Kind.HA_UNAVAILABLE)); continue
                        }
                        val deviceId = resolveDevice(profile, registry)
                        // A second saved profile may claim the same device even with another HA token.
                        val collision = deviceId != null && profiles.any {
                            it != profile && it.endpoint.base == profile.endpoint.base &&
                                (resolveDevice(it, registry) == deviceId || it.statusId.isNotBlank() && it.statusId == profile.statusId)
                        }
                        val target = if (deviceId == null || collision) null
                            else PrinterLanStatus.resolve(registry, deviceId, profile.model, profile.statusId)
                        if (target == null) {
                            val issue = when {
                                collision -> IdentityIssue.DUPLICATE_PROFILE
                                deviceId == null -> IdentityIssue.MISSING_IDENTITY
                                else -> IdentityIssue.REGISTRY_MISMATCH
                            }
                            publish(profile, Result(Kind.UNCONFIRMED, identityIssue = issue)); continue
                        }
                        if (!current()) break
                        val direct = try { probe(target.address) } catch (_: Exception) { PrinterLanStatus.Reachability.UNKNOWN }
                        if (!current()) break
                        val state = try { readState(endpoint, target.statusEntity) } catch (_: Exception) { null }
                        publish(profile, Result(Kind.OBSERVED, target.address, direct, state))
                    }
                }
            }
            jobs.forEach { it.get() }
        } finally { workers.shutdownNow() }
    }

    fun readState(client: OkHttpClient, endpoint: Endpoint, entity: String): String? {
        if (!entity.matches(Regex("^sensor\\.[a-z0-9_]+$"))) return null
        val request = Request.Builder().url(endpoint.base + "/api/states/" + entity)
            .header("Authorization", "Bearer " + endpoint.token)
            .header("Accept", "application/json").get().build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) null else PrinterLanStatus.reportedState(JSONObject(response.body?.string().orEmpty()), entity)
        }
    }

    fun describe(result: Result, english: Boolean): String = when (result.kind) {
        Kind.NOT_CONFIGURED -> if (english) "Home Assistant configuration missing." else "Configuration Home Assistant manquante."
        Kind.NOT_ASSOCIATED -> if (english) "Link the printer with automatic entity detection." else "Associe l’imprimante avec la détection automatique des entités."
        Kind.HA_UNAVAILABLE -> if (english) "Home Assistant unreachable or registry unavailable." else "Home Assistant inaccessible ou registre indisponible."
        Kind.UNCONFIRMED -> when (result.identityIssue) {
            IdentityIssue.DUPLICATE_PROFILE -> if (english) "Identity ambiguous: multiple profiles point to the same device. Edit their associations." else "Identité ambiguë : plusieurs profils pointent vers le même appareil. Corrige leurs associations."
            IdentityIssue.MISSING_IDENTITY -> if (english) "Identity not found in Home Assistant. Detect the printer entities again." else "Identité introuvable dans Home Assistant. Relance la détection des entités."
            else -> if (english) "Identity cannot be verified in the Home Assistant registry. Detect the printer entities again." else "Identité non vérifiable dans le registre Home Assistant. Relance la détection des entités."
        }
        Kind.OBSERVED -> PrinterLanStatus.describe(result.address, result.direct, result.state, english)
    }
}

/** Activity-local, nonsensitive results. Same profile list never reruns just because a tile
 * was selected or UI rebuilt. New configuration, manual refresh and offline reset invalidate
 * older tickets; a late worker cannot overwrite the new results. */
internal class PrinterLanRefresh {
    data class Ticket(val generation: Long, val profiles: List<PrinterLanBatch.Profile>)
    private var generation = 0L
    private var profiles: List<PrinterLanBatch.Profile>? = null
    private var running = false
    private val values = mutableMapOf<PrinterLanBatch.Profile, PrinterLanBatch.Result>()

    @Synchronized fun begin(targets: List<PrinterLanBatch.Profile>, force: Boolean = false): Ticket? {
        if (profiles == targets && (running || !force)) return null
        generation++
        profiles = targets.toList()
        values.clear()
        running = targets.isNotEmpty()
        return if (running) Ticket(generation, targets.toList()) else null
    }

    @Synchronized fun current(ticket: Ticket) = running && ticket.generation == generation

    @Synchronized fun accept(ticket: Ticket, profile: PrinterLanBatch.Profile, value: PrinterLanBatch.Result): Boolean {
        if (!current(ticket) || profile !in ticket.profiles) return false
        values[profile] = value
        return true
    }

    @Synchronized fun finish(ticket: Ticket): Boolean {
        if (!current(ticket)) return false
        running = false
        return true
    }

    @Synchronized fun needsRetry(): Boolean =
        !running && values.values.any { it.kind == PrinterLanBatch.Kind.HA_UNAVAILABLE }

    @Synchronized fun result(profile: PrinterLanBatch.Profile): PrinterLanBatch.Result? = values[profile]
    @Synchronized fun checking(profile: PrinterLanBatch.Profile) = running && profiles?.contains(profile) == true && profile !in values

    @Synchronized fun reset() {
        generation++
        profiles = null
        running = false
        values.clear()
    }
}
