package app.pumping.sync.preview

import android.content.Context
import android.net.ConnectivityManager
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.URI
import java.util.UUID
import android.net.NetworkCapabilities
import org.json.JSONArray
import org.json.JSONObject

/** Unsigned route hints around the unchanged E2EE artifact. Never a source of peer identity. */
internal data class PairingCard(
    val artifact: String,
    val service: String,
    val addresses: List<String>,
    val port: Int,
    val relay: RelayHint? = null,
) {
    fun encode(): String = JSONObject().put("p", 1).put("e", artifact).put("n", service)
        .put("a", JSONArray(addresses)).put("t", port).also { card ->
            relay?.let { card.put("r", it.json()) }
        }.toString()

    companion object {
        private val serviceName = Regex("pumping-preview-[a-f0-9]{16}")

        fun decode(text: String): PairingCard {
            require(text.length in 1..1800)
            val json = JSONObject(text)
            require(json.get("p") == 1)
            val service = json.getString("n")
            val artifact = json.getString("e")
            val port = json.get("t") as? Int ?: error("Invalid port")
            require(artifact.length in 1..1500 && ((serviceName.matches(service) && port in 1024..65535) || (service.isEmpty() && port == 0)))
            val addresses = json.getJSONArray("a")
            require(addresses.length() <= 4 && (port != 0 || addresses.length() == 0))
            return PairingCard(artifact, service, List(addresses.length()) {
                val raw = addresses.getString(it)
                require(raw.length <= 45)
                val ipv4 = raw.split('.').let { parts ->
                    parts.size == 4 && parts.all { part -> part.matches(Regex("[0-9]{1,3}")) &&
                        part.toInt() in 0..255 && part == part.toInt().toString() }
                }
                val ipv6 = ':' in raw && raw.all { it in "0123456789abcdefABCDEF:" }
                require(ipv4 || ipv6)
                val ip = InetAddress.getByName(raw)
                require(!ip.isAnyLocalAddress && !ip.isMulticastAddress && !ip.isLoopbackAddress && !ip.isLinkLocalAddress)
                raw
            }.distinct(), port, json.optJSONObject("r")?.let(RelayHint::decode))
        }

        private val wifiInterface = Regex("(?:s?wlan|ap|softap|wifi)[0-9]+")
        internal fun isWifiInterface(name: String): Boolean = wifiInterface.matches(name)

        @Suppress("DEPRECATION") // Include non-default Wi-Fi networks in the bounded local routing hints.
        fun forListener(context: Context, artifact: String, service: String, port: Int): PairingCard {
            val connectivity = context.getSystemService(ConnectivityManager::class.java)
            fun addresses(transport: Int) = connectivity.allNetworks.flatMap { network ->
                if (connectivity.getNetworkCapabilities(network)?.hasTransport(transport) != true) emptyList()
                else connectivity.getLinkProperties(network)?.linkAddresses.orEmpty().map { it.address }
            }
            val wifi = addresses(NetworkCapabilities.TRANSPORT_WIFI)
            val vpn = addresses(NetworkCapabilities.TRANSPORT_VPN)
            fun usable(values: List<InetAddress>) = values.filterNot {
                it.isLinkLocalAddress || it.isLoopbackAddress || it.isAnyLocalAddress || it.isMulticastAddress
            }.sortedBy { it.address.size }
            // SoftAP interfaces can be absent from ConnectivityManager's app-visible Networks.
            // Limit this fallback to local addresses on Wi-Fi interfaces, not cellular or VPN.
            val localWifi = runCatching {
                NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                    .filter { it.isUp && isWifiInterface(it.name) }
                    .flatMap { it.inetAddresses.toList() }
                    .filter { it.isSiteLocalAddress || it.address.size == 16 &&
                        (it.address[0].toInt() and 0xfe) == 0xfc }
            }.getOrDefault(emptyList())
            val local = usable(localWifi + wifi).distinct()
            val routed = usable(vpn).distinct()
            // Reserve a hint for each available path before filling the compact QR budget.
            val addresses = (local.take(1) + routed.take(1) + local.drop(1) + routed.drop(1))
                .distinct().mapNotNull { it.hostAddress?.substringBefore('%') }.take(4)
            return PairingCard(artifact, service, addresses, port)
        }
    }
}

internal data class RelayHint(val server: String, val endpoint: UUID, val code: String?) {
    fun json(): JSONObject = JSONObject().put("s", server).put("e", endpoint.toString())
        .put("c", code ?: JSONObject.NULL)

    override fun toString() = "RelayHint(<redacted>)"

    companion object {
        fun decode(json: JSONObject): RelayHint = RelayHint(
            relayOrigin(json.getString("s")), UUID.fromString(json.getString("e")),
            if (json.isNull("c")) null else json.getString("c").also { code ->
                require(code.matches(Regex("[A-Za-z0-9-]{4,64}")))
            },
        )
    }
}

internal fun relayOrigin(raw: String): String {
    require(raw.length in 1..200)
    val address = URI(raw.trim())
    require(address.scheme.equals("https", true) && address.host != null && address.userInfo == null &&
        address.rawQuery == null && address.rawFragment == null && address.path in listOf("", "/") &&
        (address.port == -1 || address.port in 1..65535))
    return URI("https", null, address.host.lowercase(java.util.Locale.ROOT),
        if (address.port == 443) -1 else address.port, null, null, null).toString()
}
