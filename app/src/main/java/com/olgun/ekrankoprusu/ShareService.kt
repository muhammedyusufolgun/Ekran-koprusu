package com.olgun.ekrankoprusu

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.WindowManager
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

data class ShareState(
    val running: Boolean = false,
    val stopping: Boolean = false,
    val url: String = "",
    val pin: String = "",
    val viewers: Int = 0,
    val quality: Int = 720,
    val message: String = ""
)

class ShareService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val worker = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    @Volatile private var engine: RtcEngine? = null
    @Volatile private var direct: DirectFrames? = null
    @Volatile private var server: LanServer? = null
    @Volatile private var stopping = false
    private var started = false
    private var initialNetwork: LocalNetwork? = null
    private var selectedQuality = 720

    override fun onBind(intent: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            requestStop("Paylaşım durduruldu.")
            return START_NOT_STICKY
        }
        if (started || stopping) return START_NOT_STICKY
        if (intent?.action != ACTION_START) { stopSelf(); return START_NOT_STICKY }
        val permission = if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra(EXTRA_PROJECTION, Intent::class.java)
        else intent.getParcelableExtra<Intent>(EXTRA_PROJECTION)
        if (permission == null) { state = ShareState(message = "Ekran paylaşımı izni yok."); stopSelf(); return START_NOT_STICKY }
        selectedQuality = intent.getIntExtra(EXTRA_QUALITY, 720).let { if (it in listOf(480, 720, 1080)) it else 720 }
        started = true
        state = ShareState(running = true, quality = selectedQuality, message = "Paylaşım hazırlanıyor…")
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Ekran paylaşımı", NotificationManager.IMPORTANCE_LOW))
            val notification = notification("Ekran paylaşımı hazırlanıyor")
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else startForeground(NOTIFICATION_ID, notification)
        } catch (e: Exception) {
            Log.w(TAG, "Foreground service could not start", e)
            requestStop("Ekran paylaşımı başlatılamadı. İzni kontrol edin.")
            return START_NOT_STICKY
        }
        worker.execute {
            try {
                if (stopping) return@execute
                val network = LocalNetwork.find(this) ?: throw BridgeException(503, "Wi-Fi bağlantısı bulunamadı.")
                initialNetwork = network
                val pin = String.format(Locale.US, "%08d", SecureRandom().nextInt(100_000_000))
                val frames = DirectFrames()
                direct = frames
                val rtc = RtcEngine(this, permission, selectedQuality,
                    onProjectionStopped = { main.post { requestStop("Android ekran paylaşımını sonlandırdı.") } },
                    onCaptureResize = { width, height ->
                        if (!stopping) runCatching {
                            worker.execute {
                                if (!stopping) runCatching { engine?.resize(width, height) }
                                    .onFailure { main.post { requestStop("Görüntü boyutu güncellenemedi.") } }
                            }
                        }
                    }, direct = frames)
                engine = rtc
                val screen = screenSize()
                rtc.start(screen.first, screen.second)
                if (stopping) { rtc.disableVideo(); return@execute }
                val html = assets.open("viewer.html").use { it.readBytes() }
                val cryptoScript = assets.open("bridge-crypto.js").use { it.readBytes() }
                val localServer = LanServer(network, pin, html, cryptoScript, frames, onOffer = { sdp ->
                    if (stopping) throw BridgeException(503, "Paylaşım sonlandırıldı.")
                    val future = worker.submit(Callable {
                        if (stopping) throw BridgeException(503, "Paylaşım sonlandırıldı.")
                        rtc.offer(sdp)
                    })
                    try { future.get(28, TimeUnit.SECONDS) }
                    catch (e: ExecutionException) { throw (e.cause as? BridgeException ?: BridgeException(503, "Bağlantı kurulamadı.")) }
                    catch (_: TimeoutException) { future.cancel(true); throw BridgeException(503, "Bağlantı zaman aşımına uğradı.") }
                    catch (_: InterruptedException) { future.cancel(true); throw BridgeException(503, "Paylaşım sonlandırıldı.") }
                }, onLeave = { id ->
                    if (!stopping) runCatching { worker.execute { if (!stopping) rtc.remove(id) } }
                })
                server = localServer
                if (stopping) { localServer.close(); return@execute }
                localServer.start()
                main.post {
                    if (!stopping) {
                        state = ShareState(running = true, url = localServer.url, pin = pin, quality = selectedQuality,
                            message = "Tarayıcı bağlantısı bekleniyor")
                        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID,
                            notification("Bilgisayar tarayıcısında ${localServer.url}")) }
                    }
                }
                worker.scheduleWithFixedDelay({ tick() }, 1, 1, TimeUnit.SECONDS)
            } catch (e: Exception) {
                Log.e(TAG, "Screen sharing setup failed", e)
                val message = if (e is BridgeException) e.message.orEmpty() else "Paylaşım başlatılamadı. Wi-Fi ve ekran iznini kontrol edin."
                main.post { requestStop(message) }
            }
        }
        return START_NOT_STICKY
    }

    private fun tick() {
        if (stopping) return
        try {
            if (LocalNetwork.find(this) != initialNetwork) {
                main.post { requestStop("Wi-Fi bağlantısı değişti. Paylaşımı tekrar başlatın.") }
                return
            }
            val rtc = engine ?: return
            if (Build.VERSION.SDK_INT < 34) {
                val screen = screenSize()
                rtc.resize(screen.first, screen.second)
            }
            rtc.prune()
            direct?.prune()
            val count = rtc.viewerCount() + (direct?.viewerCount() ?: 0)
            main.post {
                if (!stopping && state.running) {
                    state = state.copy(viewers = count, message = if (count > 0) "Ekran canlı olarak paylaşılıyor" else "Tarayıcı bağlantısı bekleniyor")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Sharing monitoring failed", e)
            main.post { requestStop("Ekran paylaşımı sonlandırıldı.") }
        }
    }

    @Suppress("DEPRECATION")
    private fun screenSize(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= 30) {
            runCatching { getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds }.getOrNull()?.let {
                if (it.width() > 0 && it.height() > 0) return it.width() to it.height()
            }
        }
        val metrics = DisplayMetrics()
        getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)?.getRealMetrics(metrics)
        return metrics.widthPixels.coerceAtLeast(2) to metrics.heightPixels.coerceAtLeast(2)
    }

    private fun notification(message: String): Notification {
        val activity = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, ShareService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setContentTitle("Ekran Köprüsü")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.ic_menu_share)
            .setContentIntent(activity)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "Durdur", stop).build())
            .build()
    }

    // Always invoked on the main thread. Disable the existing video track and close HTTP immediately;
    // release WebRTC on its owner worker, after any in-flight signaling callback.
    private fun requestStop(message: String) {
        if (stopping) return
        stopping = true
        state = ShareState(running = true, stopping = true, quality = selectedQuality, message = "Paylaşım durduruluyor…")
        engine?.disableVideo()
        direct?.disable()
        server?.close()
        runCatching {
            worker.execute {
                server?.close(); server = null
                engine?.close(); engine = null
                direct?.close(); direct = null
                main.post {
                    state = ShareState(quality = selectedQuality, message = message)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }.onFailure {
            state = ShareState(quality = selectedQuality, message = message)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        worker.shutdown()
    }

    override fun onTaskRemoved(rootIntent: Intent?) { requestStop("Paylaşım durduruldu."); super.onTaskRemoved(rootIntent) }
    override fun onDestroy() {
        if (!stopping) requestStop("Paylaşım sonlandırıldı.")
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.olgun.ekrankoprusu.START"
        const val ACTION_STOP = "com.olgun.ekrankoprusu.STOP"
        const val EXTRA_PROJECTION = "projection"
        const val EXTRA_QUALITY = "quality"
        private const val CHANNEL = "screen_share"
        private const val NOTIFICATION_ID = 8
        private const val TAG = "EkranKoprusu"
        @Volatile var state = ShareState()
            private set
    }
}
