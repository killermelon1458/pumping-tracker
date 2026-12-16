package app.pumping.sync.transport

import app.pumping.observability.*
import java.io.Closeable
import java.util.Base64
import java.util.UUID
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import us.voidpoint.arqs.ARQSClient
import us.voidpoint.arqs.ARQSConnectionError
import us.voidpoint.arqs.ARQSHTTPError
import us.voidpoint.arqs.AckStatus
import us.voidpoint.arqs.Delivery
import us.voidpoint.arqs.PacketSendResult
import us.voidpoint.arqs.TransportPolicy

internal fun Exception.arqsRouteMissing(): Boolean =
    this is ARQSHTTPError && when (statusCode) {
        403 -> detail in setOf("no active directed route", "destination endpoint not active", "destination node not active")
            .map(::JsonPrimitive)
        404 -> detail == JsonPrimitive("destination endpoint not found")
        else -> false
    }

internal fun Exception.arqsRegistrationDenied(): Boolean =
    this is ARQSHTTPError && when (statusCode) {
        401 -> detail == JsonPrimitive("invalid api key")
        403 -> detail in setOf("node revoked", "node disabled", "node blacklisted").map(::JsonPrimitive)
        else -> false
    }

internal fun Exception.arqsMetricResult(): ResultCode = when (this) {
    is ARQSConnectionError -> ResultCode.DISCONNECTED
    is ARQSHTTPError -> when (statusCode) {
        401 -> ResultCode.PERMISSION
        403 -> if (arqsRouteMissing()) ResultCode.UNAVAILABLE else ResultCode.PERMISSION
        404, 409, 410, 422 -> ResultCode.UNAVAILABLE
        408, 504 -> ResultCode.TIMEOUT
        429 -> ResultCode.BUSY
        else -> ResultCode.FAILURE
    }
    else -> metricResult()
}

/**
 * The relay mailbox operations used by a synchronization cycle. [ArqsCarrier] is the production implementation;
 * host tests model the bounded inbox with it. Acknowledging removes a delivery from the queue and is unrelated
 * to any application-level receipt.
 */
internal interface RelayMailbox {
    suspend fun send(from: UUID, to: UUID, attemptId: UUID, wireBytes: ByteArray): PacketSendResult
    suspend fun poll(): List<Delivery>
    suspend fun envelopeFromPinnedPeer(delivery: Delivery, local: UUID, remote: UUID): ByteArray?
    suspend fun acknowledge(deliveryId: UUID, disposition: AckStatus)
}

