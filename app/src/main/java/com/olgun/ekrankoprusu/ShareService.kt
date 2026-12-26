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
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

data class ShareState(
    val running: Boolean = false,
    val stopping: Boolean = false,
    val url: String = "",
    val pin: String = "",
    val viewers: Int = 0,
    val message: String = ""
)

class ShareService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val worker = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    @Volatile private var engine: NativeCapture? = null
    @Volatile private var direct: DirectFrames? = null
    @Volatile private var server: LanServer? = null
    @Volatile private var stopping = false
    private var started = false
    private var initialNetwork: LocalNetwork? = null
    private var lastNotification = ""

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
        started = true
        state = ShareState(running = true, message = "Paylaşım hazırlanıyor…")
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
                val capture = NativeCapture(this, permission, frames,
                    onStopped = { main.post { requestStop("Android ekran paylaşımını sonlandırdı.") } },
                    onResize = { width, height ->
                        if (!stopping) runCatching {
                            worker.execute {
                                if (!stopping) runCatching { engine?.resize(width, height) }
                                    .onFailure { main.post { requestStop("Görüntü boyutu güncellenemedi.") } }
                            }
                        }
                    },
                    onError = { message -> main.post { requestStop(message) } })
                engine = capture
                val screen = screenSize()
                capture.start(screen.first, screen.second)
                if (stopping) { frames.disable(); return@execute }
                val template = assets.open("viewer.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
                val crypto = assets.open("bridge-crypto.js").bufferedReader(Charsets.UTF_8).use { it.readText() }
                val html = template.replace("/*__BRIDGE_CRYPTO__*/", crypto.replace("</script", "<\\/script", ignoreCase = true))
                    .toByteArray(Charsets.UTF_8)
                val localServer = LanServer(network, pin, html, frames)
                server = localServer
                if (stopping) { localServer.close(); return@execute }
                localServer.start()
                main.post {
                    if (!stopping) {
                        state = ShareState(running = true, url = localServer.url, pin = pin,
                            message = "Paylaşım açık • PIN ile bağlantı bekleniyor (5 dk)")
                        notifyState("Paylaşım açık • PIN ile bağlantı bekleniyor")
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
            val capture = engine ?: return
            if (Build.VERSION.SDK_INT < 34) {
                val screen = screenSize()
                capture.resize(screen.first, screen.second)
            }
            if (direct?.idleExpired() == true) {
                main.post { requestStop("5 dakika bağlantı olmadığından paylaşım güvenlik için durduruldu.") }
                return
            }
            val authorized = direct?.hasAuthenticatedViewer() == true
            val count = direct?.viewerCount() ?: 0
            val ready = direct?.hasFrame() == true
            main.post {
                if (!stopping && state.running) {
                    val audio=if(direct?.media?.hasAudio()==true) " • Dahili ses" else " • Ses kapalı/izin yok"
                    val message = if (count > 0) "Canlı yayın$audio" else if (authorized) "Bilgisayar doğrulandı • Canlı yayın hazırlanıyor…" else if (ready) "Paylaşım açık • PIN ile yeniden bağlanabilirsiniz (5 dk)" else "Telefon ekranı hazırlanıyor…"
                    state = state.copy(viewers = count, message = message)
                    notifyState(if (authorized) "Bilgisayara ekran paylaşımı etkin" else "Paylaşım açık • Bağlantı bekleniyor (5 dk)")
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

    private fun notifyState(message:String) {
        if(lastNotification==message)return
        lastNotification=message
        runCatching {getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID,notification(message))}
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

    // Stop delivery immediately and release MediaProjection on its owner worker.
    private fun requestStop(message: String) {
        if (stopping) return
        stopping = true
        state = ShareState(running = true, stopping = true, message = "Paylaşım durduruluyor…")
        direct?.disable()
        server?.close()
        runCatching {
            worker.execute {
                server?.close(); server = null
                engine?.close(); engine = null
                direct?.close(); direct = null
                main.post {
                    state = ShareState(message = message)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }.onFailure {
            state = ShareState(message = message)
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
        private const val CHANNEL = "screen_share"
        private const val NOTIFICATION_ID = 8
        private const val TAG = "EkranKoprusu"
        @Volatile var state = ShareState()
            private set
    }
}
