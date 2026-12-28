package fr.kobrax.remote

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.round

/** Registry-owned independent ACE units, for both native and external boxes.
 * Never infer a control from an entity's editable entity_id/name. */
internal object AceManagementPolicy {
    const val AUTO = "auto_feed"
    const val DRY = "drying"
    const val TEMP = "drying_temp"
    const val TIME = "drying_duration"
    const val BOX = "box_temperature"
    const val HUMIDITY = "humidity"
    const val REMAINING = "drying_remaining"
    const val LOADED = "loaded_slot"
    private val idPattern = Regex("^(sensor|switch|number)\\.[a-z0-9_]+$")
    private val boxPattern = Regex("^(.+)_ace(-?\\d+)$")
    private val unavailable = setOf("", "unknown", "unavailable", "null", "offline", "disconnected", "—")
    private val controls = setOf(AUTO, DRY, TEMP, TIME)
    data class Spec(val domain: String, val key: String, val suffix: String, val legacy: Set<String>)
    private val specs = linkedMapOf(
        AUTO to Spec("switch","ace_auto_feed","auto_feed",setOf("auto feed")),
        DRY to Spec("switch","ace_drying","drying",setOf("drying")),
        TEMP to Spec("number","drying_temp","drying_temp",setOf("drying temperature")),
        TIME to Spec("number","drying_duration","drying_duration",setOf("drying time","drying duration")),
        BOX to Spec("sensor","ace_box_temperature","box_temperature",setOf("box temperature")),
        HUMIDITY to Spec("sensor","ace_humidity","humidity",setOf("humidity")),
        REMAINING to Spec("sensor","ace_drying_remaining","drying_remaining",setOf("drying time remaining","drying remaining")),
        LOADED to Spec("sensor","ace_loaded_slot","loaded_slot",setOf("loaded slot"))
    ).apply {
        for (i in 1..4) {
            put("slot_$i",Spec("sensor","ace_slot","slot_$i",setOf("slot $i")))
            put("slot_${i}_remaining",Spec("sensor","ace_slot_remaining","slot_${i}_remaining",setOf("slot $i remaining")))
        }
    }

    data class Box(val deviceId: String, val name: String, val kind: AceAccessoryDiscovery.Kind,
                   val number: Int, val entities: Map<String,String>, val ambiguous: Set<String>,
                   val writable: Boolean)
    data class Discovery(val status: AceAccessoryDiscovery.Status, val boxes: List<Box>, val uncertain: Int = 0)
    data class UnitState(val box: Box, val values: Map<String,JSONObject>) {
        fun state(role: String): String? = values[role]?.optString("state")?.trim()
            ?.takeIf { it.lowercase(Locale.ROOT) !in unavailable && it.length <= 80 && !it.any { c -> c.isISOControl() } }
        fun attributes(role: String): JSONObject? = values[role]?.optJSONObject("attributes")
    }
    data class Range(val min: Double, val max: Double, val step: Double, val unit: String) {
        fun contains(v: Double): Boolean = v.isFinite() && v in min..max &&
            abs((v-min)/step-round((v-min)/step)) < 0.000001
        fun choices(): List<Double> = (0..round((max-min)/step).toInt().coerceAtMost(100))
            .map { min + it*step }.filter(::contains)
    }
    data class Command(val role: String, val entity: String, val expected: String, val value: Double? = null,
                       val on: Boolean? = null, val expectedTemp: Double? = null, val expectedTime: Double? = null) {
        val path: String get() = if (value != null) "/api/services/number/set_value"
            else "/api/services/switch/" + if (on == true) "turn_on" else "turn_off"
        fun body(): JSONObject = JSONObject().put("entity_id",entity).apply { if (value != null) put("value",value) }
    }

