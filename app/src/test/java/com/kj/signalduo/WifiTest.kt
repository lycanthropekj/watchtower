package com.kj.signalduo

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiTest {
    private val working = NetCaps(wifi = true, internet = true, validated = true)

    @Test fun workingWifiIsUp() = assertTrue(wifiIsUp(listOf(working)))
    @Test fun noWifiIsDown() = assertFalse(wifiIsUp(emptyList()))
    @Test fun mobileDataAloneIsDown() = assertFalse(wifiIsUp(listOf(NetCaps(wifi = false, internet = true, validated = true))))
    @Test fun connectedButNoInternetIsDown() = assertFalse(wifiIsUp(listOf(NetCaps(wifi = true, internet = true, validated = false))))
    @Test fun wifiWithoutInternetCapabilityIsDown() = assertFalse(wifiIsUp(listOf(NetCaps(wifi = true, internet = false, validated = false))))
    @Test fun anyWorkingWifiCounts() = assertTrue(wifiIsUp(listOf(NetCaps(false, true, true), NetCaps(true, true, false), working)))
}
