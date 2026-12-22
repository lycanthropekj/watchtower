package com.kj.signalduo

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.telephony.CellSignalStrengthLte
import android.telephony.CellSignalStrengthNr
import android.telephony.ServiceState
import android.telephony.SignalStrength
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Listens to every active SIM. Shared by the screen, the ride service and the background check;
 * start/stop are reference-counted so they can all use it at once.
 */
object Monitor {
    private val _sims = MutableStateFlow<List<SimState>>(emptyList())
    val sims: StateFlow<List<SimState>> = _sims

    private val _switchTo = MutableStateFlow<SimState?>(null)
    /** Non-null when the other SIM has been clearly stronger for 30 s. */
    val switchTo: StateFlow<SimState?> = _switchTo

    private val _best = MutableStateFlow<SimState?>(null)
    /** The SIM that works best right now (steady: needs a 5-point lead to change). */
    val best: StateFlow<SimState?> = _best

    private val advisor = SwitchAdvisor()
    private val leader = Leader()
    private var users = 0
    private var appCtx: Context? = null
    private val regs = mutableListOf<Pair<TelephonyManager, TelephonyCallback>>()
    private var subsListener: SubscriptionManager.OnSubscriptionsChangedListener? = null

    /** Sub actually carrying data (from the modem), -1 until known; falls back to the default data SIM. */
    private var activeDataSub = SubscriptionManager.INVALID_SUBSCRIPTION_ID
    private var lastDataSub: Int? = null

    @Synchronized
    fun start(ctx: Context) {
        if (users++ == 0) register(ctx.applicationContext)
    }

    @Synchronized
    fun stop() {
        if (users == 0) return
        if (--users == 0) unregister()
    }

    @SuppressLint("MissingPermission") // callers only run once READ_PHONE_STATE is granted
    private fun activeSims(ctx: Context): List<SimState> {
        val sm = ctx.getSystemService(SubscriptionManager::class.java)
        val subs = try { sm.activeSubscriptionInfoList.orEmpty() } catch (e: SecurityException) { emptyList() }
        return subs.sortedBy { it.simSlotIndex }.map {
            SimState(
                subId = it.subscriptionId,
                slot = it.simSlotIndex,
                carrier = (it.carrierName?.takeIf { n -> n.isNotBlank() } ?: it.displayName ?: "SIM ${it.simSlotIndex + 1}").toString(),
                isData = false, // set in update()
            )
        }
    }

    private fun dataSub(): Int =
        activeDataSub.takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
            ?: SubscriptionManager.getDefaultDataSubscriptionId()

    private fun register(ctx: Context) {
        appCtx = ctx
        leader.pick(emptyList())
        advisor.reset()
        lastDataSub = null
        _sims.value = activeSims(ctx)
        val exec = ctx.mainExecutor
        val base = ctx.getSystemService(TelephonyManager::class.java)

        // Which SIM is really carrying data (follows Samsung's auto data switching too).
        val dataCb = object : TelephonyCallback(), TelephonyCallback.ActiveDataSubscriptionIdListener {
            override fun onActiveDataSubscriptionIdChanged(subId: Int) {
                synchronized(this@Monitor) { activeDataSub = subId }
                update(null) { it }
            }
        }
        try { base.registerTelephonyCallback(exec, dataCb); regs += base to dataCb } catch (e: SecurityException) { }

        for (s in _sims.value) {
            val id = s.subId
            val tm = base.createForSubscriptionId(id)
            val cb = object : TelephonyCallback(),
                TelephonyCallback.SignalStrengthsListener,
                TelephonyCallback.DisplayInfoListener {
                override fun onSignalStrengthsChanged(ss: SignalStrength) = update(id) { parse(it, ss) }
                override fun onDisplayInfoChanged(d: TelephonyDisplayInfo) =
                    update(id) { it.copy(netLabel = label(d), nrActive = nrActive(d)) }
            }
            try {
                tm.registerTelephonyCallback(exec, cb)
                regs += tm to cb
            } catch (e: SecurityException) { /* permission revoked: leave this SIM blank */ }
            // Separate, so a phone that refuses service-state access still gives signal readings.
            val svc = object : TelephonyCallback(), TelephonyCallback.ServiceStateListener {
                override fun onServiceStateChanged(st: ServiceState) = update(id) {
                    it.copy(noService = st.state == ServiceState.STATE_OUT_OF_SERVICE || st.state == ServiceState.STATE_POWER_OFF)
                }
            }
            try { tm.registerTelephonyCallback(exec, svc); regs += tm to svc } catch (e: SecurityException) { }
            runCatching { tm.signalStrength }.getOrNull()?.let { ss -> update(id) { parse(it, ss) } }
        }

        // SIM inserted/removed/disabled: re-register (the listener fires once on add; ignore if nothing changed).
        val sm = ctx.getSystemService(SubscriptionManager::class.java)
        val l = object : SubscriptionManager.OnSubscriptionsChangedListener() {
            override fun onSubscriptionsChanged() {
                synchronized(this@Monitor) {
                    val now = activeSims(ctx).map { it.subId }
                    if (users > 0 && now != _sims.value.map { it.subId }) { unregister(); register(ctx) }
                }
            }
        }
        sm.addOnSubscriptionsChangedListener(exec, l)
        subsListener = l
    }

