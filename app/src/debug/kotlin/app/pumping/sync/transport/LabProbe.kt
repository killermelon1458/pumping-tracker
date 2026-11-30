package app.pumping.sync.transport

/** Fixed synthetic protocol. Lab IDs distinguish installations and confer no trust. */
internal object LabProbe {
    private const val SERVICE_PREFIX = "Pumping Lab "
    private val identifier = Regex("[0-9a-f]{12}")

    fun serviceName(id: String) = SERVICE_PREFIX + id
    fun serviceId(name: String): String? =
        if (name.startsWith(SERVICE_PREFIX)) name.removePrefix(SERVICE_PREFIX)
            .take(12).takeIf(identifier::matches) else null

    fun request(id: String) = "PTL2?$id".encodeToByteArray()
    fun requester(bytes: ByteArray): String? =
        if (bytes.size == 17) bytes.decodeToString().takeIf { it.startsWith("PTL2?") }
            ?.substring(5)?.takeIf(identifier::matches) else null

    fun reply(requester: String, host: String) = "PTL2!$requester$host".encodeToByteArray()

    fun responder(bytes: ByteArray, requester: String, expected: String?): String? {
        if (bytes.size != 29) return null
        val text = bytes.decodeToString()
        if (!text.startsWith("PTL2!$requester")) return null
        val host = text.substring(17)
        return host.takeIf { identifier.matches(it) && (expected == null || (it == expected && it != requester)) }
    }
}
