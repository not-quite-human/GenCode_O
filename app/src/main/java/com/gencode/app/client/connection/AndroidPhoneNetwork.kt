package com.gencode.app.client.connection

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.net.Inet4Address
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/**
 * Telefonun ağ durumu: bağlantı var mı, Tailscale (VPN) açık mı. Ayrıca ağ değişince (Wi-Fi ↔ mobil veri,
 * Tailscale açıldı) haber verir ki kumanda beklemeden yeniden bağlanmayı denesin.
 */
class AndroidPhoneNetwork(context: Context) : PhoneNetwork {

    private val cm = context.getSystemService(ConnectivityManager::class.java)

    override fun isOnline(): Boolean = try {
        cm?.activeNetwork != null
    } catch (_: Exception) {
        true // emin değilsek yanlış teşhis koymayalım
    }

    /**
     * Tailscale bir VPN olarak çalışır ve kendine 100.64.0.0/10 aralığından bir adres alır. Bazı operatörler de
     * mobil veride bu aralığı kullandığından yalnızca VPN ağlarına bakılır.
     */
    override fun hasTailscale(): Boolean = try {
        val manager = cm ?: return true
        @Suppress("DEPRECATION")
        manager.allNetworks.any { n ->
            val caps = manager.getNetworkCapabilities(n)
            caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                manager.getLinkProperties(n)?.linkAddresses.orEmpty().any { la ->
                    val a = la.address
                    a is Inet4Address && ConnectionManager.isTailscaleIpv4(a.hostAddress.orEmpty())
                }
        }
    } catch (_: Exception) {
        true
    }

    /** Varsayılan ağ her değiştiğinde (yeni ağ, Tailscale açıldı/kapandı) bir öğe yayar. */
    fun changes(): Flow<Unit> = callbackFlow {
        val manager = cm
        if (manager == null) {
            awaitClose { }
            return@callbackFlow
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { trySend(Unit) }
            override fun onLost(network: Network) { trySend(Unit) }
        }
        val registered = runCatching { manager.registerDefaultNetworkCallback(callback) }.isSuccess
        awaitClose { if (registered) runCatching { manager.unregisterNetworkCallback(callback) } }
    }
}