    private fun unregister() {
        regs.forEach { (tm, cb) -> tm.unregisterTelephonyCallback(cb) }
        regs.clear()
        val ctx = appCtx
        subsListener?.let { l -> ctx?.getSystemService(SubscriptionManager::class.java)?.removeOnSubscriptionsChangedListener(l) }
        subsListener = null
        advisor.reset()
        _switchTo.value = null
    }

    /** Apply [f] to SIM [subId] (null = just recompute), then recompute data SIM, leader and advice. */
    @Synchronized
    private fun update(subId: Int?, f: (SimState) -> SimState) {
        if (users == 0) return // late callback after stop()
        val data = dataSub()
        if (lastDataSub != null && lastDataSub != data) advisor.reset() // data SIM changed: restart the 30 s
        lastDataSub = data
        val list = _sims.value.map {
            val s = if (it.subId == subId) f(it) else it
            s.copy(isData = s.subId == data)
        }
        _sims.value = list
        _best.value = leader.pick(list)
        _switchTo.value = advisor.update(list, SystemClock.elapsedRealtime())
    }

    internal fun parse(s: SimState, ss: SignalStrength): SimState {
        var lte: Rat? = null
        var nr: Rat? = null
        for (c in ss.cellSignalStrengths) when (c) {
            is CellSignalStrengthLte -> lte = Rat(
                rsrp = Score.clean(c.rsrp, -140, -43, flipPositive = true),
                sinr = Score.clean(c.rssnr, -20, 30),
                rsrq = Score.clean(c.rsrq, -34, 3),
            ).takeIf { it.hasData }
            is CellSignalStrengthNr -> nr = Rat(
                rsrp = Score.clean(c.ssRsrp, -140, -44, flipPositive = true),
                sinr = Score.clean(c.ssSinr, -23, 40),
                rsrq = Score.clean(c.ssRsrq, -43, 20),
            ).takeIf { it.hasData }
        }
        // timestampMillis = when the modem took the reading, on the elapsedRealtime clock
        return s.copy(lte = lte, nr = nr, measuredAt = ss.timestampMillis)
    }

    private fun nrActive(d: TelephonyDisplayInfo): Boolean? {
        val o = d.overrideNetworkType
        return when {
            d.networkType == TelephonyManager.NETWORK_TYPE_NR -> true
            o == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA ||
                o == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED -> true
            d.networkType == TelephonyManager.NETWORK_TYPE_UNKNOWN ||
                d.networkType == TelephonyManager.NETWORK_TYPE_IWLAN -> null
            else -> false // on 4G/3G: ignore any leftover 5G reading
        }
    }

    private fun label(d: TelephonyDisplayInfo): String {
        val o = d.overrideNetworkType
        return when {
            d.networkType == TelephonyManager.NETWORK_TYPE_NR -> "5G SA"
            o == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA ||
                o == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED -> "5G NSA"
            o == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_CA -> "4G+"
            d.networkType == TelephonyManager.NETWORK_TYPE_LTE -> "4G"
            d.networkType == TelephonyManager.NETWORK_TYPE_IWLAN -> "Wi-Fi calling"
            d.networkType == TelephonyManager.NETWORK_TYPE_UNKNOWN -> "No service"
            else -> "3G/2G"
        }
    }
}
