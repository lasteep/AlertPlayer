package ua.lasteep.alertplayer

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
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Фоновая служба: играет музыку, раз в 15 секунд проверяет тревогу,
 * на начало и конец тревоги делает объявления.
 */
class AlertService : Service() {

    companion object {
        const val ACTION_START = "start"
        const val ACTION_PLAY = "play"
        const val ACTION_PAUSE = "pause"
        const val ACTION_NEXT = "next"
        const val ACTION_TEST_START = "test_start"
        const val ACTION_TEST_END = "test_end"
        const val ACTION_RELOAD_MUSIC = "reload_music"
        const val ACTION_RESHUFFLE = "reshuffle"
        const val ACTION_VOLUME = "volume"
        const val ACTION_RELOAD_REGION = "reload_region"
        const val ACTION_CHECK_NOW = "check_now"
        const val ACTION_SETTINGS = "settings"
        const val ACTION_EXIT = "exit"

        private const val CHANNEL = "status"
        private const val NOTIF_ID = 1

        private const val POLL_MS = 15_000L          // обычная проверка
        private const val CONFIRM_POLL_MS = 5_000L   // перепроверка при смене статуса
        private const val OFFLINE_POLL_MS = 10_000L  // повтор при обрыве связи
        private const val OFFLINE_SHOW_MS = 60_000L  // через сколько показывать «нет связи» в уведомлении
        private const val CONFIRMATIONS = 2          // сколько одинаковых ответов подряд нужно

        fun send(ctx: Context, action: String) {
            val i = Intent(ctx, AlertService::class.java).setAction(action)
            try {
                ctx.startForegroundService(i)
            } catch (e: Exception) {
                Log.e("AlertService", "cannot start service", e)
            }
        }
    }

    private val tag = "AlertService"
    private lateinit var prefs: Prefs
    private lateinit var player: MusicPlayer
    private lateinit var announcer: Announcer

    private val main = Handler(Looper.getMainLooper())
    private lateinit var netThread: HandlerThread
    private lateinit var net: Handler

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var focusRequest: AudioFocusRequest? = null

    private var alertActive = false
    private var differentCount = 0
    private var pendingAnnouncements = 0
    private var lastNotifKey = ""

    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

    private val pollTask = Runnable { doPoll() }