    private fun norm(s: String) = s.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+")," ").trim()
    private fun exact(response: JSONObject?, id: String): JSONObject? =
        response?.takeIf { it.optString("entity_id")==id && !it.isNull("state") }
    private fun roleMatches(e: PrinterEntityDiscovery.Entity, spec: Spec, key: String): Boolean {
        if (e.disabled || e.platform != "anycubic" || !idPattern.matches(e.id) || e.id.substringBefore('.') != spec.domain) return false
        // Every supported integration version constructs unique_id with the exact owning ACE key.
        val expected = "${key}_${spec.suffix}"
        if (e.uniqueId.isNotBlank() && e.uniqueId != expected) return false
        if (e.translationKey.isNotBlank() && e.translationKey != spec.key) return false
        if (e.uniqueId == expected) return true
        // Older registries without unique_id are safe for display only, not service calls.
        return e.uniqueId.isBlank() && norm(e.originalName) in spec.legacy &&
            (e.translationKey.isBlank() || e.translationKey == spec.key)
    }

    fun discover(target: AceAccessoryDiscovery.Target, registry: HomeAssistantRegistry.Snapshot,
                 claims: Set<String>, read: (String)->JSONObject?): Discovery {
        val parent = registry.devices.singleOrNull { it.id==target.deviceId && !it.disabled }
        if (parent == null || !CentralHaProfiles.deviceEligible(parent,target.modelName) || parent.id in claims)
            return Discovery(AceAccessoryDiscovery.Status.UNVERIFIED,emptyList())
        val detected = AceAccessoryDiscovery.detect(target,registry,claims) { id -> exact(read(id),id)?.optString("state") }
        val parentIds=parent.identifiers.filter { it.first=="anycubic" }.map { it.second }.toSet()
        val boxes=mutableListOf<Box>()
        var uncertain=detected.unverified
        for (candidate in detected.confirmed) {
            val child=registry.devices.singleOrNull { it.id==candidate.deviceId && it.viaDeviceId==parent.id && !it.disabled }
            if (child==null) { uncertain++;continue }
            val identities=child.identifiers.filter { it.first=="anycubic" }.map { it.second }
            val key=identities.singleOrNull()?.takeIf { value ->
                boxPattern.matchEntire(value)?.groupValues?.get(1) in parentIds
            }
            val n=key?.let { boxPattern.matchEntire(it)?.groupValues?.get(2)?.toIntOrNull() }
            if (key==null || n==null) { uncertain++;continue }
            val roles=linkedMapOf<String,String>();val ambiguous=linkedSetOf<String>()
            for ((role,spec) in specs) {
                val matches=registry.entities.filter { it.deviceId==child.id && roleMatches(it,spec,key) }
                if (matches.size!=1 || registry.entities.count { it.id==matches.firstOrNull()?.id }!=1) {
                    if (matches.isNotEmpty()) ambiguous.add(role)
                    continue
                }
                val matched=matches.single()
                if (role in controls && matched.uniqueId!="${key}_${spec.suffix}") continue
                if (role in setOf(DRY,TEMP,TIME) && candidate.kind==AceAccessoryDiscovery.Kind.BUILT_IN) continue
                roles[role]=matched.id
            }
            if (roles.values.toSet().size!=roles.size) { uncertain++;continue }
            val writable=detected.status==AceAccessoryDiscovery.Status.VERIFIED && candidate.kind!=AceAccessoryDiscovery.Kind.UNKNOWN
            boxes.add(Box(child.id,child.name.take(80),candidate.kind,n,roles,ambiguous,writable))
        }
        val status=if (boxes.isEmpty() && detected.status==AceAccessoryDiscovery.Status.VERIFIED)
            AceAccessoryDiscovery.Status.UNVERIFIED else detected.status
        return Discovery(status,boxes.sortedWith(compareBy<Box>{it.number}.thenBy{it.deviceId}),uncertain)
    }

    fun readUnit(box: Box, read: (String)->JSONObject?): UnitState =
        UnitState(box,box.entities.mapNotNull { (role,id)->exact(read(id),id)?.let { role to it } }.toMap())

    fun switchState(u: UnitState,role: String): Boolean? = when(u.state(role)) {
        "on"->true; "off"->false;else->null
    }

