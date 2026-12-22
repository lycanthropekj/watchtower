package com.kj.signalduo

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.os.SystemClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val hasPhone = mutableStateOf(false)
    private val bgOn = mutableStateOf(true)
    private val notifOk = mutableStateOf(true)
    private var monitoring = false

    private val askPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        hasPhone.value = granted()
        notifOk.value = Alerts.canShow(this)
        startMonitor()
    }

    private fun granted() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

    private fun startMonitor() {
        if (hasPhone.value && !monitoring) { Monitor.start(this); monitoring = true }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hasPhone.value = granted()
        Alerts.channel(this)
        // Ask for each missing permission on its own (phone access and notifications are independent).
        val missing = listOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.POST_NOTIFICATIONS)
            .filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) askPerms.launch(missing.toTypedArray())
        bgOn.value = Prefs.background(this)
        if (bgOn.value) CheckWorker.schedule(this)
        setContent {
            val dark = isSystemInDarkTheme()
            val ctx = LocalContext.current
            MaterialTheme(colorScheme = if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)) {
                Surface(Modifier.fillMaxSize()) { Screen(hasPhone.value) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        hasPhone.value = granted()
        notifOk.value = Alerts.canShow(this)
        startMonitor() // SIM and data-SIM changes are now picked up live by Monitor's listeners
    }

    override fun onStop() {
        if (monitoring) { Monitor.stop(); monitoring = false }
        super.onStop()
    }

    @Composable
    private fun Screen(permitted: Boolean) {
        val sims by Monitor.sims.collectAsStateWithLifecycle()
        val switchTo by Monitor.switchTo.collectAsStateWithLifecycle()
        val best by Monitor.best.collectAsStateWithLifecycle()
        val riding by RideService.running.collectAsStateWithLifecycle()
        val ctx = LocalContext.current
        val wifiUp by remember { Wifi.upFlow(ctx.applicationContext) }.collectAsStateWithLifecycle(initialValue = false)

        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp).padding(top = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("Watchtower", fontSize = 28.sp, fontWeight = FontWeight.Bold)

            if (!permitted) {
                Text("Allow \"Phone\" access so the app can read both SIMs. Nothing leaves your phone.")
                Button(onClick = {
                    ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${ctx.packageName}")))
                }) { Text("Open app settings") }
                return@Column
            }
            if (sims.isEmpty()) Text("No active SIM found.")
            else Text(headline(best), fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)

            if (sims.isNotEmpty()) ScanPanel()

            if (wifiUp) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("On Wi-Fi: Watchtower is resting", fontWeight = FontWeight.SemiBold)
                        Text("No alerts and no ride banner updates while Wi-Fi works. It comes to life when Wi-Fi is off or down. Readings below are for reference.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            sims.forEach { SimCard(it, isBest = sims.size > 1 && it.subId == best?.subId) }

            if (!notifOk.value) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Notifications are off for Watchtower", fontWeight = FontWeight.SemiBold)
                        Text("Ride mode's banner and the \"works best\" alerts can't show until you turn them on.")
                        Button(onClick = {
                            ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
                        }) { Text("Turn on notifications") }
                    }
                }
            }

            switchTo?.let { s ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("${headline(s)}: clearly better than your data SIM for 30 s.", fontWeight = FontWeight.SemiBold)
                        Text("Switch mobile data in Settings → Connections → SIM manager.")
                        Button(onClick = { ctx.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }) { Text("Open Connections") }
                    }
                }
            }

            Button(
                onClick = {
                    if (riding) RideService.stop(ctx)
                    else if (!RideService.start(ctx)) {
                        android.widget.Toast.makeText(ctx, "Android didn't allow ride mode to start. Try again.", android.widget.Toast.LENGTH_LONG).show()
                    }
                },
                enabled = riding || notifOk.value, // no point starting a banner nobody can see
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) { Text(if (riding) "Stop ride mode" else "Start ride mode", fontSize = 17.sp) }
            Text(
                "Ride mode puts a silent banner in your notification panel: \"Jio 4G works best now\". " +
                    "No pop-ups, sound or vibration while it's on.",
                style = MaterialTheme.typography.bodySmall
            )
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Alerts when not riding", fontWeight = FontWeight.SemiBold)
                    Text(
                        "Checks about every 15 min and tells you once when your other SIM works clearly better " +
                            "(for example at the office). Only when Wi-Fi is off or down; paused during ride mode.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(checked = bgOn.value, onCheckedChange = { on ->
                    bgOn.value = on
                    if (on) { Prefs.setBackground(ctx, true); CheckWorker.schedule(ctx) } else CheckWorker.cancel(ctx)
                })
            }
            HorizontalDivider()
            Text(
                "The score is an estimate from signal only, not a speed test. " +
                    "How it's scored: 60% strength (dBm, closer to 0 is stronger) + 40% quality (SINR, how clean the signal is). " +
                    "5G gets +10 because it carries more data at the same strength. " +
                    "\"–\" means the phone isn't measuring that network right now. The SIM not used for data often only measures 4G.",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }

    /**
     * "Scan now": the same careful check the background alerts use (3 readings over ~20 s,
     * stale and repeated readings dropped, averaged). Answer on screen only; works on Wi-Fi too.
     */
    @Composable
    private fun ScanPanel() {
        val scope = rememberCoroutineScope()
        val ctx = LocalContext.current
        var progress by remember { mutableStateOf<Float?>(null) }   // null = not scanning
        var result by remember { mutableStateOf<Scan.Result?>(null) }

        Button(
            onClick = {
                result = null
                scope.launch {
                    val samples = mutableListOf<Pair<Long, List<SimState>>>()
                    val t0 = SystemClock.elapsedRealtime()
                    val total = 22_000f
                    val ticker = launch {
                        while (true) { progress = ((SystemClock.elapsedRealtime() - t0) / total).coerceAtMost(1f); delay(200) }
                    }
                    Monitor.start(ctx) // screen already listens; this keeps it on even if the screen is left mid-scan
                    try {
                        delay(2_000)
                        repeat(3) { i ->
                            if (i > 0) delay(10_000)
                            samples += SystemClock.elapsedRealtime() to Monitor.sims.value
                        }
                    } finally {
                        Monitor.stop()
                        ticker.cancel()
                        progress = null
                    }
                    result = Scan.summarize(samples)
                }
            },
            enabled = progress == null,
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) { Text(if (progress == null) "Scan now" else "Scanning… ${(22 - (progress!! * 22)).toInt().coerceAtLeast(0)} s", fontSize = 17.sp) }

        progress?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }

        result?.let { r ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(Scan.line(r), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    r.ranked.forEach { k ->
                        Text("${k.sim.carrier}${if (k.sim.isData) " (data)" else ""}: ${k.score}/100 · ${Score.word(k.score)} · ${k.readings} fresh reading${if (k.readings == 1) "" else "s"}",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    if (r.missing.isNotEmpty())
                        Text("No fresh reading from ${r.missing.joinToString { it.carrier }}.", style = MaterialTheme.typography.bodySmall)
                    val b = r.best
                    if (b != null && r.ranked.size > 1) {
                        if (b.sim.isData) Text("Your data is already on it.")
                        else {
                            Text("Your data is on ${r.ranked.firstOrNull { it.sim.isData }?.sim?.carrier ?: "the other SIM"}.")
                            OutlinedButton(onClick = { ctx.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }) { Text("Open Connections to switch") }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun SimCard(s: SimState, isBest: Boolean) {
        val border = if (isBest) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null
        Card(Modifier.fillMaxWidth(), border = border) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(s.carrier, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Chip(s.netLabel)
                    if (s.isData) Chip("DATA")
                    Spacer(Modifier.weight(1f))
                    if (isBest) Text("✓ stronger", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                }
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(s.score?.toString() ?: "–", fontSize = 44.sp, fontWeight = FontWeight.Bold, color = scoreColor(s.score))
                    Text("/100 · ${Score.word(s.score)}", modifier = Modifier.padding(bottom = 8.dp))
                }
                RatRow("4G", s.lte, s.lteScore)
                RatRow("5G", s.nr.takeIf { s.nrActive != false }, s.nrScore) // ignore a leftover 5G reading while on 4G
                Text("SIM ${s.slot + 1}", style = MaterialTheme.typography.labelSmall)
            }
        }
    }

    @Composable
    private fun RatRow(name: String, r: Rat?, score: Int?) {
        val txt = if (r == null) "not measured"
        else buildString {
            append("${r.rsrp} dBm")
            r.sinr?.let { append(" · SINR $it dB") } ?: r.rsrq?.let { append(" · RSRQ $it dB") }
            append(" · ${Score.word(score)}")
        }
        Row { Text(name, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(36.dp)); Text(txt) }
    }

    @Composable
    private fun Chip(t: String) = Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.secondaryContainer) {
        Text(t, Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelMedium)
    }

    private fun scoreColor(s: Int?) = when {
        s == null -> Color.Gray
        s >= 70 -> Color(0xFF2E9E5B)
        s >= 45 -> Color(0xFFD99A00)
        else -> Color(0xFFD64545)
    }
}
