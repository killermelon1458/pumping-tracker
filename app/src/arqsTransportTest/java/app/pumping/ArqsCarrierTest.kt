package app.pumping

import app.pumping.sync.transport.ArqsCarrier
import app.pumping.sync.transport.TransportException
import app.pumping.sync.transport.arqsMetricResult
import app.pumping.sync.transport.arqsRegistrationDenied
import app.pumping.sync.transport.arqsRouteMissing
import java.nio.file.Files
import java.security.KeyStore
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test
import us.voidpoint.arqs.AckStatus

class ArqsCarrierTest {
    @Test fun relayMetricsDistinguishConnectionAuthenticationAndPeerRouting() {
        fun rejected(status: Int, reason: String) =
            us.voidpoint.arqs.ARQSHTTPError(status, kotlinx.serialization.json.JsonPrimitive(reason), null, "")

        assertEquals(app.pumping.observability.ResultCode.DISCONNECTED,
            us.voidpoint.arqs.ARQSConnectionError("test").arqsMetricResult())
        assertEquals(app.pumping.observability.ResultCode.PERMISSION,
            rejected(401, "test").arqsMetricResult())
        assertEquals(app.pumping.observability.ResultCode.PERMISSION,
            rejected(403, "test").arqsMetricResult())
        assertEquals(app.pumping.observability.ResultCode.UNAVAILABLE,
            rejected(403, "no active directed route").arqsMetricResult())
        assertTrue(rejected(404, "destination endpoint not found").arqsRouteMissing())
        assertTrue(rejected(403, "destination node not active").arqsRouteMissing())
        assertFalse(rejected(404, "not found").arqsRouteMissing())
        assertFalse(rejected(503, "temporarily unavailable").arqsRouteMissing())
        assertTrue(rejected(403, "node revoked").arqsRegistrationDenied())
        assertTrue(rejected(401, "invalid api key").arqsRegistrationDenied())
        assertFalse(rejected(403, "no active directed route").arqsRegistrationDenied())
    }

    @Test fun mappingRejectsInvalidEncodingAndRequiresHttps() {
        val sample = byteArrayOf(-6)
        assertEquals("+g==", ArqsCarrier.encode(sample, 1))
        assertArrayEquals(sample, ArqsCarrier.decode("+g==", 1))
        for (bad in listOf("+g", "-g==", "+g== ", "+h==", "+gAAAA==")) {
            assertThrows(TransportException::class.java) { ArqsCarrier.decode(bad, 1) }
        }
        assertThrows(IllegalArgumentException::class.java) { ArqsCarrier("http://localhost", "synthetic") }
    }

    @Test fun hardenedClientUsesHttpsAndLeavesAcknowledgementToCaller() = runBlocking {
        val cert = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val store = Files.createTempFile("pumping-arqs-fixture", ".p12")
        val trustKey = "javax.net.ssl.trustStore"
        val passwordKey = "javax.net.ssl.trustStorePassword"
        val oldStore = System.getProperty(trustKey)
        val oldPassword = System.getProperty(passwordKey)
        val password = "synthetic-fixture"
        try {
            val keys = KeyStore.getInstance("PKCS12")
            keys.load(null, null)
            keys.setCertificateEntry("fixture", cert.certificate)
            Files.newOutputStream(store).use { keys.store(it, password.toCharArray()) }
            System.setProperty(trustKey, store.toString())
            System.setProperty(passwordKey, password)
            MockWebServer().use { server ->
                server.useHttps(HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory(), false)
                val sender = UUID.randomUUID()
                val recipient = UUID.randomUUID()
                val packet = UUID.randomUUID()
                val delivery = UUID.randomUUID()
                val data = byteArrayOf(10, 0, -1)
                ArqsCarrier(server.url("/").toString(), "synthetic-key").use { carrier ->
                    server.enqueue(MockResponse().setBody("""{"result":"accepted","packet_id":"$packet"}"""))
                    assertEquals(packet, carrier.send(sender, recipient, packet, data).packetId)
                    val sent = server.takeRequest()
                    assertEquals("/packets", sent.path)
                    val json = Json.parseToJsonElement(sent.body.readUtf8()).jsonObject
                    assertEquals(ArqsCarrier.headers, json.getValue("headers"))
                    assertEquals("{}", json.getValue("data").toString())
                    assertEquals("{}", json.getValue("meta").toString())
                    assertEquals(ArqsCarrier.encode(data, 16), json.getValue("body").jsonPrimitive.content)
                    val timestamp = "2026-01-01T00:00:00Z"
                    server.enqueue(MockResponse().setBody("""
                        {"deliveries":[{"delivery_id":"$delivery","destination_endpoint_id":"$recipient",
                        "queued_at":"$timestamp","state":"queued","packet":{
                        "packet_id":"$packet","version":1,"from_endpoint_id":"$sender","to_endpoint_id":"$recipient",
                        "headers":${ArqsCarrier.headers},"body":"${ArqsCarrier.encode(data, 16)}",
                        "data":{},"meta":{},"created_at":"$timestamp"}}]}
                    """.trimIndent()))
                    val received = carrier.poll().single()
                    assertArrayEquals(data, carrier.envelope(received))
                    assertEquals(2, server.requestCount)
                    assertTrue(server.takeRequest().path!!.startsWith("/inbox"))
                    val rejectedDeliveries = listOf(
                        received.copy(packet = received.packet.copy(fromEndpointId = UUID.randomUUID())),
                        received.copy(packet = received.packet.copy(headers = kotlinx.serialization.json.JsonObject(emptyMap()))),
                        received.copy(destinationEndpointId = UUID.randomUUID()),
                    )
                    for (rejected in rejectedDeliveries) {
                        server.enqueue(MockResponse().setBody("{}"))
                        assertNull(carrier.envelopeFromPinnedPeer(rejected, recipient, sender))
                        val discarded = server.takeRequest()
                        assertEquals("/packet_ack", discarded.path)
                        assertEquals("received", Json.parseToJsonElement(discarded.body.readUtf8())
                            .jsonObject.getValue("status").jsonPrimitive.content)
                    }
                    assertArrayEquals(data, carrier.envelopeFromPinnedPeer(received, recipient, sender))
                    server.enqueue(MockResponse().setBody("{}"))
                    carrier.acknowledge(received.deliveryId, AckStatus.HANDLED)
                    val ack = server.takeRequest()
                    assertEquals("/packet_ack", ack.path)
                    assertEquals("handled", Json.parseToJsonElement(ack.body.readUtf8())
                        .jsonObject.getValue("status").jsonPrimitive.content)
                }
            }
        } finally {
            if (oldStore == null) System.clearProperty(trustKey) else System.setProperty(trustKey, oldStore)
            if (oldPassword == null) System.clearProperty(passwordKey) else System.setProperty(passwordKey, oldPassword)
            Files.deleteIfExists(store)
        }
    }
}