    private val repeatTask = object : Runnable {
        override fun run() {
            if (alertActive) {
                startAnnouncement(Announcer.Kind.START)
                scheduleRepeat()
            }
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            player.savePosition()
            enforceSilence()
            updateNotification()
            main.postDelayed(this, 10_000L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        createChannel()
        val first = buildNotification("Музыка + Тревога", "Запуск…")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIF_ID, first)
        }
        Status.serviceRunning = true
        acquireLocks()

        player = MusicPlayer(this, prefs)
        player.onStateChanged = { updateNotification() }
        player.onPlaylistEnded = {
            prefs.userWantsMusic = false
            updateNotification()
        }
        announcer = Announcer(this, prefs)
        announcer.init()

        // Восстанавливаем последнее известное состояние тревоги (на случай перезапуска).
        // Если сохранённого состояния нет, считаем, что тревоги нет: тогда уже идущая
        // тревога будет объявлена как обычно.
        if (prefs.regionId != null && prefs.savedAlertRegion == prefs.regionId) {
            alertActive = prefs.savedAlertActive
            Status.alertSince = prefs.savedAlertSince
        }
        Status.alertActive = alertActive
        Status.alertKnown = false
        Status.offlineSince = 0L
        if (alertActive) scheduleRepeat()

        netThread = HandlerThread("alerts")
        netThread.start()
        net = Handler(netThread.looper)

        player.loadFolder { updateMusic() }
        schedulePoll(0)
        main.postDelayed(tick, 10_000L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY -> {
                prefs.userWantsMusic = true
                updateMusic()
            }
            ACTION_PAUSE -> {
                prefs.userWantsMusic = false
                updateMusic()
            }
            ACTION_NEXT -> player.next()
            ACTION_TEST_START -> startAnnouncement(Announcer.Kind.START)
            ACTION_TEST_END -> startAnnouncement(Announcer.Kind.END)
            ACTION_RELOAD_MUSIC -> player.loadFolder { updateMusic() }
            ACTION_RESHUFFLE -> player.reorder()
            ACTION_VOLUME -> player.applyVolume()
            ACTION_RELOAD_REGION -> {
                // Новый регион: сравниваем с текущим состоянием. Если в новом регионе
                // тревога (или наоборот её нет), объявление прозвучит как обычно.
                differentCount = 0
                Status.alertKnown = false
                Status.confirming = false
                Status.checking = true
                schedulePoll(0)
            }
            ACTION_SETTINGS -> {
                // Новые настройки тревоги: пересчитать музыку и интервал повтора
                if (alertActive) scheduleRepeat()
                updateMusic()
            }
            ACTION_CHECK_NOW -> {
                Status.checking = true
                schedulePoll(0)
            }
            ACTION_EXIT -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        updateNotification()
        return START_STICKY
    }

    override fun onDestroy() {
        Status.serviceRunning = false
        main.removeCallbacksAndMessages(null)
        try {
            net.removeCallbacksAndMessages(null)
            netThread.quitSafely()
        } catch (e: Exception) {
            Log.w(tag, "net thread stop failed", e)
        }
        player.release()
        announcer.release()
        abandonFocus()
        try {
            wakeLock?.release()
            wifiLock?.release()
        } catch (e: Exception) {
            Log.w(tag, "lock release failed", e)
        }
        super.onDestroy()
    }

    // ================= Проверка тревоги =================

    private fun schedulePoll(delay: Long) {
        net.removeCallbacks(pollTask)
        net.postDelayed(pollTask, delay)
    }

    /** Выполняется в фоновом потоке. */
    private fun doPoll() {
        val region = prefs.regionId
        if (region == null) {
            main.post { updateNotification() }
            net.postDelayed(pollTask, POLL_MS)
            return
        }
        val result: Boolean? = try {
            AlertApi.isAirAlertActive(region)
        } catch (e: Exception) {
            Log.w(tag, "poll failed: ${e.message}")
            null
        }
        main.post { onPollResult(region, result) }
    }

    private fun onPollResult(region: String, active: Boolean?) {
        if (region != prefs.regionId) return // регион сменили, пока шёл запрос
        val now = System.currentTimeMillis()
        Status.checking = false

        if (active == null) {
            // Нет связи. Ничего не объявляем и НЕ меняем состояние — просто пробуем снова.
            if (Status.offlineSince == 0L) Status.offlineSince = now
            schedulePoll(OFFLINE_POLL_MS)
            updateNotification()
            return
        }

        Status.offlineSince = 0L
        Status.lastCheckOk = now

        if (active != alertActive) {
            differentCount++
            if (differentCount >= CONFIRMATIONS) {
                differentCount = 0
                setAlert(active, now, announce = true)
            }
        } else {
            differentCount = 0
        }
        if (differentCount == 0) Status.alertKnown = true
        Status.confirming = differentCount > 0

        schedulePoll(if (differentCount > 0) CONFIRM_POLL_MS else POLL_MS)
        updateNotification()
    }

    private fun setAlert(active: Boolean, now: Long, announce: Boolean) {
        alertActive = active
        Status.alertActive = active
        Status.alertKnown = true
        Status.alertSince = now
        prefs.savedAlertActive = active
        prefs.savedAlertRegion = prefs.regionId
        prefs.savedAlertSince = now

        if (active) scheduleRepeat() else main.removeCallbacks(repeatTask)

        if (announce) {
            startAnnouncement(if (active) Announcer.Kind.START else Announcer.Kind.END)
        } else {
            updateMusic()
        }
    }

    private fun scheduleRepeat() {
        main.removeCallbacks(repeatTask)
        val minutes = prefs.repeatAnnounceMinutes
        if (minutes > 0) main.postDelayed(repeatTask, minutes * 60_000L)
    }

    // ================= Объявления и музыка =================

    private fun startAnnouncement(kind: Announcer.Kind) {
        pendingAnnouncements++
        Status.announcing = true
        updateNotification()
        player.fadeOutAndPause {
            announcer.announce(kind) {
                pendingAnnouncements--
                if (pendingAnnouncements <= 0) {
                    pendingAnnouncements = 0
                    Status.announcing = false
                    updateMusic()
                }
                updateNotification()
            }
        }
    }

    private fun musicAllowed(): Boolean {
        val silencedByAlert = alertActive && !prefs.keepMusicDuringAlert
        return prefs.userWantsMusic && pendingAnnouncements == 0 && !silencedByAlert
    }

    /** Подстраховка: раз в 10 с проверяем, что музыка не играет, когда должна молчать. */
    private fun enforceSilence() {
        if (!musicAllowed() && player.isPlayingNow) {
            Log.w(tag, "music was playing while it should be silent — pausing")
            player.fadeOutAndPause { }
        }
    }

    /** Решает, должна ли сейчас играть музыка, и включает/выключает её. */
    private fun updateMusic() {
        if (musicAllowed() && player.hasTracks) {
            requestFocus()
            player.play()
        } else {
            player.fadeOutAndPause { }
        }
        updateNotification()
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
            .setOnAudioFocusChangeListener { change -> Log.i(tag, "audio focus: $change") }
            .build()
        am.requestAudioFocus(req)
        focusRequest = req
    }

    private fun abandonFocus() {
        val req = focusRequest ?: return
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.abandonAudioFocusRequest(req)
        focusRequest = null
    }

    // ================= Блокировки сна =================

    private fun acquireLocks() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AlertPlayer:service").apply {
                setReferenceCounted(false)
                acquire()
            }
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            val mode = WifiManager.WIFI_MODE_FULL_HIGH_PERF
            wifiLock = wm.createWifiLock(mode, "AlertPlayer:wifi").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Exception) {
            Log.e(tag, "locks failed", e)
        }
    }

    // ================= Уведомление =================

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val ch = NotificationChannel(CHANNEL, "Состояние", NotificationManager.IMPORTANCE_LOW)
        ch.setShowBadge(false)
        ch.setSound(null, null)
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(title: String, text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val wants = try {
            prefs.userWantsMusic
        } catch (e: Exception) {
            false
        }
        val toggleAction = if (wants) ACTION_PAUSE else ACTION_PLAY
        val toggle = PendingIntent.getForegroundService(
            this, 1, Intent(this, AlertService::class.java).setAction(toggleAction),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val action = Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_notif),
            if (wants) "Пауза" else "Играть",
            toggle
        ).build()
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .addAction(action)
            .build()
    }

    private fun updateNotification() {
        if (!::player.isInitialized) return
        val now = System.currentTimeMillis()
        val title = when {
            prefs.regionId == null -> "Регион не выбран"
            !Status.alertKnown -> "Проверяю тревогу…"
            Status.alertActive -> "🚨 Тревога с ${timeFmt.format(Date(Status.alertSince))}"
            else -> "✅ Тревоги нет"
        }
        val lines = ArrayList<String>()
        if (Status.announcing) lines.add("📢 Идёт объявление")
        if (Status.trackCount == 0) {
            lines.add("Музыка не выбрана")
        } else if (prefs.userWantsMusic) {
            val silenced = Status.alertActive && !prefs.keepMusicDuringAlert
            lines.add(if (silenced) "⏸ Музыка ждёт отбоя" else "♪ ${Status.trackName ?: ""}")
        } else {
            lines.add("⏸ Музыка на паузе")
        }
        val off = Status.offlineSince
        if (off > 0 && now - off >= OFFLINE_SHOW_MS) {
            lines.add("⚠ Нет связи с сервером тревог с ${timeFmt.format(Date(off))}")
        }
        val text = lines.joinToString("\n")
        val key = title + "|" + text + "|" + prefs.userWantsMusic
        if (key == lastNotifKey) return
        lastNotifKey = key
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(title, text))
    }
}
