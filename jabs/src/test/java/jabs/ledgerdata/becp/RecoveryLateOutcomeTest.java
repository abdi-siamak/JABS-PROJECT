package jabs.ledgerdata.becp;

import static org.junit.Assert.*;

import java.util.HashMap;
import org.junit.Test;

public class RecoveryLateOutcomeTest {

    private RecoveryEntry entry() {
        // Sender: (8,2), receiver: (4,8).
        // Push: (4,1), Pull: (2,4).
        return new RecoveryEntry(
                null, 1, 2,
                2.0, 4.0,
                4.0, 1.0,
                new HashMap<>(),
                new HashMap<>());
    }

    @Test
    public void lateSuccessMustUndoProvisionalRollbackExactlyOnce() {
        RecoveryEntry entry = entry();

        assertTrue(entry.transitionRecoveryExchangeState(
                RecoveryExchangeState.PROVISIONALLY_RESTORED));
        assertFalse(entry.isRecoveryExchangeTerminal());

        double receiverValue = 6.0
                + entry.getReplicaValue()
                - entry.getIncomingPushValue();

        double receiverWeight = 5.0
                + entry.getReplicaWeight()
                - entry.getIncomingPushWeight();

        int direction = entry.resolveFromSender(true);

        assertEquals(-1, direction);

        receiverValue += direction
                * (entry.getReplicaValue() - entry.getIncomingPushValue());

        receiverWeight += direction
                * (entry.getReplicaWeight() - entry.getIncomingPushWeight());

        assertEquals(12.0, 6.0 + receiverValue, 1e-12);
        assertEquals(10.0, 5.0 + receiverWeight, 1e-12);
        assertEquals(
                RecoveryExchangeState.MERGED,
                entry.getRecoveryExchangeState());

        assertEquals(0, entry.resolveFromSender(true));
    }

    @Test
    public void abortAfterProvisionalRollbackMustNotRestoreAgain() {
        RecoveryEntry entry = entry();

        entry.transitionRecoveryExchangeState(
                RecoveryExchangeState.PROVISIONALLY_RESTORED);

        assertEquals(0, entry.resolveFromSender(false));
        assertEquals(
                RecoveryExchangeState.RESTORED,
                entry.getRecoveryExchangeState());

        assertEquals(0, entry.resolveFromSender(false));
    }

    @Test
    public void abortBeforeReceiverTimeoutMustRollBackOnce() {
        RecoveryEntry entry = entry();

        assertEquals(1, entry.resolveFromSender(false));
        assertEquals(0, entry.resolveFromSender(false));
    }

    @Test
    public void successBeforeReceiverTimeoutMustKeepMass() {
        RecoveryEntry entry = entry();

        assertEquals(0, entry.resolveFromSender(true));
        assertEquals(
                RecoveryExchangeState.MERGED,
                entry.getRecoveryExchangeState());

        assertEquals(0, entry.resolveFromSender(true));
    }

    @Test
    public void provisionalTimeoutCannotBeAppliedTwice() {
        RecoveryEntry entry = entry();

        assertTrue(entry.transitionRecoveryExchangeState(
                RecoveryExchangeState.PROVISIONALLY_RESTORED));

        assertFalse(entry.transitionRecoveryExchangeState(
                RecoveryExchangeState.PROVISIONALLY_RESTORED));
    }

    @Test
    public void senderTimeoutRemainsIrreversible() {
        PushEntry sender = new PushEntry(
                null, 1, 1, 4.0, 1.0, new HashMap<>());

        sender.transitionRecoveryExchangeState(
                RecoveryExchangeState.RESTORED);

        assertThrows(
                IllegalStateException.class,
                () -> sender.transitionRecoveryExchangeState(
                        RecoveryExchangeState.MERGED));

        assertThrows(
                IllegalArgumentException.class,
                () -> sender.transitionRecoveryExchangeState(
                        RecoveryExchangeState.PROVISIONALLY_RESTORED));
    }

    @Test
    public void provisionalRecoveryCanBeTerminalizedForRestart() {
        RecoveryEntry entry = entry();

        entry.transitionRecoveryExchangeState(
                RecoveryExchangeState.PROVISIONALLY_RESTORED);

        assertTrue(entry.transitionRecoveryExchangeState(
                RecoveryExchangeState.RESTORED));

        assertTrue(entry.isRecoveryExchangeTerminal());
    }
}