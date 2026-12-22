package com.kj.signalduo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * "Ride mode": a silent banner in the notification panel headed "Jio 4G works best now".
 * No pop-ups, sound or vibration while riding; pull down the panel when it's safe to look.
 */
class RideService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var nm: NotificationManager

    /** What the banner says; the notification is only re-posted when this changes. */
    private data class Banner(val title: String, val text: String, val details: String)

    override fun onCreate() {
        super.onCreate()
        nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Ride mode", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Silent banner: which SIM works best right now"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
        )
        startForeground(ID, build(Banner("Reading signal…", "", "")), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        RideGuard.locked {
            running.value = true
            Prefs.setRide(this, true)   // also covers a restart after Android killed us
            Alerts.clear(this)          // no leftover office alert during the ride
        }
        scope.launch {
            while (isActive) { Prefs.beat(this@RideService); delay(60_000) } // "ride still alive"
        }
        // Rest while Wi-Fi is up (stop listening to the SIMs); come to life when Wi-Fi is off or down.
        scope.launch {
            Wifi.upFlow(this@RideService).collect { up ->
                wifiUp.value = up
                if (up && listening) { Monitor.stop(); listening = false }
                if (!up && !listening) { Monitor.start(this@RideService); listening = true }
            }
        }
        scope.launch {
            combine(Monitor.sims, Monitor.best, Monitor.switchTo, wifiUp) { a, b, c, w ->
                if (w) Banner("On Wi-Fi: Watchtower is resting", "It wakes up when Wi-Fi is off or down.", "")
                else banner(a, b, c)
            }
                .distinctUntilChanged()
                .conflate()
                .collect { b ->
                    nm.notify(ID, build(b))
                    delay(2_000) // at most one update every 2 s
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) stopSelf()
        return START_STICKY
    }

    private val wifiUp = MutableStateFlow(false)
    private var listening = false

    override fun onDestroy() {
        scope.cancel()
        if (listening) { Monitor.stop(); listening = false }
        RideGuard.locked {
            running.value = false
            Prefs.setRide(this, false)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun banner(sims: List<SimState>, best: SimState?, switchTo: SimState?): Banner {
        if (sims.isEmpty()) return Banner("Reading signal…", "", "")
        val dataSim = sims.firstOrNull { it.isData }
        val text = when {
            switchTo != null && dataSim != null -> "Data is on ${dataSim.carrier}. Switch when you've stopped."
            best != null && best.subId == dataSim?.subId -> "Your data is already on it."
            else -> ""
        }
        val details = sims.joinToString("\n") { s ->
            val l = s.lte?.rsrp?.let { "4G $it" } ?: "4G –"
            val n = s.nr?.rsrp?.takeIf { s.nrActive != false }?.let { "5G $it" } ?: "5G –"
            "${s.carrier}${if (s.isData) " (data)" else ""}: $l · $n dBm · ${Score.word(s.score)}"
        }
        return Banner(headline(best), text, details)
    }

    private fun build(b: Banner): Notification {
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopPi = PendingIntent.getService(
            this, 2, Intent(this, RideService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_signal)
            .setContentTitle(b.title)
            .setContentText(b.text)
            .setStyle(Notification.BigTextStyle().bigText(listOf(b.text, b.details).filter { it.isNotBlank() }.joinToString("\n")))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            // Public on purpose: the lock screen is where a glance at a stop is safest. Shows carrier + dBm only.
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop ride mode", stopPi).build())
            .build()
    }

    companion object {
        private const val CHANNEL = "ride"
        private const val ID = 1
        private const val ACTION_STOP = "stop"
        val running = MutableStateFlow(false)

        /** Mark ride mode on (and clear office alerts) BEFORE the service starts, under the shared lock. */
        fun start(ctx: Context): Boolean {
            RideGuard.locked {
                Prefs.setRide(ctx, true)
                Alerts.clear(ctx)
            }
            return try {
                ctx.startForegroundService(Intent(ctx, RideService::class.java))
                true
            } catch (e: Exception) { // e.g. Android refused the start right now
                Prefs.setRide(ctx, false)
                false
            }
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, RideService::class.java))
        }
    }
}
