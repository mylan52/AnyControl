package fr.kobrax.remote

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Foreground Home Assistant polling. Printer commands are limited to the explicit, opt-in post-print cooldown.
 */
class PrinterMonitorService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(18, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    private val localAiClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .callTimeout(150, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    @Volatile private var polling = false
    @Volatile private var pollInFlight = false
    private var baselineScope: MonitorScope? = null
    private val cameraAiInFlight = java.util.concurrent.atomic.AtomicBoolean(false)
    private lateinit var prefs: android.content.SharedPreferences

    private val pollTask = object : Runnable {
        override fun run() {
            if (!polling) return
            pollHomeAssistant()
        }
    }

    override fun onCreate() {
        super.onCreate()
        try {
            val master = MasterKey.Builder(this).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            prefs = EncryptedSharedPreferences.create(
                this, "kobra_secure", master,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
            createChannel()
            // A newly created service must establish a fresh state baseline before
            // interpreting a transition as a completed print.
            prefs.edit().putBoolean("monitor_service_has_baseline", false).apply()
        } catch (_: Exception) {
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!::prefs.isInitialized || !prefs.getBoolean("monitor_enabled", false) || prefs.getBoolean("offline_mode", false)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("${prefs.getString("active_printer_profile", "Kobra X")} · surveillance active")
            .setContentText("Surveillance Home Assistant et automatisations facultatives.")
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        polling = true
        handler.removeCallbacks(pollTask)
        handler.post(pollTask)
        return START_STICKY
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Any Control · surveillance en arrière-plan", NotificationManager.IMPORTANCE_LOW)
            )
            manager.createNotificationChannel(
                NotificationChannel(ALERT_CHANNEL, "Any Control · alertes", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
    }

    private fun isAllowedHomeAssistantUrl(value: String): Boolean =
        HomeAssistantConnection.normalizeBase(value) != null

    private fun currentMonitorScope(): MonitorScope {
        val host = HomeAssistantConnection.normalizeBase(prefs.getString("host", "")).orEmpty()
        val token = prefs.getString("token", "").orEmpty().trim()
        val name = prefs.getString("active_printer_profile", "Kobra X").orEmpty().ifBlank { "Kobra X" }
        val profiles = try { org.json.JSONArray(prefs.getString("printer_profiles", "[]") ?: "[]") }
            catch (_: Exception) { org.json.JSONArray().put(JSONObject()) }
        return MonitorScope(host, token, name, prefs.getString("monitor_connection_epoch", "").orEmpty(),
            ProfileCapabilities.monitorTarget(profiles, name, prefs.getString(CentralHaProfiles.REGISTRY_EPOCH, "").orEmpty()))
    }

    private fun monitorPreference(key: String, scope: MonitorScope): Boolean =
        prefs.getBoolean(ProfileCapabilities.preferenceKey(key, scope.profile, scope.target.legacy), false)

    private fun roleState(scope: MonitorScope, role: String, legacy: String): String? {
        val id = scope.target.entity(role, legacy) ?: return null
        return try { state(id, scope.host, scope.token, scope) } catch (_: Exception) { null }
    }

    private fun temperature(scope: MonitorScope, role: String, legacy: String): Float? {
        val id = scope.target.entity(role, legacy) ?: return null
        return try {
            val obj = stateObject(id, scope.host, scope.token, scope)
            if (!scope.target.legacy && obj.optJSONObject("attributes")?.optString("unit_of_measurement") !in setOf("°C", "℃")) null
            else obj.optString("state").toFloatOrNull()?.takeIf { it.isFinite() }
        } catch (_: Exception) { null }
    }

    private fun isCurrentMonitorScope(scope: MonitorScope): Boolean =
        polling && prefs.getBoolean("monitor_enabled", false) &&
            !prefs.getBoolean("offline_mode", false) && currentMonitorScope() == scope

    private fun requireCurrentMonitorScope(scope: MonitorScope) {
        if (!isCurrentMonitorScope(scope)) throw IOException("Surveillance remplacée ou arrêtée.")
    }

    private fun state(entity: String, host: String, token: String, scope: MonitorScope): String {
        requireCurrentMonitorScope(scope)
        val request = Request.Builder()
            .url("$host/api/states/$entity")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IOException("Home Assistant ${response.code}")
            requireCurrentMonitorScope(scope)
            return JSONObject(raw).optString("state", "—")
        }
    }

    private fun stateObject(entity: String, host: String, token: String, scope: MonitorScope): JSONObject {
        requireCurrentMonitorScope(scope)
        val request = Request.Builder()
            .url("$host/api/states/$entity")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IOException("Home Assistant ${response.code}")
            requireCurrentMonitorScope(scope)
            return JSONObject(raw)
        }
    }

    private fun syncAceSlotInventory(host: String, token: String, scope: MonitorScope) {
        requireCurrentMonitorScope(scope)
        val printerName = scope.profile
        if (!printerName.contains("Kobra X", ignoreCase = true)) return
        val cache = try {
            JSONObject(prefs.getString("ace_slot_cache", "{}") ?: "{}")
        } catch (_: Exception) { JSONObject() }

        for (slot in 1..4) {
            val cached = cache.optJSONObject(slot.toString()) ?: JSONObject()
            var material = cached.optString("material", "")
            var color = cached.optString("color", "")
            var remaining = cached.optDouble("remaining_g", -1.0)

            try {
                val sensor = stateObject("sensor.multi_color_unit_slot_$slot", host, token, scope)
                val attributes = sensor.optJSONObject("attributes")
                val detectedMaterial = attributes?.optString("material", "").orEmpty().trim()
                val detectedColor = attributes?.optString("color", "").orEmpty().trim()
                if (detectedMaterial.isNotBlank()) material = detectedMaterial
                if (detectedColor.isNotBlank()) color = detectedColor
            } catch (_: Exception) {
                // Preserve last known filament identity when the printer/ACE is offline.
            }

            try {
                val weight = stateObject("input_number.bobine_ace_emplacement_${slot}_restant", host, token, scope)
                    .optString("state", "").replace(',', '.').toDoubleOrNull()
                if (weight != null && weight.isFinite() && weight >= 0.0) remaining = weight
            } catch (_: Exception) {
                // Preserve last known weight if Home Assistant is temporarily unreachable.
            }

            cache.put(slot.toString(), JSONObject()
                .put("slot", slot)
                .put("material", material)
                .put("color", color)
                .put("remaining_g", remaining))
        }
        if (isCurrentMonitorScope(scope)) prefs.edit().putString("ace_slot_cache", cache.toString()).apply()
    }
    private fun syncLoadedFilament(
        host: String,
        token: String,
        scope: MonitorScope,
        isPrinting: Boolean,
        newPrintDetected: Boolean,
        jobKey: String
    ) {
        requireCurrentMonitorScope(scope)
        val printerName = scope.profile
        if (scope.target.legacy) return
        if (!isPrinting) {
            FilamentStockSync.applySample(prefs, 0.0, false, printerName, jobKey, false)
            return
        }
        val entity = scope.target.entity("filament_used", "") ?: return
        if (!entity.matches(Regex("^[a-z_]+\\.[a-z0-9_]+$"))) return
        try {
            val payload = stateObject(entity, host, token, scope)
            val stateValue = payload.optString("state", "")
            val unit = payload.optJSONObject("attributes")?.optString("unit_of_measurement").orEmpty()
            if (unit.isBlank()) return
            val grams = FilamentStockSync.parseGrams(stateValue, unit) ?: return
            requireCurrentMonitorScope(scope)
            val result = FilamentStockSync.applySample(
                prefs, grams, true, printerName, jobKey, newPrintDetected
            )
            if (result.deductedGrams > 0.0001) {
                PrinterHistory.recordEvent(
                    prefs, "filament_consumption",
                    String.format(java.util.Locale.FRANCE,
                        "%.2f g consommés ; %.1f g restants sur la bobine active. %s",
                        result.deductedGrams, result.remainingGrams ?: 0.0, result.message)
                )
            }
        } catch (_: Exception) {
            // Le suivi du stock est facultatif et ne doit jamais interrompre la surveillance.
        }
    }

    private fun checkCameraImageChange(host: String, token: String, scope: MonitorScope, now: Long) {
        if (!isCurrentMonitorScope(scope) || !monitorPreference("camera_change_alert_enabled", scope)) return
        val printerName = scope.profile
        if (prefs.getString("camera_change_reference_printer", "") != printerName) {
            prefs.edit().remove("camera_change_reference").putString("camera_change_reference_printer", printerName)
                .putLong("camera_change_last_sample", 0L).apply()
        }
        val lastCheck = prefs.getLong("camera_change_last_sample", 0L)
        if (now - lastCheck < 5 * 60_000L) return
        val printerDigest = java.security.MessageDigest.getInstance("SHA-256").digest(printerName.toByteArray(Charsets.UTF_8))
        val printerSuffix = printerDigest.take(8).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val cameraChangeAlertKey = "camera_change_last_alert_${printerSuffix}"
        prefs.edit().putLong("camera_change_last_sample", now).apply()
        val entity = scope.target.entity("camera", prefs.getString("camera_entity", "camera.anycubic_kobra_x_camera").orEmpty().trim()) ?: return
        if (!entity.matches(Regex("^camera\\.[a-zA-Z0-9_]+$"))) return
        try {
            if (!monitorCameraReady(scope, entity)) return
            val request = Request.Builder().url("$host/api/camera_proxy/$entity")
                .header("Authorization", "Bearer $token").header("Accept", "image/*").get().build()
            val bytes = client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return
                val body = response.body ?: return
                val limit = 8 * 1024 * 1024
                if (body.contentLength() > limit) return
                val output = java.io.ByteArrayOutputStream()
                body.byteStream().use { input ->
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > limit) throw IOException("Image caméra trop volumineuse.")
                        output.write(buffer, 0, count)
                    }
                }
                output.toByteArray().takeIf { it.isNotEmpty() } ?: return
            }
            val options = android.graphics.BitmapFactory.Options().apply { inSampleSize = 8 }
            val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return
            val small = android.graphics.Bitmap.createScaledBitmap(bitmap, 16, 12, true)
            if (small !== bitmap) bitmap.recycle()
            if (!isCurrentMonitorScope(scope)) { small.recycle(); return }
            val pixels = IntArray(16 * 12)
            small.getPixels(pixels, 0, 16, 0, 0, 16, 12)
            small.recycle()
            val luminance = ByteArray(pixels.size) { index ->
                val color = pixels[index]
                (((android.graphics.Color.red(color) * 30 +
                    android.graphics.Color.green(color) * 59 +
                    android.graphics.Color.blue(color) * 11) / 100).coerceIn(0, 255)).toByte()
            }
            if (!isCurrentMonitorScope(scope)) return
            val previous = try {
                android.util.Base64.decode(prefs.getString("camera_change_reference", ""), android.util.Base64.NO_WRAP)
            } catch (_: Exception) { ByteArray(0) }
            if (previous.size == luminance.size) {
                var changed = 0
                for (index in luminance.indices) {
                    if (kotlin.math.abs((luminance[index].toInt() and 0xff) - (previous[index].toInt() and 0xff)) >= 32) changed++
                }
                val lastAlert = prefs.getLong(cameraChangeAlertKey, 0L)
                if (changed >= 58 && now - lastAlert >= 30 * 60_000L) {
                    showAlert(
                        "Changement visuel de la caméra",
                        "L'image de ${scope.profile} a changé de façon importante depuis le dernier contrôle. Vérifie le cliché et l'impression.",
                        "alert_camera_change"
                    )
                    PrinterHistory.recordEvent(prefs, "camera_change", "Changement visuel important détecté sur la caméra ; vérification manuelle recommandée.")
                    prefs.edit().putLong(cameraChangeAlertKey, now).apply()
                }
            }
            prefs.edit().putString("camera_change_reference", android.util.Base64.encodeToString(luminance, android.util.Base64.NO_WRAP)).apply()
        } catch (_: Exception) {
            // Camera access is optional: never interrupt printer monitoring on camera failure.
        }
    }

    private fun isAllowedLocalAiUrl(value: String): Boolean {
        return try {
            val uri = java.net.URI(value)
            if (uri.scheme !in listOf("http", "https") || uri.userInfo != null ||
                uri.query != null || uri.fragment != null ||
                (uri.path != null && uri.path.isNotEmpty()) || uri.host.isNullOrBlank()) return false
            val host = uri.host.lowercase().trimEnd('.')
            if (host == "localhost" || host == "homeassistant" || host.endsWith(".local") || host.endsWith(".ts.net")) return true
            val address = java.net.InetAddress.getByName(host)
            if (address !is java.net.Inet4Address) return false
            val octets = address.address.map { it.toInt() and 0xff }
            address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress ||
                (octets[0] == 100 && octets[1] in 64..127)
        } catch (_: Exception) { false }
    }

    private fun checkCameraWithLocalAi(host: String, token: String, scope: MonitorScope, now: Long) {
        if (!isCurrentMonitorScope(scope) || !monitorPreference("camera_ai_monitor_enabled", scope)) return
        val printerName = scope.profile
        if (prefs.getString("camera_ai_reference_printer", "") != printerName) {
            prefs.edit().putString("camera_ai_reference_printer", printerName).putLong("camera_ai_last_check", 0L).apply()
        }
        val lastCheck = prefs.getLong("camera_ai_last_check", 0L)
        if (now - lastCheck < 10 * 60_000L) return
        val printerDigest = java.security.MessageDigest.getInstance("SHA-256").digest(printerName.toByteArray(Charsets.UTF_8))
        val printerSuffix = printerDigest.take(8).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val cameraAiAlertKey = "camera_ai_last_alert_${printerSuffix}"
        prefs.edit().putLong("camera_ai_last_check", now).apply()
        val aiBase = (prefs.getString("local_ai_url", "") ?: "").trim().trimEnd('/')
        val model = (prefs.getString("local_ai_model", "") ?: "").trim()
        if (!isAllowedLocalAiUrl(aiBase) || model.isBlank()) return
        val entity = scope.target.entity("camera", prefs.getString("camera_entity", "camera.anycubic_kobra_x_camera").orEmpty().trim()) ?: return
        if (!entity.matches(Regex("^camera\\.[a-zA-Z0-9_]+$"))) return
        try {
            if (!monitorCameraReady(scope, entity)) return
            val imageRequest = Request.Builder().url("$host/api/camera_proxy/$entity")
                .header("Authorization", "Bearer $token").header("Accept", "image/*").get().build()
            val imageBytes = client.newCall(imageRequest).execute().use { response ->
                if (!response.isSuccessful) return
                val body = response.body ?: return
                val limit = 8 * 1024 * 1024
                if (body.contentLength() > limit) return
                val output = java.io.ByteArrayOutputStream()
                body.byteStream().use { input ->
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > limit) throw IOException("Image caméra trop volumineuse.")
                        output.write(buffer, 0, count)
                    }
                }
                output.toByteArray().takeIf { it.isNotEmpty() } ?: return
            }
            if (!isCurrentMonitorScope(scope)) return
            val options = android.graphics.BitmapFactory.Options().apply { inSampleSize = 4 }
            val source = android.graphics.BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, options) ?: return
            val ratio = minOf(1f, 768f / maxOf(source.width, source.height).toFloat())
            val resized = if (ratio < 1f) android.graphics.Bitmap.createScaledBitmap(
                source, (source.width * ratio).toInt().coerceAtLeast(1),
                (source.height * ratio).toInt().coerceAtLeast(1), true
            ) else source
            val jpeg = java.io.ByteArrayOutputStream().use { output ->
                resized.compress(android.graphics.Bitmap.CompressFormat.JPEG, 78, output)
                output.toByteArray()
            }
            if (resized !== source) resized.recycle()
            source.recycle()
            val encoded = android.util.Base64.encodeToString(jpeg, android.util.Base64.NO_WRAP)
            val prompt = "Évalue cette image d'une impression 3D FDM. Réponds uniquement en JSON avec les clés status (normal, anomaly ou uncertain), details (texte court) et confidence (nombre 0 à 100). Signale uniquement un indice visuel clair de spaghetti, décollement, décalage de couches, amas de matière ou défaut manifeste. Si l'image est ambiguë, utilise uncertain. Ne recommande jamais d'arrêt ou de commande automatique."
            val payload = JSONObject().put("model", model).put("prompt", prompt)
                .put("images", org.json.JSONArray().put(encoded)).put("stream", false).put("format", "json")
            val body = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
            val aiRequest = Request.Builder().url("$aiBase/api/generate").post(body)
                .header("Accept", "application/json").build()
            requireCurrentMonitorScope(scope)
            val raw = localAiClient.newCall(aiRequest).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) throw IOException("Ollama HTTP ${response.code}")
                text
            }
            val answer = JSONObject(raw).optString("response")
            if (!isCurrentMonitorScope(scope)) return
            val assessment = JSONObject(answer)
            val confidence = assessment.optInt("confidence", 0).coerceIn(0, 100)
            if (assessment.optString("status").equals("anomaly", true) && confidence >= 60) {
                val lastAlert = prefs.getLong(cameraAiAlertKey, 0L)
                if (now - lastAlert >= 30 * 60_000L) {
                    val details = assessment.optString("details", "Anomalie visuelle possible.").take(350)
                    showAlert(
                        "Anomalie visuelle possible",
                        "$details (confiance annoncée par le modèle : $confidence %). Vérifie physiquement l'impression ; aucune commande n'a été envoyée.",
                        "alert_visual_anomaly"
                    )
                    PrinterHistory.recordEvent(prefs, "visual_anomaly", "Analyse IA locale : $details (confiance $confidence %).")
                    prefs.edit().putLong(cameraAiAlertKey, now).apply()
                }
            }
        } catch (_: Exception) {
            // L'analyse IA est facultative et ne doit jamais interrompre le suivi imprimante.
        }
    }

    private fun pollHomeAssistant() {
        if (!polling || pollInFlight) return
        pollInFlight = true
        val scope = currentMonitorScope()
        val host = scope.host
        val token = scope.token
        if (!isCurrentMonitorScope(scope)) { pollInFlight = false; stopSelf(); return }
        if (baselineScope != scope) {
            baselineScope = scope
            prefs.edit().putBoolean("monitor_service_has_baseline", false)
                .remove("monitor_service_last_state").remove("monitor_service_filament_job")
                .putBoolean("monitor_service_seen_connection", false)
                .putBoolean("monitor_service_connected", false)
                .remove("monitor_service_filament").remove("monitor_print_started_at")
                .remove("thermal_previous_nozzle").remove("thermal_previous_at_nozzle")
                .remove("thermal_previous_bed").remove("thermal_previous_at_bed")
                .putLong("printer_idle_since", 0L).putBoolean("printer_idle_alerted", false)
                .putInt("monitor_progress_last", -1).putBoolean("monitor_stall_alerted", false)
                .putBoolean("monitor_first_layer_alerted", false)
                .remove("camera_change_reference").putLong("camera_change_last_sample", 0L)
                .apply()
        }
        if (host.isBlank() || token.isBlank() || !isAllowedHomeAssistantUrl(host) || !scope.target.canMonitor) {
            showAlert("Surveillance interrompue", "La configuration Home Assistant est absente ou l'adresse n'est pas autorisée.")
            prefs.edit().putBoolean("monitor_enabled", false).apply()
            KobraStatusWidget.updateWidgets(this, "Surveillance arrêtée · configuration invalide", 0)
            stopSelf()
            return
        }
        thread {
            try {
                if (!scope.target.legacy) {
                    val registry = HomeAssistantRegistry.read(client, host, token)
                    val owned = ProfileCapabilities.owned(scope.target, registry.devices, registry.entities)
                    if (!owned.containsAll(scope.target.entities.values)) throw IOException("Association des entités modifiée ; relance la détection.")
                    requireCurrentMonitorScope(scope)
                    val epoch = prefs.getString(CentralHaProfiles.REGISTRY_EPOCH,"").orEmpty()
                    val profiles = runCatching { org.json.JSONArray(prefs.getString("printer_profiles","[]").orEmpty()) }.getOrNull()
                    if (profiles != null) {
                        val targets = CumulativePrintHours.targets(profiles,registry,epoch).filter {
                            it.profile == scope.profile && it.deviceId == scope.target.deviceId
                        }
                        val credentials = HomeAssistantConnection.credentials(host,token)
                        val readings = CumulativePrintHours.scan(targets,registry) {
                            if (!isCurrentMonitorScope(scope)) null else CumulativePrintHours.readState(client,credentials,it)
                        }
                        requireCurrentMonitorScope(scope)
                        readings.forEach { MaintenanceTracker.acceptCumulativeHours(prefs,it) }
                    }
                }
                val statusEntity = scope.target.entity("status", "sensor.anycubic_kobra_x_status") ?: throw IOException("Capteur état absent.")
                val current = state(statusEntity, host, token, scope)
                if (!isCurrentMonitorScope(scope)) return@thread
                val normalizedStatus = current.trim().lowercase()
                if (normalizedStatus in setOf("unavailable", "unknown", "none", "offline", "disconnected", "—", "")) {
                    // HA API is reachable, but the printer status entity is unavailable.
                    // Do not interpret this as a completed print or expose a false 0% progress.
                    prefs.edit()
                        .putString("monitor_service_last_state", "unavailable")
                        .putBoolean("monitor_service_has_baseline", false)
                        .putBoolean("monitor_service_connected", true)
                        .putBoolean("monitor_service_seen_connection", true)
                        .apply()
                    KobraStatusWidget.updateWidgets(this, "Imprimante éteinte ou hors ligne", 0)
                    updateForeground("Imprimante éteinte ou hors ligne")
                    return@thread
                }
                if (scope.target.legacy) syncAceSlotInventory(host, token, scope)
                if (!isCurrentMonitorScope(scope)) return@thread
                val previous = prefs.getString("monitor_service_last_state", "")?.lowercase().orEmpty()
                val hasBaseline = prefs.getBoolean("monitor_service_has_baseline", false)
                val normalized = current.lowercase()
                val wasPrinting = ProfileCapabilities.isActive(previous, scope.target.legacy)
                val isPrintingNow = ProfileCapabilities.isPrinting(normalized, scope.target.legacy)
                val isJobActive = ProfileCapabilities.isActive(normalized, scope.target.legacy)
                val progress = roleState(scope, "progress", "sensor.anycubic_kobra_x_progress")?.toFloatOrNull()?.takeIf { it.isFinite() && it in 0f..100f }?.toInt()
                val progressDisplay = progress ?: 0
                if (!isJobActive && finishedState(normalized) && monitorPreference("idle_alert_enabled", scope)) {
                    val idleSince = prefs.getLong("printer_idle_since", 0L).let { if (it == 0L) System.currentTimeMillis().also { stamp -> prefs.edit().putLong("printer_idle_since", stamp).apply() } else it }
                    val idleMinutes = prefs.getInt("idle_alert_minutes", 120).coerceIn(30, 1440)
                    if (System.currentTimeMillis() - idleSince >= idleMinutes * 60_000L && !prefs.getBoolean("printer_idle_alerted", false)) {
                        showAlert("Imprimante inactive", "L'imprimante est restée inactive pendant au moins $idleMinutes minutes.", "alert_idle")
                        PrinterHistory.recordEvent(prefs, "idle", "Imprimante inactive depuis au moins $idleMinutes minutes.")
                        prefs.edit().putBoolean("printer_idle_alerted", true).apply()
                    }
                } else if (isJobActive) {
                    prefs.edit().putLong("printer_idle_since", 0L).putBoolean("printer_idle_alerted", false).apply()
                }
                val previousJobKey = prefs.getString("monitor_service_filament_job", "") ?: ""
                if (isPrintingNow && !wasPrinting) {
                    prefs.edit().putLong("monitor_print_started_at", System.currentTimeMillis()).apply()
                    if (monitorPreference("camera_event_capture_enabled", scope)) captureCameraEvent(host, token, scope, "debut")
                }
                if (isPrintingNow) {
                    val jobEntity = scope.target.entity("file", prefs.getString("filament_job_entity", "sensor.anycubic_kobra_x_file_name").orEmpty().trim()).orEmpty()
                    val jobKey = try {
                        if (jobEntity.matches(Regex("^[a-z_]+\\.[a-z0-9_]+$"))) state(jobEntity, host, token, scope).take(180)
                        else "job-inconnu"
                    } catch (_: Exception) { "job-inconnu" }
                    val previousJob = prefs.getString("monitor_service_filament_job", "") ?: ""
                    val newPrintDetected = !hasBaseline || !wasPrinting || (previousJob.isNotBlank() && jobKey != previousJob)
                    if (scope.target.legacy || (jobKey.isNotBlank() && jobKey !in setOf("job-inconnu", "unknown", "unavailable", "—")))
                        syncLoadedFilament(host, token, scope, true, newPrintDetected, jobKey)
                    if (!isCurrentMonitorScope(scope)) return@thread
                    prefs.edit().putString("monitor_service_filament_job", jobKey).apply()
                } else if (!isJobActive) {
                    syncLoadedFilament(host, token, scope, false, false, "")
                    if (!isCurrentMonitorScope(scope)) return@thread
                    prefs.edit().remove("monitor_service_filament_job").apply()
                }
                if (!isCurrentMonitorScope(scope)) return@thread
                val finished = !isJobActive && ProfileCapabilities.observedCompletion(previous, normalized, progress, scope.target.legacy)
                val maintenanceHoursEntity = if (scope.target.legacy) MaintenanceTracker.hoursEntity(prefs) else ""
                val jobTimeEntity = scope.target.entity("elapsed", MaintenanceTracker.jobTimeEntity(prefs)).orEmpty()
                val maintenanceNow = System.currentTimeMillis()
                val maintenanceJobKey = if (isJobActive)
                    prefs.getString("monitor_service_filament_job", "").orEmpty()
                else previousJobKey
                if (MaintenanceTracker.cumulativeSource(prefs) != null) {
                    // Absolute source already refreshed above. Never add job deltas to it.
                } else if (maintenanceHoursEntity.matches(Regex("^[a-z_]+\\.[a-z0-9_]+$"))) {
                    try {
                        val hoursSensor = stateObject(maintenanceHoursEntity, host, token, scope)
                        val hoursUnit = hoursSensor.optJSONObject("attributes")?.optString("unit_of_measurement").orEmpty()
                        MaintenanceTracker.syncHoursFromEntity(prefs, hoursSensor.optString("state", ""), hoursUnit)
                    } catch (_: Exception) {
                        // A configured cumulative HA counter remains authoritative; do not mix it with another source.
                    }
                } else if (jobTimeEntity.matches(Regex("^[a-z_]+\\.[a-z0-9_]+$"))) {
                    try {
                        val elapsedSensor = stateObject(jobTimeEntity, host, token, scope)
                        val elapsedUnit = elapsedSensor.optJSONObject("attributes")?.optString("unit_of_measurement").orEmpty()
                        MaintenanceTracker.recordJobElapsedTimeSample(
                            prefs, elapsedSensor.optString("state", ""), elapsedUnit, isJobActive,
                            completed = hasBaseline && wasPrinting && finished,
                            jobKey = maintenanceJobKey
                        )
                    } catch (_: Exception) {
                        // Do not mix the per-job elapsed sensor with wall-clock estimates.
                    }
                }
                if (!isCurrentMonitorScope(scope)) return@thread
                MaintenanceTracker.recordPrintObservation(
                    prefs,
                    isJobActive,
                    maintenanceNow,
                    accumulate = maintenanceHoursEntity.isBlank() && jobTimeEntity.isBlank(),
                    completed = false // Completion is recorded once below after the scoped transition check.
                )
                if (MonitorTransition.completed(hasBaseline, wasPrinting, finished, isCurrentMonitorScope(scope))) {
                    MaintenanceTracker.markPrintCompleted(prefs)
                    showAlert("Impression terminée", "${scope.profile} est revenue à l'état : $current.", "alert_completed")
                    PrinterHistory.recordEvent(prefs, "completed", "Impression terminée ; état HA : $current.")
                    if (monitorPreference("camera_event_capture_enabled", scope)) captureCameraEvent(host, token, scope, "fin")
                    if (isCurrentMonitorScope(scope) && prefs.getBoolean("auto_cooldown_enabled", false) &&
                        scope.target.legacy &&
                        MonitorTransition.eligibleForAutomaticCooldown(previous, normalized)) {
                        coolDownPrinter(host, token, scope)
                    }
                }
                if (!isCurrentMonitorScope(scope)) return@thread
                checkMaintenanceAlerts()
                val anomaly = normalized.contains("error") || normalized.contains("failed") ||
                    normalized.contains("fault") || normalized.contains("anomal")
                if (anomaly && (!hasBaseline || previous != normalized)) {
                    showAlert("Anomalie imprimante", "État signalé par Home Assistant : $current.", "alert_anomaly")
                    PrinterHistory.recordEvent(prefs, "anomaly", "État signalé par Home Assistant : $current.")
                }
                val hadConnectionBefore = prefs.getBoolean("monitor_service_seen_connection", false)
                val wasConnected = prefs.getBoolean("monitor_service_connected", false)
                if (hadConnectionBefore && !wasConnected) {
                    showAlert("Connexion rétablie", "Home Assistant répond de nouveau.", "alert_connection")
                    PrinterHistory.recordEvent(prefs, "connection", "Connexion Home Assistant rétablie.")
                }
                if (!isCurrentMonitorScope(scope)) return@thread
                prefs.edit().putString("monitor_service_last_state", current.take(120))
                    .putBoolean("monitor_service_has_baseline", true)
                    .putBoolean("monitor_service_connected", true)
                    .putBoolean("monitor_service_seen_connection", true).apply()

                val filamentEntity = scope.target.entity("filament_runout", prefs.getString("filament_sensor_entity", "").orEmpty().trim()).orEmpty()
                if (filamentEntity.matches(Regex("^[a-z_]+\\.[a-z0-9_]+$"))) {
                    val filament = try { state(filamentEntity, host, token, scope).trim().lowercase() } catch (_: Exception) { null }
                    if (filament != null) {
                        val wasDetected = prefs.getString("monitor_service_filament", "")?.lowercase().orEmpty()
                            .let { it in setOf("on", "true", "detected", "runout", "empty", "épuisé", "epuise") }
                        val detected = filament in setOf("on", "true", "detected", "runout", "empty", "épuisé", "epuise")
                        if (detected && !wasDetected) {
                            showAlert("Fin de filament détectée", "Le capteur Home Assistant signale un filament épuisé.", "alert_filament")
                            PrinterHistory.recordEvent(prefs, "filament", "Fin de filament détectée par Home Assistant.")
                        }
                        prefs.edit().putString("monitor_service_filament", filament.take(80)).apply()
                    }
                }
                if (!isCurrentMonitorScope(scope)) return@thread
                if (isPrintingNow) {
                    val cameraCheckTime = System.currentTimeMillis()
                    checkCameraImageChange(host, token, scope, cameraCheckTime)
                    val lastAiCheck = prefs.getLong("camera_ai_last_check", 0L)
                    if (monitorPreference("camera_ai_monitor_enabled", scope) &&
                        cameraCheckTime - lastAiCheck >= 10 * 60_000L &&
                        cameraAiInFlight.compareAndSet(false, true)) {
                        thread(start = true, name = "KXCameraAI") {
                            try {
                                checkCameraWithLocalAi(host, token, scope, cameraCheckTime)
                            } finally {
                                cameraAiInFlight.set(false)
                            }
                        }
                    }
                } else if (monitorPreference("camera_change_alert_enabled", scope) || monitorPreference("camera_ai_monitor_enabled", scope)) {
                    prefs.edit().remove("camera_change_reference").putLong("camera_change_last_sample", 0L).apply()
                }
                if (!isCurrentMonitorScope(scope)) return@thread
                val activePrinterName = scope.profile
                if (prefs.getString("monitor_progress_printer", "") != activePrinterName) {
                    prefs.edit().putString("monitor_progress_printer", activePrinterName)
                        .putInt("monitor_progress_last", -1).putBoolean("monitor_first_layer_alerted", false)
                        .putBoolean("monitor_stall_alerted", false).apply()
                }
                if (isPrintingNow && progress != null && progress in 1..5 && !prefs.getBoolean("monitor_first_layer_alerted", false)) {
                    showAlert("Première couche en cours", "Vérifie visuellement l'adhérence et le dépôt de la première couche.", "alert_first_layer")
                    PrinterHistory.recordEvent(prefs, "first_layer", "Début de la première couche ; vérification visuelle recommandée.")
                    prefs.edit().putBoolean("monitor_first_layer_alerted", true).apply()
                } else if (!isPrintingNow) {
                    prefs.edit().putBoolean("monitor_first_layer_alerted", false).apply()
                }
                if (isPrintingNow && progress != null && progress in 1..99) {
                    val previousProgress = prefs.getInt("monitor_progress_last", -1)
                    val changedAt = prefs.getLong("monitor_progress_changed_at", System.currentTimeMillis())
                    val now = System.currentTimeMillis()
                    if (previousProgress != progress) {
                        prefs.edit().putInt("monitor_progress_last", progress).putLong("monitor_progress_changed_at", now)
                            .putBoolean("monitor_stall_alerted", false).apply()
                    } else if (now - changedAt >= 10 * 60_000L && !prefs.getBoolean("monitor_stall_alerted", false)) {
                        showAlert("Progression possiblement bloquée", "La progression est restée à $progress % pendant au moins 10 minutes. Vérifie la caméra et l'imprimante avant toute action.", "alert_stalled")
                        PrinterHistory.recordEvent(prefs, "stalled", "Progression inchangée à $progress % pendant au moins 10 minutes.")
                        prefs.edit().putBoolean("monitor_stall_alerted", true).apply()
                    }
                } else {
                    prefs.edit().putInt("monitor_progress_last", -1).putLong("monitor_progress_changed_at", System.currentTimeMillis())
                        .putBoolean("monitor_stall_alerted", false).apply()
                }
                val nozzle = temperature(scope, "nozzle", "sensor.anycubic_kobra_x_nozzle_temperature")
                val bed = temperature(scope, "bed", "sensor.anycubic_kobra_x_bed_temperature")
                // Do not write telemetry or refresh the widget after the service has been stopped.
                if (!isCurrentMonitorScope(scope)) return@thread
                PrinterHistory.recordSample(prefs, progress, nozzle, bed)
                checkThermalAlerts(host, token, scope, nozzle, bed, isPrintingNow)
                if (!isCurrentMonitorScope(scope)) return@thread
                val summary = PrinterDashboardPresentation.monitorSummary(current, progress,
                    english = resources.configuration.locales[0].language.equals("en", true))
                KobraStatusWidget.updateWidgets(this, summary, progressDisplay)
                updateForeground(summary)
            } catch (e: Exception) {
                if (!isCurrentMonitorScope(scope)) return@thread
                val wasConnected = prefs.getBoolean("monitor_service_connected", false)
                if (wasConnected) {
                    showAlert("Connexion perdue", "Home Assistant ne répond plus. Vérifie le réseau.", "alert_connection")
                    PrinterHistory.recordEvent(prefs, "connection", "Connexion Home Assistant perdue.")
                }
                prefs.edit().putBoolean("monitor_service_connected", false)
                    .putBoolean("monitor_service_has_baseline", false).apply()
                KobraStatusWidget.updateWidgets(this, "Connexion Home Assistant indisponible", 0)
                updateForeground("Connexion Home Assistant indisponible")
            } finally {
                pollInFlight = false
                if (polling) handler.postDelayed(pollTask, POLL_INTERVAL)
            }
        }
    }


    private fun finishedState(normalized: String): Boolean =
        MonitorTransition.knownFinished(normalized)

    private fun checkThermalAlerts(host: String, token: String, scope: MonitorScope, nozzle: Float?, bed: Float?, isPrinting: Boolean) {
        if (!isPrinting || !isCurrentMonitorScope(scope)) return
        val now = System.currentTimeMillis()
        val printStartedAt = prefs.getLong("monitor_print_started_at", now)
        if (now - printStartedAt < 3 * 60_000L) return
        val threshold = prefs.getInt("thermal_anomaly_threshold", 15).coerceIn(5, 35).toFloat()
        fun checkAnomaly(label: String, actual: Float?, role: String, targetEntity: String, key: String) {
            if (!monitorPreference("thermal_anomaly_enabled", scope) || actual == null) return
            val target = temperature(scope, role, targetEntity) ?: return
            if (target < 35f || !isCurrentMonitorScope(scope)) return
            val outside = kotlin.math.abs(actual - target) >= threshold
            val last = prefs.getLong("thermal_anomaly_last_$key", 0L)
            if (outside && now - last >= 10 * 60_000L) {
                showAlert("Température anormale · $label", "Température mesurée : ${actual.toInt()} °C ; consigne : ${target.toInt()} °C. Vérifie l'imprimante et son capteur.", "alert_thermal")
                PrinterHistory.recordEvent(prefs, "thermal_anomaly", "$label : ${actual.toInt()} °C pour une consigne de ${target.toInt()} °C.")
                prefs.edit().putLong("thermal_anomaly_last_$key", now).apply()
            }
        }
        checkAnomaly("buse", nozzle, "nozzle_target", "number.anycubic_kobra_x_nozzle_target_temperature", "nozzle")
        checkAnomaly("plateau", bed, "bed_target", "number.anycubic_kobra_x_bed_target_temperature", "bed")
        if (monitorPreference("thermal_stability_enabled", scope)) {
            fun checkStability(label: String, value: Float?, key: String) {
                if (value == null) return
                val previous = prefs.getFloat("thermal_previous_$key", value)
                val previousAt = prefs.getLong("thermal_previous_at_$key", now)
                if (now - previousAt in 45_000L..90_000L && kotlin.math.abs(value - previous) >= 18f) {
                    val lastAlert = prefs.getLong("thermal_stability_alert_$key", 0L)
                    if (now - lastAlert >= 10 * 60_000L) {
                        showAlert("Variation thermique rapide · $label", "Variation d'au moins 18 °C en environ une minute. Vérifie le capteur et l'imprimante.", "alert_thermal")
                        PrinterHistory.recordEvent(prefs, "thermal_stability", "Variation rapide de température détectée sur $label.")
                        prefs.edit().putLong("thermal_stability_alert_$key", now).apply()
                    }
                }
                prefs.edit().putFloat("thermal_previous_$key", value).putLong("thermal_previous_at_$key", now).apply()
            }
            checkStability("buse", nozzle, "nozzle")
            checkStability("plateau", bed, "bed")
        }
    }

    private fun monitorCameraReady(scope: MonitorScope, entity: String): Boolean {
        if (!isCurrentMonitorScope(scope) || scope.target.legacy) return false
        val registry = HomeAssistantRegistry.read(client, scope.host, scope.token)
        val device = registry.devices.singleOrNull { it.id == scope.target.deviceId } ?: return false
        val camera = registry.entities.singleOrNull { it.id == entity } ?: return false
        if (!CameraAccessoryDiscovery.matchesRole(device, camera, "camera")) return false
        requireCurrentMonitorScope(scope)
        val observation = stateObject(entity, scope.host, scope.token, scope)
        return isCurrentMonitorScope(scope) && CameraAccessoryDiscovery.available("camera", observation)
    }

    private fun captureCameraEvent(host: String, token: String, scope: MonitorScope, event: String) {
        if (!isCurrentMonitorScope(scope)) return
        try {
            val entity = scope.target.entity("camera", prefs.getString("camera_entity", "camera.anycubic_kobra_x_camera").orEmpty().trim()) ?: return
            if (!entity.matches(Regex("^camera\\.[a-zA-Z0-9_]+$"))) return
            if (!monitorCameraReady(scope, entity)) return
            val request = Request.Builder().url("$host/api/camera_proxy/$entity")
                .header("Authorization", "Bearer $token").header("Accept", "image/*").get().build()
            val bytes = client.newCall(request).execute().use { response ->
                val data = response.body?.bytes() ?: ByteArray(0)
                if (!response.isSuccessful || data.isEmpty() || data.size > 12 * 1024 * 1024) return
                data
            }
            if (!isCurrentMonitorScope(scope)) return
            val directory = getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES) ?: filesDir
            if (!directory.exists() && !directory.mkdirs()) return
            val safe = scope.profile.replace(Regex("[^A-Za-z0-9_-]"), "_").take(48)
            val file = java.io.File(directory, "AnyControl_${safe}_event_${event}_${System.currentTimeMillis()}.jpg")
            file.writeBytes(bytes)
            PrinterHistory.recordEvent(prefs, "camera_capture", "Photo automatique enregistrée : ${file.name}.")
        } catch (_: Exception) {
            if (!isCurrentMonitorScope(scope)) return
            PrinterHistory.recordEvent(prefs, "camera_capture_failed", "La capture caméra automatique a échoué.")
        }
    }

    private fun coolDownPrinter(host: String, token: String, scope: MonitorScope) {
        if (!scope.target.legacy) return
        try {
            fun setTarget(entity: String) {
                requireCurrentMonitorScope(scope)
                if (!prefs.getBoolean("auto_cooldown_enabled", false)) throw IOException("Refroidissement automatique désactivé.")
                val body = JSONObject().put("entity_id", entity).put("value", 0)
                    .toString().toRequestBody("application/json; charset=utf-8".toMediaType())
                val request = Request.Builder().url("$host/api/services/number/set_value")
                    .header("Authorization", "Bearer $token").post(body).build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("Home Assistant ${response.code}")
                }
            }
            setTarget("number.anycubic_kobra_x_nozzle_target_temperature")
            setTarget("number.anycubic_kobra_x_bed_target_temperature")
            requireCurrentMonitorScope(scope)
            PrinterHistory.recordEvent(prefs, "auto_cooldown", "Consignes de buse et de plateau ramenées à 0 °C après la fin de l'impression.")
        } catch (e: Exception) {
            if (!isCurrentMonitorScope(scope)) return
            PrinterHistory.recordEvent(prefs, "auto_cooldown_failed", "Refroidissement automatique non confirmé : ${e.message}")
            showAlert("Refroidissement automatique non confirmé", "Home Assistant n'a pas confirmé la mise à 0 des consignes. Vérifie manuellement.", "alert_thermal")
        }
    }

    private fun checkMaintenanceAlerts() {
        val current = MaintenanceTracker.currentHours(prefs)
        for (task in MaintenanceTracker.tasks(prefs)) {
            val storageKey = MaintenanceTracker.alertStorageKey(prefs, task.id)
            val alert = MaintenanceTracker.alertFor(task, current)
            if (alert == null) {
                prefs.edit().remove(storageKey).apply()
                continue
            }
            val previous = prefs.getString(storageKey, "") ?: ""
            val notificationsEnabled = prefs.getBoolean(
                alertPreferenceStorageKey("alert_maintenance"),
                prefs.getBoolean("alert_maintenance", true)
            )
            if (previous != alert.state && notificationsEnabled && !isWithinQuietHours()) {
                showAlert(
                    if (alert.state == "upcoming") "Maintenance à prévoir" else "Maintenance à effectuer",
                    "${alert.title} · ${alert.message}",
                    "alert_maintenance"
                )
                PrinterHistory.recordEvent(prefs, "maintenance_reminder", "${alert.title} · ${alert.message}")
                prefs.edit().putString(storageKey, alert.state).apply()
            }
        }
    }

    private fun updateForeground(text: String) {
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("${prefs.getString("active_printer_profile", "Kobra X")} · surveillance active")
            .setContentText(text)
            .setOngoing(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
    }

    private fun isWithinQuietHours(): Boolean {
        if (!prefs.getBoolean("quiet_hours_enabled", false)) return false
        val start = prefs.getInt("quiet_hours_start", 22 * 60).coerceIn(0, 1439)
        val end = prefs.getInt("quiet_hours_end", 7 * 60).coerceIn(0, 1439)
        if (start == end) return true
        val now = java.util.Calendar.getInstance()
        val minute = now.get(java.util.Calendar.HOUR_OF_DAY) * 60 + now.get(java.util.Calendar.MINUTE)
        return if (start < end) minute >= start && minute < end else minute >= start || minute < end
    }

    private fun alertPreferenceStorageKey(baseKey: String): String {
        val printer = (prefs.getString("active_printer_profile", "Kobra X") ?: "Kobra X").trim().ifBlank { "Kobra X" }
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(printer.toByteArray(Charsets.UTF_8))
        val suffix = digest.take(8).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return "${baseKey}_printer_${suffix}"
    }

    private fun showAlert(title: String, text: String, preferenceKey: String? = null) {
        if (preferenceKey != null &&
            !prefs.getBoolean(alertPreferenceStorageKey(preferenceKey), prefs.getBoolean(preferenceKey, true))) return
        // Les anomalies imprimante restent prioritaires, même pendant la plage silencieuse.
        if (isWithinQuietHours() && preferenceKey != "alert_anomaly") return
        val manager = getSystemService(NotificationManager::class.java)
        val printerLabel = prefs.getString("active_printer_profile", "Kobra X")?.takeIf { it.isNotBlank() } ?: "Kobra X"
        val notification = Notification.Builder(this, ALERT_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("$printerLabel · $title")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build()
        val notificationId = if (preferenceKey != null) "${printerLabel}_${preferenceKey}".hashCode().and(0x7fffffff) else ALERT_ID
        manager.notify(notificationId, notification)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        polling = false
        handler.removeCallbacksAndMessages(null)
        if (::prefs.isInitialized) {
            prefs.edit().putBoolean("monitor_enabled", false).apply()
            showAlert("Surveillance arrêtée", "Android a atteint sa limite quotidienne pour ce service. Réactive la surveillance depuis l'application.")
        }
        stopSelf(startId)
    }

    override fun onDestroy() {
        polling = false
        client.dispatcher.cancelAll()
        localAiClient.dispatcher.cancelAll()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL = "kobra_monitor_background"
        private const val ALERT_CHANNEL = "kobra_monitor_alerts"
        private const val NOTIFICATION_ID = 7100
        private const val ALERT_ID = 7101
        private const val POLL_INTERVAL = 60_000L
    }
}
