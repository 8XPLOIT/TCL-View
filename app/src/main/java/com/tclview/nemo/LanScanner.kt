package com.tclview.nemo

import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

object LanScanner {

    data class ScanOutcome(
        val subnetPrefix: String?,
        val localIp: String?,
        val openHosts: List<String>
    )

    suspend fun findOpenPortDevices(
        context: Context,
        port: Int,
        fallbackIp: String = "",
        timeoutMs: Int = 340
    ): ScanOutcome = withContext(Dispatchers.IO) {
        val detectedIp = getLocalWifiIpv4(context)
        val fallbackPrefix = extractPrefixFromIp(fallbackIp)
        val prefix = detectedIp?.substringBeforeLast(".") ?: fallbackPrefix
            ?: return@withContext ScanOutcome(null, null, emptyList())

        val semaphore = Semaphore(56)
        val openHosts = (1..254).map { host ->
            async {
                val candidateIp = "$prefix.$host"
                if (candidateIp == detectedIp) return@async null
                semaphore.withPermit {
                    if (isPortOpen(candidateIp, port, timeoutMs)) candidateIp else null
                }
            }
        }.awaitAll().filterNotNull()

        ScanOutcome(prefix, detectedIp, openHosts)
    }

    private fun extractPrefixFromIp(rawIp: String): String? {
        val parts = rawIp.trim().split(".")
        if (parts.size != 4) return null
        if (parts.any { it.toIntOrNull() !in 0..255 }) return null
        return "${parts[0]}.${parts[1]}.${parts[2]}"
    }

    private fun isPortOpen(ip: String, port: Int, timeoutMs: Int): Boolean {
        return try {
            Socket().use { socket ->
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(ip, port), timeoutMs)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun getLocalWifiIpv4(context: Context): String? {
        // Primary: NetworkInterface iteration (proven reliable across HyperOS/MIUI/Android)
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            val sorted = interfaces.sortedBy { intf ->
                val n = intf.name.lowercase()
                when {
                    n.startsWith("wlan") -> 0
                    n.startsWith("eth") -> 1
                    n.startsWith("ap") || n.startsWith("swlan") -> 2
                    n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("tun") -> 9
                    else -> 4
                }
            }
            for (intf in sorted) {
                if (!intf.isUp || intf.isLoopback) continue
                for (addr in intf.inetAddresses) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address && addr.isSiteLocalAddress) {
                        return addr.hostAddress
                    }
                }
            }
            for (intf in sorted) {
                if (!intf.isUp || intf.isLoopback) continue
                for (addr in intf.inetAddresses) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        return addr.hostAddress
                    }
                }
            }
        } catch (_: Exception) {
        }

        // Fallback 1: WifiManager connectionInfo IPv4
        try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val ipInt = wm?.connectionInfo?.ipAddress ?: 0
            if (ipInt != 0) {
                return "${ipInt and 0xff}.${ipInt shr 8 and 0xff}.${ipInt shr 16 and 0xff}.${ipInt shr 24 and 0xff}"
            }
        } catch (_: Exception) {
        }

        // Fallback 2: Active network LinkProperties
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val activeNet = cm?.activeNetwork
            val linkProps = if (activeNet != null) cm.getLinkProperties(activeNet) else null
            if (linkProps != null) {
                for (linkAddr in linkProps.linkAddresses) {
                    val addr = linkAddr.address
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return addr.hostAddress
                    }
                }
            }
        } catch (_: Exception) {
        }

        return null
    }
}
