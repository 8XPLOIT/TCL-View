package com.tclview.nemo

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

    suspend fun findOpenPortDevices(port: Int, timeoutMs: Int = 280): List<String> =
        withContext(Dispatchers.IO) {
            val localIp = getLocalWifiIpv4() ?: return@withContext emptyList()
            val prefix = localIp.substringBeforeLast(".")
            val semaphore = Semaphore(48)

            (1..254).map { host ->
                async {
                    val candidateIp = "$prefix.$host"
                    if (candidateIp == localIp) return@async null
                    semaphore.withPermit {
                        if (isPortOpen(candidateIp, port, timeoutMs)) candidateIp else null
                    }
                }
            }.awaitAll().filterNotNull()
        }

    private fun isPortOpen(ip: String, port: Int, timeoutMs: Int): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(ip, port), timeoutMs)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun getLocalWifiIpv4(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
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
