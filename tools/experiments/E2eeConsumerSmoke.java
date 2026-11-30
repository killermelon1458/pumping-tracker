import java.nio.file.Path;
import us.voidpoint.arqs.e2ee.*;
import us.voidpoint.arqs.e2ee.testing.*;

/** Host-only experiment. Never packaged in Android and used only with synthetic fixtures. */
public final class E2eeConsumerSmoke {
    public static void main(String[] args) throws Exception {
        var context = ApplicationContext.of("app.pumping.synthetic.jvm");
        var local = new InsecureTestKeyProtector();
        var sender = E2ee.initialize(new InMemorySecurityStore(), local, context);
        var recipientPath = Path.of(args[0]).resolve("recipient");
        var recipient = E2ee.initialize(FileSecurityStore.create(recipientPath), local, context);
        var invitation = (InspectedInvitation) recipient.inspect(sender.createInvitation(60_000L).text());
        var accepted = recipient.acceptInvitation(invitation, PairingApproval.of(invitation.getPeerIdentityId()));
        var response = (InspectedResponse) sender.inspect(accepted.responseText());
        var paired = sender.completePairing(response, PairingApproval.of(response.getPeerIdentityId()));
        var envelope = sender.seal(paired.getRelationshipId(), new byte[] {19, -24, 0, 36}).envelopeBytes();

        var inbox = new TestInbox();
        inbox.setFailNext(1);
        var message = recipient.open(envelope).getVerifiedMessage();
        var interrupted = recipient.acceptVerified(message, inbox);
        if (interrupted.getOutcome() != ReceiveOutcome.TRANSIENT
                || interrupted.getCategory() != ErrorCategory.APPLICATION_FAILURE)
            throw new AssertionError("expected retryable application transaction failure");
        var reopened = E2ee.load(FileSecurityStore.open(recipientPath), local);
        if (reopened.acceptVerified(reopened.open(envelope).getVerifiedMessage(), inbox).getOutcome()
                != ReceiveOutcome.ACCEPTED) throw new AssertionError("failed transaction was not rolled back");
        var restarted = E2ee.load(FileSecurityStore.open(recipientPath), local);
        if (restarted.acceptVerified(restarted.open(envelope).getVerifiedMessage(), inbox).getOutcome()
                != ReceiveOutcome.DUPLICATE) throw new AssertionError("durable replay state did not survive reopening");
        if (inbox.getInvocations().get() != 2) throw new AssertionError("duplicate entered the inbox handler");
        System.out.println("Synthetic JVM consumer: rollback, durable acceptance and duplicate suppression passed");
    }
}
