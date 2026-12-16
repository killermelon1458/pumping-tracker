package app.pumping

import app.pumping.sync.preview.RelayProofBinding
import app.pumping.sync.preview.RelayProofStep
import app.pumping.sync.preview.RelayRepairCode
import app.pumping.sync.preview.RelayRepairProof
import app.pumping.sync.preview.RelayRepairSession
import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import us.voidpoint.arqs.Link

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35], application = PumpingApp::class)
class RelayRepairProtocolTest {
    private val origin = "https://relay.example.test"
    private val binding = RelayProofBinding(origin, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
        UUID.randomUUID(), "a".repeat(64))
    private val hello = RelayRepairProof(RelayProofStep.HELLO, binding, null)
    private val issuer = RelayRepairSession("issuer-peer", 100, binding.codeDigest, 2, 8)
    private val redeemer = RelayRepairSession("redeemer-peer", 100, binding.codeDigest, outgoing = hello)

    @Test fun proofRequiresReciprocalChallengeAndResumesFromPersistedState() {
        val offer = RelayRepairSession.decode(issuer.advance(hello).encode())
        val challenge = requireNotNull(offer.outgoing)
        assertEquals(RelayProofStep.CHALLENGE, challenge.step)
        assertFalse(offer.expects(hello))
        val answer = redeemer.advance(challenge)
        val confirm = requireNotNull(answer.outgoing)
        assertFalse(offer.expects(confirm.copy(challenge = UUID.randomUUID())))
        assertFalse(offer.expects(confirm.copy(binding = binding.copy(link = UUID.randomUUID()))))
        assertFalse(offer.expects(confirm.copy(binding = binding.copy(origin = "https://wrong.example.test"))))
        assertFalse(offer.expects(confirm.copy(binding = binding.copy(redeemer = UUID.randomUUID()))))
        assertFalse(answer.promote)
        val finish = requireNotNull(offer.advance(confirm).outgoing)
        assertEquals(RelayProofStep.FINISH, finish.step)
        assertEquals(finish, RelayRepairProof.decode(finish.json()))
        assertTrue(RelayRepairSession.decode(answer.encode()).advance(finish).promote)
        assertFalse(answer.expects(challenge))
    }

    @Test fun issuerMatchesOnlyExactNewActiveLinkAndCode() {
        val link = Link(binding.link, binding.issuer, binding.redeemer, "bidirectional", Instant.ofEpochMilli(3), "active")
        assertTrue(issuer.matchesIssuedLink(binding, link))
        assertFalse(issuer.matchesIssuedLink(binding, link.copy(createdAt = Instant.ofEpochMilli(1))))
        assertFalse(issuer.matchesIssuedLink(binding, link.copy(createdAt = Instant.ofEpochMilli(9))))
        assertFalse(issuer.matchesIssuedLink(binding, link.copy(linkId = UUID.randomUUID())))
        assertFalse(issuer.matchesIssuedLink(binding, link.copy(status = "revoked")))
        assertFalse(issuer.expects(hello.copy(binding = binding.copy(codeDigest = "b".repeat(64)))))
    }

    @Test fun qrChecksCanonicalOriginAndManualAcceptsTheSameCode() {
        val qr = RelayRepairCode(origin, "AB12-CD34")
        assertEquals("AB12-CD34", RelayRepairCode.decode(qr.qr(), origin).code)
        assertEquals("AB12-CD34", RelayRepairCode.manual(" ab12-cd34 "))
        assertTrue(runCatching { RelayRepairCode.decode(qr.qr(), "https://wrong.example.test") }.isFailure)
        assertTrue(runCatching { RelayRepairCode.decode(qr.qr().replace("\"repair\":1", "\"repair\":2"), origin) }.isFailure)
        assertTrue(runCatching { RelayRepairCode.manual("https://relay.example.test/?code=abc") }.isFailure)
    }
}
