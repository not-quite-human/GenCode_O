package com.gencode.app.server.net

import android.content.Context
import android.net.ConnectivityManager
import java.net.Inet4Address
import java.net.NetworkInterface

data class DeviceAddress(val interfaceName: String, val ip: String, val isTailscale: Boolean)

object NetworkAddresses {

    /**
     * Tailscale IPv4 adresleri 100.64.0.0/10 (CGNAT) aralığındadır, yani 100.64.x.x – 100.127.x.x.
     * Not: bazı mobil operatörler de bu aralığı kullanır; bu yüzden "Tailscale IP" etiketi
     * bir tahmindir. Doğrusu Tailscale uygulamasındaki adrestir.
     */
    fun isTailscaleIp(ip: String): Boolean {
        val p = ip.split('.')
        if (p.size != 4) return false
        val a = p[0].toIntOrNull() ?: return false
        val b = p[1].toIntOrNull() ?: return false
        return a == 100 && b in 64..127
    }

    /** Cihazın IPv4 adresleri; Tailscale adresi (varsa) en üstte. */
    @Suppress("DEPRECATION")
    fun list(context: Context): List<DeviceAddress> {
        val found = LinkedHashMap<String, String>() // ip -> arayüz adı

        // 1) ConnectivityManager: VPN (Tailscale) dahil tüm ağlar.
        runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            for (network in cm.allNetworks) {
                val lp = cm.getLinkProperties(network) ?: continue
                for (la in lp.linkAddresses) {
                    val addr = la.address
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        found.putIfAbsent(addr.hostAddress.orEmpty(), lp.interfaceName ?: "?")
                    }
                }
            }
        }
        // 2) Yedek: doğrudan ağ arayüzleri.
        runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { it.isUp && !it.isLoopback }
                .forEach { nif ->
                    nif.inetAddresses.toList()
                        .filterIsInstance<Inet4Address>()
                        .filter { !it.isLoopbackAddress }
                        .forEach { found.putIfAbsent(it.hostAddress.orEmpty(), nif.name) }
                }
        }
        return found.filterKeys(String::isNotEmpty)
            .map { (ip, name) -> DeviceAddress(name, ip, isTailscaleIp(ip)) }
            .sortedByDescending { it.isTailscale }
    }
}
