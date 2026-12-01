package nl.tippie.phpserver.core.system

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL

enum class Transport { WIFI, ETHERNET, CELLULAR, VPN, NONE, OTHER }

data class NetworkInfo(
    val transport: Transport,
    /** IPv4 addresses other devices on the local network can use. */
    val lanAddresses: List<String>,
    val hostname: String,
    val hotspotLikely: Boolean,
) {
    val primaryAddress: String? get() = lanAddresses.firstOrNull()
}

/**
 * Local network information, updated through ConnectivityManager callbacks (no polling).
 */
class NetworkInfoProvider(private val context: Context) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)

    fun observe(): Flow<NetworkInfo> = callbackFlow {
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { trySend(current()) }
            override fun onLost(network: Network) { trySend(current()) }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { trySend(current()) }
            override fun onLinkPropertiesChanged(network: Network, lp: android.net.LinkProperties) { trySend(current()) }
        }
        trySend(current())
        cm.registerNetworkCallback(NetworkRequest.Builder().build(), cb)
        awaitClose { cm.unregisterNetworkCallback(cb) }
    }.conflate()

    fun current(): NetworkInfo {
        val active = cm.activeNetwork
        val caps = active?.let { cm.getNetworkCapabilities(it) }
        val transport = when {
            caps == null -> Transport.NONE
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> Transport.VPN
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Transport.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Transport.ETHERNET
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Transport.CELLULAR
            else -> Transport.OTHER
        }
        // Interface enumeration also covers the device's own hotspot (no "active network" for it).
        val ifaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty() }.getOrDefault(emptyList())
        val addrs = ifaces.filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) && isLanInterface(it.name) }
            .sortedBy { ifacePriority(it.name) }
            .flatMap { ni -> ni.inetAddresses.toList().filterIsInstance<Inet4Address>().map { ni.name to it.hostAddress!! } }
            .filter { (_, ip) -> isPrivate(ip) }
        val hotspot = addrs.any { (name, _) -> name.startsWith("ap") || name.startsWith("swlan") || name.startsWith("softap") }
        return NetworkInfo(transport, addrs.map { it.second }.distinct(), deviceName(), hotspot)
    }

    private fun ifacePriority(name: String) = when {
        name.startsWith("wlan") -> 0
        name.startsWith("eth") -> 1
        name.startsWith("ap") || name.startsWith("swlan") || name.startsWith("softap") -> 2
        name.startsWith("rndis") || name.startsWith("usb") -> 3
        else -> 9
    }

    private fun deviceName(): String =
        runCatching { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()
            ?: Build.MODEL

    /**
     * Opt-in only: contacts an external service (api.ipify.org) to learn the public
     * IP. Knowing it does NOT mean the server is reachable from the internet —
     * that additionally needs port forwarding and no carrier-grade NAT.
     */
    suspend fun fetchPublicIp(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val c = URL("https://api.ipify.org").openConnection() as HttpURLConnection
            c.connectTimeout = 5000; c.readTimeout = 5000
            try {
                c.inputStream.bufferedReader().use { it.readText().trim() }.also {
                    require(Regex("^[0-9a-fA-F:.]{3,45}$").matches(it)) { "Unexpected response" }
                }
            } finally { c.disconnect() }
        }
    }

    companion object {
        private val LAN_PREFIXES = listOf("wlan", "eth", "ap", "swlan", "softap", "rndis", "usb", "bt-pan", "ncm")

        /**
         * Only interfaces other devices can reach us through. Mobile data (rmnet, ccmni,
         * v4-rmnet/clat, pdp) and VPN (tun) interfaces often carry 10.x / 100.64.x
         * carrier addresses that look private but are not reachable from a LAN.
         */
        fun isLanInterface(name: String): Boolean = LAN_PREFIXES.any { name.startsWith(it) }

        fun isPrivate(ip: String): Boolean {
            val p = ip.split('.').mapNotNull { it.toIntOrNull() }
            if (p.size != 4) return false
            return p[0] == 10 || (p[0] == 172 && p[1] in 16..31) || (p[0] == 192 && p[1] == 168) ||
                (p[0] == 100 && p[1] in 64..127) // CGNAT / tethering ranges used by some devices
        }
    }
}
