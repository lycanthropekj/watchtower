package com.kj.signalduo

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.provider.Settings
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Settings kept on the phone. commit() (not apply) for the ride flags so they survive a crash. */
object Prefs {
    private fun p(ctx: Context) = ctx.getSharedPreferences("watchtower", Context.MODE_PRIVATE)
    fun background(ctx: Context) = p(ctx).getBoolean("background", true)
    fun setBackground(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("background", on).commit()
    fun alerted(ctx: Context): Int? = p(ctx).getInt("alerted", -1).takeIf { it >= 0 }
    fun setAlerted(ctx: Context, subId: Int?) = p(ctx).edit().putInt("alerted", subId ?: -1).commit()

    fun rideOn(ctx: Context) = p(ctx).getBoolean("rideOn", false)
    fun rideBeat(ctx: Context) = p(ctx).getLong("rideBeat", 0L)         // elapsedRealtime
    fun rideBeatWall(ctx: Context) = p(ctx).getLong("rideBeatWall", 0L) // wall clock (survives reboot)
    fun setRide(ctx: Context, on: Boolean) = stamp(p(ctx).edit().putBoolean("rideOn", on)).commit()
    fun beat(ctx: Context) = stamp(p(ctx).edit()).commit()
    private fun stamp(e: android.content.SharedPreferences.Editor) =
        e.putLong("rideBeat", SystemClock.elapsedRealtime()).putLong("rideBeatWall", System.currentTimeMillis())
}

/**
 * One lock for "ride mode changes" and "background alert decides to post", so an alert can't slip out
 * between the ride starting and the ride clearing alerts.
 */
object RideGuard {
    private val lock = Any()
    fun <T> locked(f: () -> T): T = synchronized(lock, f)

    fun riding(ctx: Context): Boolean {
        // Both clocks must agree the heartbeat is recent: uptime resets on reboot, wall clock can be changed.
        val up = SystemClock.elapsedRealtime() - Prefs.rideBeat(ctx)
        val wall = System.currentTimeMillis() - Prefs.rideBeatWall(ctx)
        val age = if (up < 0 || wall < 0) Long.MAX_VALUE else maxOf(up, wall)
        return ridingNow(RideService.running.value, Prefs.rideOn(ctx), age)
    }
}

/** The "Better network" alert, used only OUTSIDE ride mode. */
object Alerts {
    private const val CHANNEL = "better"
    private const val ID = 2

    fun channel(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Better network", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Outside ride mode: tells you when your other SIM works clearly better"
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 250, 150, 250)
            }
        )
    }

    /** Can the alert actually reach the user? (app notifications on, and this channel not muted to none) */
    fun canShow(ctx: Context): Boolean {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled()) return false
        return nm.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    /** Returns false if notifications are off, so the caller doesn't record an alert nobody saw. */
    fun post(ctx: Context, p: Background.Pick): Boolean {
        channel(ctx)
        if (!canShow(ctx)) return false
        val tap = PendingIntent.getActivity(
            ctx, 3, Intent(Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val dataName = listOfNotNull(p.data.carrier, p.data.bestRat).joinToString(" ")
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_signal)
            .setContentTitle(headline(p.better))
            .setContentText("Your data is on $dataName (${p.dataScore} vs ${p.betterScore}). Tap to switch.")
            .setCategory(Notification.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setContentIntent(tap)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(ID, n)
        return true
    }

    /** Remove the alert and forget it, so the next real change alerts again. */
    fun clear(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java).cancel(ID)
        Prefs.setAlerted(ctx, null)
    }
}

/**
 * Background check, about every 15 minutes (Android decides the exact time, and stretches it
 * when the phone sits still with the screen off). Listens live for ~22 s, so the modem is asked
 * for fresh readings; stale or repeated readings are dropped in Background.decide().
 */
class CheckWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        if (!Prefs.background(ctx) || RideGuard.riding(ctx)) return Result.success()
        if (Wifi.up(ctx)) {
            // On working Wi-Fi the SIMs don't matter: rest, and take down any old "works best" alert.
            RideGuard.locked { if (Prefs.alerted(ctx) != null) Alerts.clear(ctx) }
            return Result.success()
        }
        if (ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return Result.success()

        val samples = mutableListOf<Pair<Long, List<SimState>>>()
        withContext(Dispatchers.Main) { Monitor.start(ctx) }
        try {
            delay(2_000) // let the first callbacks arrive
            repeat(3) { i ->
                if (i > 0) delay(10_000)
                samples += SystemClock.elapsedRealtime() to Monitor.sims.value
            }
        } finally {
            withContext(Dispatchers.Main) { Monitor.stop() }
        }

        val verdict = Background.decide(samples)
        RideGuard.locked {
            // re-check everything at the last moment, under the same lock ride mode uses
            if (!Prefs.background(ctx) || RideGuard.riding(ctx) || Wifi.up(ctx)) return@locked
            when (Background.action(Prefs.alerted(ctx), verdict)) {
                Background.Action.POST -> {
                    val pick = (verdict as Background.Verdict.Switch).pick
                    if (Alerts.post(ctx, pick)) Prefs.setAlerted(ctx, pick.better.subId)
                }
                Background.Action.CLEAR -> Alerts.clear(ctx)
                Background.Action.NONE -> Unit
            }
        }
        return Result.success()
    }

    companion object {
        private const val NAME = "watchtower-check"

        fun schedule(ctx: Context) {
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
                NAME, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<CheckWorker>(15, TimeUnit.MINUTES).build()
            )
        }

        /** Turn background alerts off: under the lock, so a check finishing right now can't post after this. */
        fun cancel(ctx: Context) {
            RideGuard.locked {
                Prefs.setBackground(ctx, false)
                Alerts.clear(ctx)
            }
            WorkManager.getInstance(ctx).cancelUniqueWork(NAME)
        }
    }
}
