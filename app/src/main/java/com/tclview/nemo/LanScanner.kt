package com.tclview.nemo

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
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

    suspend fun scanOpenPortDevices(
        context: Context,
        port: Int,
        timeoutMs: Int = 600
    ): ScanOutcome = withContext(Dispatchers.IO) {
        val localIp = getLocalWifiIpv4(context)
            ?: return@withContext ScanOutcome(null, null, emptyList())
        val prefix = localIp.substringBeforeLast(".")
        val semaphore = Semaphore(32)

        val openHosts = (1..254).map { host ->
            async {
                val candidateIp = "$prefix.$host"
                if (candidateIp == localIp) return@async null
                semaphore.withPermit {
                    if (isPortOpen(candidateIp, port, timeoutMs)) candidateIp else null
                }
            }
        }.awaitAll().filterNotNull()

        ScanOutcome(prefix, localIp, openHosts)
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

    private fun getLocalWifiIpv4(context: Context): String? {
        // Query ConnectivityManager first so cellular CGNAT (10.x.x.x) never shadows Wi-Fi LAN
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                for (network in cm.allNetworks) {
                    val caps = cm.getNetworkCapabilities(network) ?: continue
                    val isLan = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                    if (!isLan) continue

                    val linkProps = cm.getLinkProperties(network) ?: continue
                    for (linkAddr in linkProps.linkAddresses) {
                        val addr = linkAddr.address
                        if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                            return addr.hostAddress
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }

        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            val prioritized = interfaces.sortedBy { intf ->
                val name = intf.name.lowercase()
                when {
                    name.startsWith("wlan") -> 0
                    name.startsWith("eth") -> 1
                    name.startsWith("ap") || name.startsWith("softap") -> 2
                    name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("tun") -> 9
                    else -> 5
                }
            }
            for (intf in prioritized) {
                if (!intf.isUp || intf.isLoopback) continue
                val name = intf.name.lowercase()
                if (name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("tun")) {
                    continue
                }
                for (addr in intf.inetAddresses) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address && addr.isSiteLocalAddress) {
                        return addr.hostAddress
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }
}