/** Optional, debug-only asynchronous carrier. Calling send does not establish delivery or trust. */
internal class ArqsCarrier(
    httpsEndpoint: String,
    apiKey: String,
    private val packetBodyBudget: Int = DEFAULT_BYTES,
    private val observe: (ObservationEvent) -> Unit = {},
) : RelayMailbox, Closeable {
    init {
        require(httpsEndpoint.startsWith("https://", ignoreCase = true))
        require(apiKey.isNotBlank() && packetBodyBudget in 1..DEFAULT_BYTES)
    }

    private val client = ARQSClient(httpsEndpoint, apiKey, timeout = 10.0,
        transportPolicy = TransportPolicy.REQUIRE_HTTPS, allowLocalHttpAuth = false).apply {
        maxResponseBytes = RESPONSE_BYTES
        maxWireResponseBytes = RESPONSE_BYTES
    }

    override suspend fun send(from: UUID, to: UUID, attemptId: UUID, wireBytes: ByteArray): PacketSendResult =
        measure(Observation.RELAY_SEND, wireBytes.size, { result ->
            if (result.result.equals("duplicate", ignoreCase = true)) ResultCode.DUPLICATE else ResultCode.QUEUED
        }) {
            client.sendPacket(from, to, body = encode(wireBytes, packetBodyBudget), headers = headers,
                packetId = attemptId)
        }

    suspend fun sendRepair(from: UUID, to: UUID, packet: UUID, wire: ByteArray): PacketSendResult =
        client.sendPacket(from, to, body = encode(wire, packetBodyBudget), headers = repairHeaders,
            ttlSeconds = 600, packetId = packet)

    fun isRepair(delivery: Delivery): Boolean = delivery.packet.headers["pumping-control"] == JsonPrimitive("relay-repair-v1")

    override suspend fun poll(): List<Delivery> = measure(Observation.RELAY_POLL, null,
        { if (it.isEmpty()) ResultCode.EMPTY else ResultCode.SUCCESS }) {
        client.pollInbox(wait = 0, limit = 2)
    }

    private suspend fun <T> measure(
        operation: Observation, bytes: Int?, outcome: (T) -> ResultCode, request: suspend () -> T,
    ): T {
        val start = System.nanoTime()
        try {
            val result = request()
            observe(ObservationEvent(operation, outcome(result), PathKind.ARQS,
                durationMs = (System.nanoTime() - start) / 1_000_000, bytes = bytes))
            return result
        } catch (failure: Exception) {
            observe(ObservationEvent(operation, failure.arqsMetricResult(), PathKind.ARQS,
                durationMs = (System.nanoTime() - start) / 1_000_000))
            throw failure
        }
    }

    fun envelope(delivery: Delivery, repair: Boolean = false): ByteArray {
        val packet = delivery.packet
        if (packet.version != 1 || packet.toEndpointId != delivery.destinationEndpointId ||
            packet.data.isNotEmpty() || packet.meta.isNotEmpty() ||
            (if (repair) repairHeaders else headers).any { (key, value) -> packet.headers[key] != value }) {
            throw TransportException(TransportFailure.INVALID_FRAME)
        }
        return decode(packet.body, packetBodyBudget)
    }

    override suspend fun envelopeFromPinnedPeer(delivery: Delivery, local: UUID, remote: UUID): ByteArray? {
        val packet = delivery.packet
        val usable = packet.fromEndpointId == remote && packet.toEndpointId == local &&
            delivery.destinationEndpointId == local
        if (usable && !isRepair(delivery)) {
            try { return envelope(delivery) }
            catch (_: TransportException) { /* Permanently invalid carrier frame. */ }
        }
        // The authenticated inbox cannot use this delivery. Retaining it can block later messages.
        acknowledge(delivery.deliveryId, AckStatus.RECEIVED)
        return null
    }

    /** The caller may acknowledge only after the normative acceptance or custody condition. */
    override suspend fun acknowledge(deliveryId: UUID, disposition: AckStatus) {
        measure(Observation.RELAY_ACK, null, { ResultCode.SUCCESS }) {
            client.ackDelivery(deliveryId, disposition)
        }
    }

    override fun close() = client.close()

    companion object {
        const val DEFAULT_BYTES = 180 * 1024
        private const val RESPONSE_BYTES = 640L * 1024
        val headers = JsonObject(mapOf(
            "arqs_envelope" to JsonPrimitive("v1"),
            "arqs_type" to JsonPrimitive("encrypted.v1"),
            "content_type" to JsonPrimitive("application/octet-stream"),
            "content_transfer_encoding" to JsonPrimitive("base64"),
            "content_encoding" to JsonPrimitive("identity"),
            "encryption" to JsonPrimitive("hpke-ed25519.v1"),
        ))

        private val repairHeaders = JsonObject(headers + ("pumping-control" to JsonPrimitive("relay-repair-v1")))

        fun encode(bytes: ByteArray, budget: Int): String {
            if (bytes.size !in 1..budget) throw TransportException(TransportFailure.INVALID_FRAME)
            return Base64.getEncoder().encodeToString(bytes)
        }

        fun decode(body: String?, budget: Int): ByteArray {
            if (body.isNullOrEmpty() || body.length > 4 * ((budget + 2) / 3)) {
                throw TransportException(TransportFailure.INVALID_FRAME)
            }
            val decoded = try {
                Base64.getDecoder().decode(body)
            } catch (failure: IllegalArgumentException) {
                throw TransportException(TransportFailure.INVALID_FRAME, failure)
            }
            if (encode(decoded, budget) != body) throw TransportException(TransportFailure.INVALID_FRAME)
            return decoded
        }
    }
}
