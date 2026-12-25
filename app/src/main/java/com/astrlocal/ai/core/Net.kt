package com.astrlocal.ai.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.net.Inet4Address
import java.net.NetworkInterface

object Net {

    /** First non-loopback IPv4 that is up — usually the Wi-Fi address phones use. */
    fun localIpv4(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress }
            ?.hostAddress
    }.getOrNull()

    fun isWifiLike(iface: NetworkInterface): Boolean {
        val n = iface.name.lowercase()
        return n.startsWith("wlan") || n.startsWith("ap") || n.startsWith("eth")
    }

    /** Public egress address, used only to show the user what the outside world sees. */
    suspend fun publicIpv4(): String? = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("https://api.ipify.org").build()
        runCatching {
            ModelScope.http.newCall(req).execute().use { r ->
                if (r.isSuccessful) r.body.string().trim().takeIf { it.length in 7..45 } else null
            }
        }.getOrNull()
    }
}
