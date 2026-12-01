package app.pumping.sync.preview

import android.content.Context
import android.net.ConnectivityManager
import java.net.InetAddress
import android.net.NetworkCapabilities
import org.json.JSONArray
import org.json.JSONObject

/** Unsigned route hints around the unchanged E2EE artifact. Never a source of peer identity. */
internal data class PairingCard(
    val artifact: String,
    val service: String,
    val addresses: List<String>,
    val port: Int,
) {
    fun encode(): String = JSONObject().put("p", 1).put("e", artifact).put("n", service)
        .put("a", JSONArray(addresses)).put("t", port).toString()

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
            }.distinct(), port)
        }

        fun forListener(context: Context, artifact: String, service: String, port: Int): PairingCard {
            val connectivity = context.getSystemService(ConnectivityManager::class.java)
            val network = connectivity.activeNetwork
            val addresses = if (connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
                connectivity.getLinkProperties(network)?.linkAddresses.orEmpty().map { it.address }
                    .filterNot { it.isLinkLocalAddress || it.isLoopbackAddress || it.isAnyLocalAddress || it.isMulticastAddress }
                    .sortedBy { it.address.size }.mapNotNull { it.hostAddress?.substringBefore('%') }.distinct().take(4)
            } else emptyList()
            return PairingCard(artifact, service, addresses, port)
        }
    }
}