    fun range(u: UnitState,role: String): Range? {
        val attrs=u.attributes(role)?:return null
        val unit=attrs.optString("unit_of_measurement")
        val min=attrs.optDouble("min",Double.NaN);val max=attrs.optDouble("max",Double.NaN);val step=attrs.optDouble("step",Double.NaN)
        val allowed=when(role) {
            TEMP->if (unit in setOf("°C","℃")) 35.0..65.0 else return null
            TIME->if (unit=="h") 1.0..12.0 else return null
            else->return null
        }
        if (!min.isFinite() || !max.isFinite() || !step.isFinite() || min !in allowed || max !in allowed ||
            min>max || step<1 || (max-min)/step>100 || step%1!=0.0 || min%1!=0.0 || max%1!=0.0) return null
        if (role==TEMP && (min%5!=0.0 || step%5!=0.0)) return null
        return Range(min,max,step,unit)
    }
    fun setpoint(u: UnitState,role: String): Double? = u.state(role)?.toDoubleOrNull()?.takeIf { range(u,role)?.contains(it)==true }
    fun remaining(u: UnitState,slot: Int): Double? {
        if (slot !in 1..4 || u.state("slot_$slot")?.lowercase(Locale.ROOT) in setOf(null,"empty","none","not loaded","no filament")) return null
        val role="slot_${slot}_remaining"
        val sensor=u.state(role)?.toDoubleOrNull()?.takeIf { u.attributes(role)?.optString("unit_of_measurement")=="%" }
        val attr=u.attributes("slot_$slot")?.optDouble("remaining",Double.NaN)
        return (sensor?:attr)?.takeIf { it.isFinite() && it in 0.0..100.0 }
    }
    fun color(u: UnitState,slot: Int): String? = u.attributes("slot_$slot")?.optString("color")
        ?.takeIf { it.matches(Regex("#[0-9a-fA-F]{6}")) }

    fun command(u: UnitState, role: String, value: Double?=null, on: Boolean?=null, idle: Boolean=false): Command? {
        if (!u.box.writable || role !in controls || role in u.box.ambiguous) return null
        val entity=u.box.entities[role]?:return null
        val old=u.state(role)?:return null
        if (role==AUTO || role==DRY) {
            if (value!=null || on==null || switchState(u,role)==null || switchState(u,role)==on) return null
            if (role==AUTO && !idle) return null
            if (role==DRY && on) {
                val temp=setpoint(u,TEMP)?:return null;val time=setpoint(u,TIME)?:return null
                return Command(role,entity,old,on=on,expectedTemp=temp,expectedTime=time)
            }
            return Command(role,entity,old,on=on)
        }
        if (on!=null || value==null || setpoint(u,role)==null || range(u,role)?.contains(value)!=true ||
            setpoint(u,role)==value || switchState(u,DRY)==null) return null
        return Command(role,entity,old,value=value)
    }

    fun verifies(expected: Command, current: UnitState, idle: Boolean): Boolean =
        command(current,expected.role,expected.value,expected.on,idle)==expected

    /** No optimistic actions on reconnect, no redirects and no retry of a write. */
    fun read(client: OkHttpClient, credentials: HomeAssistantConnection.Credentials, id: String): JSONObject? {
        if (!idPattern.matches(id) && !id.matches(Regex("^binary_sensor\\.[a-z0-9_]+$"))) return null
        return runCatching {
            client.newCall(HomeAssistantConnection.request(credentials,"/api/states/$id")).execute().use {
                if (!it.isSuccessful) null else exact(JSONObject(it.body?.string().orEmpty()),id)
            }
        }.getOrNull()
    }

    fun request(credentials: HomeAssistantConnection.Credentials, command: Command): Request =
        Request.Builder().url(credentials.base+command.path).header("Authorization","Bearer ${credentials.token}")
            .header("Accept","application/json").post(command.body().toString().toRequestBody("application/json".toMediaType())).build()

    fun idle(parent: String, registry: HomeAssistantRegistry.Snapshot, read: (String)->JSONObject?): Boolean {
        val roles=PrinterEntityDiscovery.match(parent,registry.entities.filter { it.platform=="anycubic" }).entities
        val status=roles["status"]?:return false
        val printing=roles["printing"]?:return false
        if (registry.entities.count{it.id==status}!=1 || registry.entities.count{it.id==printing}!=1) return false
        return exact(read(status),status)?.optString("state")?.lowercase(Locale.ROOT) in setOf("idle","ready","standby") &&
            exact(read(printing),printing)?.optString("state")=="off"
    }
}
