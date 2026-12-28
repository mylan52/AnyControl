package fr.kobrax.remote

import android.app.Activity
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.*
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.ui.PlayerView
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/** A foreground-only viewer. All rendering is owned by this dialog. No snapshot polling. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class LiveCameraDialog(
    private val activity: Activity,
    private val name: String,
    private val credentials: HomeAssistantConnection.Credentials,
    private val entity: String,
    private val http: OkHttpClient,
    private val current: () -> Boolean,
    private val verify: () -> JSONObject,
    private val english: Boolean,
    private val onClosed: () -> Unit
) {
    private val session = LiveCameraSession()
    private val handler = Handler(Looper.getMainLooper())
    private val dialog = Dialog(activity)
    private var player: ExoPlayer? = null
    private var videoView: PlayerView? = null
    private val pendingFrame = AtomicBoolean(false)
    private val lastFrame = AtomicLong(0)
    private var firstFrame = false
    private var lastPosition = -1L
    private var started = 0L
    private var mode: LiveCamera.Mode? = null
    private var displayedBitmap: Bitmap? = null
    private val image = ImageView(activity).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
    private val status = TextView(activity).apply {
        setTextColor(Color.WHITE); gravity = Gravity.CENTER; textSize = 14f
        setPadding(12, 12, 12, 12); setBackgroundColor(0xB0000000.toInt())
    }
    private lateinit var frame: FrameLayout
    private fun t(fr: String, en: String) = if (english) en else fr
    private fun liveText() = if (mode == LiveCamera.Mode.HLS)
        t("● DIRECT · HLS (léger délai possible)", "● LIVE · HLS (slight delay possible)")
        else t("● DIRECT · MJPEG", "● LIVE · MJPEG")

    private val watchdog = object : Runnable {
        override fun run() {
            if (!session.active) return
            if (!current()) { close(); return }
            val now = SystemClock.elapsedRealtime()
            player?.let {
                val position = it.currentPosition
                if (firstFrame && it.isPlaying && position != lastPosition) {
                    lastFrame.set(now); lastPosition = position
                }
            }
            val last = lastFrame.get()
            if ((last == 0L && now - started > 65_000L) || (last != 0L && now - last > 25_000L)) {
                fail(t("Flux interrompu ou sans nouvelle image.", "Stream interrupted or no new image."))
                return
            }
            handler.postDelayed(this, 500L)
        }
    }

    fun show() {
        frame = FrameLayout(activity).apply {
            setBackgroundColor(Color.BLACK)
            addView(image, FrameLayout.LayoutParams(-1, -1))
        }
        frame.addView(status, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        val close = TextView(activity).apply {
            text = "×"; textSize = 30f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            contentDescription = t("Fermer le direct", "Close live view")
            setBackgroundColor(0xBB222222.toInt()); setOnClickListener { close() }
        }
        val dp = (48 * activity.resources.displayMetrics.density).toInt()
        frame.addView(close, FrameLayout.LayoutParams(dp, dp, Gravity.TOP or Gravity.END))
        status.text = t("Connexion au direct… ", "Connecting to live video… ") + name
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(frame)
        dialog.setOnDismissListener { dispose(); onClosed() }
        dialog.show()
        dialog.window?.apply {
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            setBackgroundDrawableResource(android.R.color.black)
            addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        started = SystemClock.elapsedRealtime()
        handler.post(watchdog)
        thread(name = "camera-live") {
            try {
                session.requireActive()
                val state = verify()
                session.requireActive()
                if (!current()) throw IOException("Profil modifié.")
                when (LiveCamera.mode(state)) {
                    LiveCamera.Mode.HLS -> {
                        val scope = LiveCamera.hlsScope(session, http, credentials, entity)
                        val client = scope.client(session, http)
                        activity.runOnUiThread {
                            if (!session.active || !current()) { close(); return@runOnUiThread }
                            playHls(scope, client)
                        }
                    }
                    LiveCamera.Mode.MJPEG -> {
                        activity.runOnUiThread { if (session.active) mode = LiveCamera.Mode.MJPEG }
                        LiveCamera.mjpeg(session, http, credentials, entity) { bytes ->
                            if (!current()) throw IOException("Profil modifié.")
                            // Keep at most one frame awaiting rendering, never accumulate the stream in memory.
                            if (pendingFrame.compareAndSet(false, true)) {
                                val bitmap = decode(bytes)
                                if (bitmap == null) {
                                    pendingFrame.set(false)
                                    throw IOException("Image vidéo illisible.")
                                }
                                activity.runOnUiThread {
                                    pendingFrame.set(false)
                                    if (!session.active || !current()) { bitmap.recycle(); return@runOnUiThread }
                                    image.setImageBitmap(bitmap)
                                    displayedBitmap?.recycle(); displayedBitmap = bitmap
                                    lastFrame.set(SystemClock.elapsedRealtime())
                                    status.text = liveText() + " · " + name
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                activity.runOnUiThread {
                    if (session.active) fail(t("Direct indisponible. Vérifie la caméra et Home Assistant, puis réessaie.",
                        "Live video unavailable. Check the camera and Home Assistant, then try again."))
                }
            }
        }
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (opts.outWidth !in 1..8192 || opts.outHeight !in 1..8192) return null
        opts.inSampleSize = 1
        while (opts.outWidth / opts.inSampleSize > 1920 || opts.outHeight / opts.inSampleSize > 1080) opts.inSampleSize *= 2
        opts.inJustDecodeBounds = false
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun playHls(scope: LiveCamera.HlsScope, http: OkHttpClient) {
        try {
            mode = LiveCamera.Mode.HLS
            val factory = OkHttpDataSource.Factory(http)
            val source = HlsMediaSource.Factory(factory).createMediaSource(
                MediaItem.Builder().setUri(scope.url.toString()).setMimeType(MimeTypes.APPLICATION_M3U8).build())
            val exo = ExoPlayer.Builder(activity).build().also { player = it }
            val view = PlayerView(activity).apply {
                useController = false
                player = exo
                setShutterBackgroundColor(Color.BLACK)
            }
            videoView = view
            frame.addView(view, 0, FrameLayout.LayoutParams(-1, -1))
            image.visibility = View.GONE
            exo.volume = 0f
            exo.addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    if (!session.active || !current()) { close(); return }
                    firstFrame = true
                    lastFrame.set(SystemClock.elapsedRealtime())
                    status.text = liveText() + " · " + name
                }
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (!session.active) return
                    status.text = if (isPlaying && firstFrame) liveText() + " · " + name
                        else t("Chargement du flux HLS…", "Buffering HLS video…")
                }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED && session.active)
                        fail(t("Flux terminé.", "Stream ended."))
                }
                override fun onPlayerError(error: PlaybackException) {
                    if (session.active) fail(t("Flux HLS indisponible. Réessaie depuis le menu caméra.", "HLS stream unavailable. Try again from the camera menu."))
                }
            })
            status.text = t("Chargement du flux HLS…", "Buffering HLS video…")
            exo.setMediaSource(source)
            exo.prepare()
            exo.play()
        } catch (_: Exception) { fail(t("Lecteur vidéo indisponible.", "Video player unavailable.")) }
    }

    private fun fail(reason: String) {
        dispose()
        status.text = reason + "\n" + t("L’instantané manuel reste disponible dans le menu.", "Manual snapshot remains available in the menu.")
    }
    private fun dispose() {
        session.close()
        handler.removeCallbacks(watchdog)
        videoView?.player = null
        player?.release(); player = null
        videoView?.visibility = View.GONE
        videoView = null
        image.setImageDrawable(null)
        displayedBitmap?.recycle(); displayedBitmap = null
    }
    fun close() {
        dispose()
        if (dialog.isShowing) dialog.dismiss()
    }
}
