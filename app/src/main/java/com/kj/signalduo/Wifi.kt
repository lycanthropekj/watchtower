package com.kj.signalduo

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/** What we need to know about one network. */
data class NetCaps(val wifi: Boolean, val internet: Boolean, val validated: Boolean)

/**
 * Wi-Fi counts as UP only if it's connected AND Android has checked it really reaches the internet
 * ("validated"). Connected-but-dead Wi-Fi, or a login page that isn't signed in yet, counts as DOWN,
 * which is exactly when the SIMs matter.
 */
fun wifiIsUp(nets: Collection<NetCaps>) = nets.any { it.wifi && it.internet && it.validated }

/** Watchtower rests while Wi-Fi is up; it comes to life when Wi-Fi is off or down. */
object Wifi {
    private fun caps(c: NetworkCapabilities?) = NetCaps(
        wifi = c?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true,
        internet = c?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true,
        validated = c?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true,
    )

    /** One-off check (background worker). */
    @Suppress("DEPRECATION") // allNetworks: still the simplest one-shot view of every network
    fun up(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        return wifiIsUp(cm.allNetworks.map { caps(cm.getNetworkCapabilities(it)) })
    }

    /** Live: emits true while Wi-Fi is up, false when it's off or down (ride mode, screen). */
    fun upFlow(ctx: Context): Flow<Boolean> = callbackFlow {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val seen = mutableMapOf<Network, NetCaps>()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(n: Network, c: NetworkCapabilities) {
                seen[n] = caps(c); trySend(wifiIsUp(seen.values))
            }
            override fun onLost(n: Network) {
                seen.remove(n); trySend(wifiIsUp(seen.values))
            }
        }
        trySend(up(ctx))
        // Watch Wi-Fi networks whether or not they have working internet, so "Wi-Fi down" is seen too.
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        cm.registerNetworkCallback(req, cb)
        awaitClose { cm.unregisterNetworkCallback(cb) }
    }.distinctUntilChanged()
}
