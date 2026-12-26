package com.streambox.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * Foreground service that keeps playback alive with the screen off or the app in the background.
 * It holds a CPU wake lock and a Wi-Fi lock, takes audio focus, and shows the notification
 * with a Disconnect button. The actual streaming is done by [StreamEngine].
 */
class StreamService : Service() {

    companion object {
        private const val ACTION_CONNECT = "com.streambox.audio.CONNECT"
        private const val ACTION_STOP = "com.streambox.audio.STOP"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_HOST = "host"
        private const val EXTRA_PORT = "port"
        private const val CHANNEL_ID = "streaming"
        private const val NOTIFICATION_ID = 1

        fun connect(ctx: Context, device: Device) {
            val i = Intent(ctx, StreamService::class.java)
                .setAction(ACTION_CONNECT)
                .putExtra(EXTRA_NAME, device.name)
                .putExtra(EXTRA_HOST, device.host)
                .putExtra(EXTRA_PORT, device.port)
            ctx.startForegroundService(i)
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, StreamService::class.java))
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLocks: List<WifiManager.WifiLock> = emptyList()
    private var focusRequest: AudioFocusRequest? = null
    private var lastPhase: Phase? = null
    private var lastDevice: Device? = null

    private val engineListener: (EngineState) -> Unit = { s -> onEngineState(s) }

    // Phone calls and alarms mute or duck the stream. A permanent focus loss (another music app
    // starting) is ignored on purpose: the user asked to hear their PC.
    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> StreamEngine.setFocusFactor(0f)
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> StreamEngine.setFocusFactor(0.25f)
            AudioManager.AUDIOFOCUS_GAIN -> StreamEngine.setFocusFactor(1f)
            else -> Unit
        }
    }

    override fun onCreate() {
        super.onCreate()
        StreamEngine.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Streaming", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CONNECT) {
            val device = Device(
                intent.getStringExtra(EXTRA_NAME) ?: "PC",
                intent.getStringExtra(EXTRA_HOST) ?: "",
                intent.getIntExtra(EXTRA_PORT, Protocol.DEFAULT_CONTROL_PORT)
            )
            val n = buildNotification("Connecting to ${device.name}…")
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIFICATION_ID, n)
            }

            acquireLocks()
            requestFocus()
            StreamEngine.setFocusFactor(1f)
            StreamEngine.addListener(engineListener)
            StreamEngine.connect(device)
        } else {
            stopSelf() // ACTION_STOP from the notification, or a stray start
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        StreamEngine.removeListener(engineListener)
        StreamEngine.disconnect()
        releaseLocks()
        abandonFocus()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---- notification ----

    private fun onEngineState(s: EngineState) {
        if (s.phase == Phase.IDLE) {
            stopSelf()
            return
        }
        // Stats change twice a second; only touch the notification when its text would change.
        if (s.phase == lastPhase && s.device == lastDevice) return
        lastPhase = s.phase
        lastDevice = s.device

        val name = s.device?.name ?: "PC"
        val text = when (s.phase) {
            Phase.CONNECTING -> "Connecting to $name…"
            Phase.BUFFERING -> "Buffering audio from $name…"
            Phase.STREAMING -> "Playing audio from $name"
            Phase.RECONNECTING -> "Connection lost. Reconnecting to $name…"
            Phase.IDLE -> return
        }
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, StreamService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("StreamBox Audio")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                    "Disconnect",
                    stop
                ).build()
            )
            .build()
    }

    // ---- locks and audio focus ----

    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "streambox:stream").apply {
                setReferenceCounted(false)
                acquire(12 * 60 * 60 * 1000L)
            }
        }
        if (wifiLocks.isEmpty()) {
            // Low-latency mode stops Wi-Fi power saving while the app is in front; high-perf covers the background.
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val locks = ArrayList<WifiManager.WifiLock>()
            if (Build.VERSION.SDK_INT >= 29) {
                locks += wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "streambox:wifi-ll")
            }
            locks += wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "streambox:wifi-hp")
            locks.forEach {
                it.setReferenceCounted(false)
                it.acquire()
            }
            wifiLocks = locks
        }
    }

    private fun releaseLocks() {
        try { wakeLock?.takeIf { it.isHeld }?.release() } catch (e: Exception) { }
        wifiLocks.forEach { try { if (it.isHeld) it.release() } catch (e: Exception) { } }
        wakeLock = null
        wifiLocks = emptyList()
    }

    private fun requestFocus() {
        if (focusRequest != null) return
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setOnAudioFocusChangeListener(focusListener)
            .build()
        am.requestAudioFocus(req)
        focusRequest = req
    }

    private fun abandonFocus() {
        val req = focusRequest ?: return
        (getSystemService(Context.AUDIO_SERVICE) as AudioManager).abandonAudioFocusRequest(req)
        focusRequest = null
    }
}
