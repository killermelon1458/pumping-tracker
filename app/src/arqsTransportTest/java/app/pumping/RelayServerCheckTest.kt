package app.pumping

import androidx.test.core.app.ApplicationProvider
import app.pumping.sync.preview.OperationalPreviewRelay
import java.nio.file.Files
import java.security.KeyStore
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The relay server check is unauthenticated, needs no registration and never registers as a side effect. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PumpingApp::class)
class RelayServerCheckTest {
    @Test fun healthCheckUsesOnlyThePublicEndpoint() = runBlocking {
        val cert = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val store = Files.createTempFile("pumping-relay-health", ".p12")
        val trustKey = "javax.net.ssl.trustStore"
        val passwordKey = "javax.net.ssl.trustStorePassword"
        val oldStore = System.getProperty(trustKey)
        val oldPassword = System.getProperty(passwordKey)
        try {
            val keys = KeyStore.getInstance("PKCS12")
            keys.load(null, null)
            keys.setCertificateEntry("fixture", cert.certificate)
            Files.newOutputStream(store).use { keys.store(it, "synthetic-fixture".toCharArray()) }
            System.setProperty(trustKey, store.toString())
            System.setProperty(passwordKey, "synthetic-fixture")
            MockWebServer().use { server ->
                server.useHttps(HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory(), false)
                val relay = OperationalPreviewRelay(ApplicationProvider.getApplicationContext(), {}, "arqshealth")
                val origin = server.url("/").toString()
                server.enqueue(MockResponse().setBody("""{"status":"ok","time":"2026-12-08T00:00:00Z"}"""))
                assertTrue(relay.checkServer(origin))
                val request = server.takeRequest()
                assertEquals("GET", request.method)
                assertEquals("/health", request.path)
                assertNull(request.getHeader("Authorization"))
                server.enqueue(MockResponse().setBody("""{"status":"degraded","time":"2026-12-08T00:00:00Z"}"""))
                assertFalse(relay.checkServer(origin))
                assertEquals(2, server.requestCount)
                // No registration or enablement happened.
                assertFalse(relay.enabled())
                assertNull(relay.configuredOrigin())
            }
        } finally {
            if (oldStore == null) System.clearProperty(trustKey) else System.setProperty(trustKey, oldStore)
            if (oldPassword == null) System.clearProperty(passwordKey) else System.setProperty(passwordKey, oldPassword)
            Files.deleteIfExists(store)
        }
    }
}
