package app.pumping

import app.pumping.sync.transport.LabProbe
import org.junit.Assert.*
import org.junit.Test

class LabProbeTest {
    private val local = "001122334455"
    private val remote = "aabbccddeeff"

    @Test fun nsdRequiresTheAdvertisedRemoteIdAndRejectsSelfEvenWithAValidReply() {
        assertEquals(remote, LabProbe.serviceId(LabProbe.serviceName(remote)))
        assertEquals(remote, LabProbe.serviceId("${LabProbe.serviceName(remote)} (2)"))
        assertNull(LabProbe.serviceId("Pumping sync"))
        assertNull(LabProbe.responder(LabProbe.reply(local, local), local, remote))
        assertNull(LabProbe.responder(LabProbe.reply(local, local), local, local))
        assertEquals(remote, LabProbe.responder(LabProbe.reply(local, remote), local, remote))
    }

    @Test fun onlyFixedSyntheticMessagesAreParsedAndManualLoopbackRemainsDistinguishable() {
        assertEquals(local, LabProbe.requester(LabProbe.request(local)))
        assertEquals(local, LabProbe.responder(LabProbe.reply(local, local), local, null))
        assertNull(LabProbe.requester(ByteArray(17)))
        assertNull(LabProbe.requester(LabProbe.request(local) + ByteArray(1)))
        assertNull(LabProbe.responder(LabProbe.reply(remote, local), local, null))
    }
}
