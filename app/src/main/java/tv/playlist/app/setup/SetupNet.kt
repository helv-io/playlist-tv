package tv.playlist.app.setup

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface

fun isLanAddress(address: InetAddress?): Boolean {
    if (address == null) return false
    if (address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress) return true
    if (address is Inet6Address) {
        val first = address.address[0].toInt() and 0xff
        if (first and 0xfe == 0xfc) return true
    }
    return false
}

fun lanIpv4(): String? {
    val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
    var fallback: String? = null
    while (ifaces.hasMoreElements()) {
        val nif = ifaces.nextElement()
        if (!nif.isUp || nif.isLoopback) continue
        for (address in nif.inetAddresses) {
            if (address !is Inet4Address || !isLanAddress(address) || address.isLoopbackAddress) continue
            val host = address.hostAddress ?: continue
            if (nif.name.startsWith("wlan") || nif.name.startsWith("eth") || nif.name.startsWith("wifi") || nif.name.startsWith("en")) {
                return host
            }
            if (fallback == null) fallback = host
        }
    }
    return fallback
}

fun tokensMatch(a: String, b: String): Boolean {
    val n = maxOf(a.length, b.length)
    var diff = a.length xor b.length
    for (i in 0 until n) {
        val left = if (i < a.length) a[i].code else 0
        val right = if (i < b.length) b[i].code else 0
        diff = diff or (left xor right)
    }
    return diff == 0
}
