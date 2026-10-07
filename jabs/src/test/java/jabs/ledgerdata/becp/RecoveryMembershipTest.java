package jabs.ledgerdata.becp;

import static org.junit.Assert.*;

import org.junit.Test;

public class RecoveryMembershipTest {

    @Test
    public void freshProgressRefutesSuspicionAndStaleGossipCannotRestoreIt() {
        RecoveryMembership<Integer> a = new RecoveryMembership<>();
        RecoveryMembership<Integer> b = new RecoveryMembership<>();

        a.merge(b.snapshot(2));
        a.suspect(2, a.lastObservedHeartbeat(2));

        RecoveryMembership.Snapshot<Integer> stale = a.snapshot(1);
        assertTrue(a.suspectedMembers().contains(2));

        a.merge(b.snapshot(2));
        assertFalse(a.suspectedMembers().contains(2));

        a.merge(stale);
        assertFalse(a.suspectedMembers().contains(2));
    }

    @Test
    public void refutationPropagatesToOtherDetectors() {
        RecoveryMembership<Integer> a = new RecoveryMembership<>();
        RecoveryMembership<Integer> b = new RecoveryMembership<>();
        RecoveryMembership<Integer> c = new RecoveryMembership<>();

        a.merge(b.snapshot(2));
        a.suspect(2, 1);

        c.merge(a.snapshot(1));
        assertTrue(c.suspectedMembers().contains(2));

        a.merge(b.snapshot(2));
        c.merge(a.snapshot(1));

        assertFalse(c.suspectedMembers().contains(2));
    }

    @Test
    public void aLaterFailureCanBeSuspectedAgain() {
        RecoveryMembership<Integer> a = new RecoveryMembership<>();
        RecoveryMembership<Integer> b = new RecoveryMembership<>();

        a.merge(b.snapshot(2));
        a.suspect(2, 1);
        a.merge(b.snapshot(2));

        assertFalse(a.suspectedMembers().contains(2));

        a.suspect(2, 2);
        assertTrue(a.suspectedMembers().contains(2));
    }

    @Test
    public void packetsKeepTheEvidencePresentWhenTheyWereCreated() {
        RecoveryMembership<Integer> a = new RecoveryMembership<>();
        RecoveryMembership<Integer> b = new RecoveryMembership<>();

        RecoveryMembership.Snapshot<Integer> before = a.snapshot(1);
        a.suspect(2, 0);

        RecoveryMembership<Integer> c = new RecoveryMembership<>();
        c.merge(before);

        assertTrue(c.suspectedMembers().isEmpty());

        assertThrows(
                UnsupportedOperationException.class,
                () -> before.suspicions().put(2, 0L));

        // Successive snapshots advance the sender's counter.
        assertTrue(b.snapshot(2).heartbeat() < b.snapshot(2).heartbeat());
    }

    @Test
    public void delayedPublicationCannotInvalidateNewerProgress() {
        RecoveryMembership<Integer> a = new RecoveryMembership<>();
        RecoveryMembership<Integer> b = new RecoveryMembership<>();

        a.merge(b.snapshot(2));
        long timeoutEvidence = a.lastObservedHeartbeat(2);

        a.merge(b.snapshot(2));
        a.suspect(2, timeoutEvidence);

        assertFalse(a.suspectedMembers().contains(2));
    }

    @Test
    public void duplicateAndReorderedEvidenceIsIdempotent() {
        RecoveryMembership<Integer> a = new RecoveryMembership<>();
        RecoveryMembership<Integer> b = new RecoveryMembership<>();

        RecoveryMembership.Snapshot<Integer> old = b.snapshot(2);
        RecoveryMembership.Snapshot<Integer> fresh = b.snapshot(2);

        a.merge(fresh);
        a.merge(old);
        a.merge(fresh);

        assertEquals(2L, a.lastObservedHeartbeat(2));

        a.suspect(2, 1);
        assertFalse(a.suspectedMembers().contains(2));
    }
}