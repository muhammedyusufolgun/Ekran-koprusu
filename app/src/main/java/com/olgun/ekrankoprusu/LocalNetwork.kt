package com.olgun.ekrankoprusu

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.InetAddress

data class LocalNetwork(val ip: Inet4Address, val prefix: Int) {
    fun contains(other: InetAddress): Boolean {
        if (other !is Inet4Address || prefix !in 1..32) return false
        var bits = prefix
        for (i in 0..3) {
            val n = bits.coerceIn(0, 8)
            val mask = if (n == 0) 0 else (0xff shl (8 - n)) and 0xff
            if ((ip.address[i].toInt() and mask) != (other.address[i].toInt() and mask)) return false
            bits -= n
        }
        return true
    }
    companion object {
        @Suppress("DEPRECATION", "MissingPermission")
        fun find(context: Context): LocalNetwork? {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            for (network in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(network) ?: continue
                if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                val link = cm.getLinkProperties(network) ?: continue
                val ipv4 = link.linkAddresses.firstOrNull {
                    it.address is Inet4Address && !it.address.isLoopbackAddress &&
                        !it.address.isLinkLocalAddress && it.address.isSiteLocalAddress && it.prefixLength in 8..32
                } ?: continue
                return LocalNetwork(ipv4.address as Inet4Address, ipv4.prefixLength)
            }
            return null
        }
    }
}
