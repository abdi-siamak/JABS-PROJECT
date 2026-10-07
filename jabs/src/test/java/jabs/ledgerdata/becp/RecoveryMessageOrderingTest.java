package jabs.network.node.nodes.becp;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Set;

import org.junit.Before;
import org.junit.Test;

import jabs.consensus.algorithm.BECP;
import jabs.ledgerdata.Gossip;
import jabs.ledgerdata.becp.*;
import jabs.network.message.GossipMessageBuilder;
import jabs.network.networks.becp.BECPLocalLANNetwork;
import jabs.scenario.BECPScenario;
import jabs.simulator.Simulator;
import jabs.simulator.randengine.RandomnessEngine;

public class RecoveryMessageOrderingTest {

    @Before
    public void enabled() {
        assumeTrue(BECP.REAP_PLUS && !BECP.SSEP && BECP.PTP_VOTE_GATE);

        BECPScenario.directory =
                new java.io.File("target/recovery-ordering-test");
        BECPScenario.directory.mkdirs();
    }

    private BECPNode node(int id) {
        BECPNode node = new BECPNode(
                new Simulator(),
                new BECPLocalLANNetwork(new RandomnessEngine(1L)),
                id,
                1_000_000L,
                1_000_000L,
                4.0,
                8.0,
                0, 0, 0, 0, 0);

        node.initializeVotingMembership(Set.of(0, 1, 2));
        return node;
    }

    private void deliver(BECPNode receiver, Gossip gossip) {
        ((BECP<?, ?>) receiver.getConsensusAlgorithm())
                .newIncomingGossip(gossip);
    }

    private Gossip push(
            BECPNode origin,
            RecoveryExchangeId id,
            boolean rePush,
            boolean success) {
        return new GossipMessageBuilder()
                .setCycleNumber(1)
                .setValue(4.0)
                .setWeight(1.0)
                .setCriticalPushFlag(true)
                .setRecoveryExchangeId(id)
                .setRecoveryRePush(rePush)
                .setIsReceivedPull(success)
                .setNeighborsLocalCache(new ArrayList<>())
                .setBlockLocalCache(new HashMap<>())
                .setCrashedNodes(origin.getCrashedNodes())
                .setJoinedNodes(origin.getJoinedNodes())
                .buildPushGossip(origin, 0);
    }

    private RecoveryEntry entry(BECPNode origin) {
        return new RecoveryEntry(
                origin, 1, 2,
                2.0, 4.0,
                4.0, 1.0,
                new HashMap<>(),
                new HashMap<>());
    }

    @Test
    public void abortBeforeOriginalPushBlocksDelayedAndDuplicateOriginals() {
        BECPNode origin = node(0);
        BECPNode receiver = node(1);

        RecoveryExchangeId id = new RecoveryExchangeId(0, 1, 0);
        Gossip delayedOriginal = push(origin, id, false, false);

        deliver(receiver, push(origin, id, true, false));
        deliver(receiver, delayedOriginal);
        deliver(receiver, push(origin, id, false, false));

        assertEquals(4.0, receiver.getValue(), 1e-12);
        assertEquals(8.0, receiver.getWeight(), 1e-12);
        assertTrue(receiver.isRecoveryExchangeCompleted(id));
        assertTrue(receiver.getRecoveryExchangeCache().isEmpty());
    }

    @Test
    public void lateSuccessRepairsSystemMassAndDuplicateSuccessHasNoEffect() {
        BECPNode origin = node(0);
        BECPNode receiver = node(1);

        RecoveryExchangeId id = new RecoveryExchangeId(0, 1, 0);
        RecoveryEntry entry = entry(origin);

        entry.transitionRecoveryExchangeState(
                RecoveryExchangeState.PROVISIONALLY_RESTORED);
        receiver.getRecoveryExchangeCache().put(id, entry);

        deliver(receiver, push(origin, id, true, true));

        assertEquals(6.0, receiver.getValue(), 1e-12);
        assertEquals(5.0, receiver.getWeight(), 1e-12);

        deliver(receiver, push(origin, id, true, true));

        assertEquals(6.0, receiver.getValue(), 1e-12);
        assertEquals(5.0, receiver.getWeight(), 1e-12);
        assertTrue(entry.getReplicaBlockCache().isEmpty());
        assertTrue(entry.getIncomingPushBlockCache().isEmpty());
        assertTrue(receiver.isRecoveryExchangeCompleted(id));
    }

    @Test
    public void lateAbortDoesNotRepeatProvisionalRollback() {
        BECPNode origin = node(0);
        BECPNode receiver = node(1);

        RecoveryExchangeId id = new RecoveryExchangeId(0, 1, 0);
        RecoveryEntry entry = entry(origin);

        entry.transitionRecoveryExchangeState(
                RecoveryExchangeState.PROVISIONALLY_RESTORED);
        receiver.getRecoveryExchangeCache().put(id, entry);

        deliver(receiver, push(origin, id, true, false));

        assertEquals(4.0, receiver.getValue(), 1e-12);
        assertEquals(8.0, receiver.getWeight(), 1e-12);
        assertEquals(
                RecoveryExchangeState.RESTORED,
                entry.getRecoveryExchangeState());
    }

    private BECPBlock block(
            BECPNode creator,
            double vp,
            double wp,
            double va,
            double wa) {
        return new BECPBlock(
                100, 1, 0, 1,
                creator,
                creator.getNodeID(),
                BECPNode.BECP_GENESIS_BLOCK,
                BECPBlock.State.PROPAGATION,
                vp, wp, va, wa,
                0, 0, 0, 0, 0);
    }

    private ReplicaBlock replica(
            BECPBlock block,
            double vp,
            double wp,
            double va,
            double wa) {
        ReplicaBlock copy = new ReplicaBlock();

        copy.setBlockHash(block.getHash());
        copy.setVPropagation(vp);
        copy.setWPropagation(wp);
        copy.setVAgreement(va);
        copy.setWAgreement(wa);

        return copy;
    }

    @Test
    public void lateSuccessRepairsAllFourPTPMasses() {
        BECPNode origin = node(0);
        BECPNode receiver = node(1);

        BECPBlock block = block(origin, 4, 8, 6, 10);
        receiver.getBlockLocalCache().put(1, block);

        RecoveryEntry entry = entry(origin);
        entry.getReplicaBlockCache().put(
                1, replica(block, 2, 4, 3, 5));
        entry.getIncomingPushBlockCache().put(
                1, replica(block, 4, 1, 2, 3));

        entry.transitionRecoveryExchangeState(
                RecoveryExchangeState.PROVISIONALLY_RESTORED);

        RecoveryExchangeId id = new RecoveryExchangeId(0, 1, 0);
        receiver.getRecoveryExchangeCache().put(id, entry);

        deliver(receiver, push(origin, id, true, true));

        assertEquals(6.0, block.getVPropagation(), 1e-12);
        assertEquals(5.0, block.getWPropagation(), 1e-12);
        assertEquals(5.0, block.getVAgreement(), 1e-12);
        assertEquals(8.0, block.getWAgreement(), 1e-12);
    }

    @Test
    public void abortRollsBackNewCandidateEvenWhenPullContainedAnotherCandidate() {
        BECPNode origin = node(0);
        BECPNode receiver = node(1);

        BECPBlock oldCandidate = block(receiver, 4, 2, 6, 8);
        BECPBlock newCandidate = block(origin, 5, 1, 2, 3);
        receiver.getBlockLocalCache().put(1, newCandidate);

        RecoveryEntry entry = entry(origin);
        entry.getReplicaBlockCache().put(
                1, replica(oldCandidate, 2, 1, 3, 4));
        entry.getIncomingPushBlockCache().put(
                1, replica(newCandidate, 4, 1, 2, 3));

        RecoveryExchangeId id = new RecoveryExchangeId(0, 1, 0);
        receiver.getRecoveryExchangeCache().put(id, entry);

        deliver(receiver, push(origin, id, true, false));

        assertEquals(1.0, newCandidate.getVPropagation(), 1e-12);
        assertEquals(0.0, newCandidate.getWPropagation(), 1e-12);
        assertEquals(0.0, newCandidate.getVAgreement(), 1e-12);
        assertEquals(0.0, newCandidate.getWAgreement(), 1e-12);
    }

    @Test
    public void abortRemovesIncomingMassWhenNoOutboundBlockReplicaExists() {
        BECPNode origin = node(0);
        BECPNode receiver = node(1);

        BECPBlock newCandidate = block(origin, 5, 1, 2, 3);
        receiver.getBlockLocalCache().put(1, newCandidate);

        RecoveryEntry entry = entry(origin);
        entry.getIncomingPushBlockCache().put(
                1, replica(newCandidate, 4, 1, 2, 3));

        RecoveryExchangeId id = new RecoveryExchangeId(0, 1, 0);
        receiver.getRecoveryExchangeCache().put(id, entry);

        deliver(receiver, push(origin, id, true, false));

        assertEquals(1.0, newCandidate.getVPropagation(), 1e-12);
        assertEquals(0.0, newCandidate.getWPropagation(), 1e-12);
    }

    @Test
    public void liveMemberRefutesTimeoutWithoutChangingVotingQuorum() {
        BECPNode origin = node(0);
        BECPNode receiver = node(1);

        MembershipSnapshot snapshot =
                receiver.getOrCreateMembershipSnapshot(1);

        receiver.suspectRecoveryMember(origin, 0);
        receiver.getJoinedNodes().add(origin);

        assertEquals(-0.5, receiver.getEstimation(), 1e-12);

        deliver(
                receiver,
                push(origin, new RecoveryExchangeId(0, 1, 0), true, false));

        assertFalse(receiver.getCrashedNodes().contains(origin));
        assertEquals(0.5, receiver.getEstimation(), 1e-12);
        assertSame(snapshot, receiver.getMembershipSnapshot(1));
        assertEquals(2, snapshot.getQuorumSize());
    }

    @Test
    public void receivingAnotherMembersPhaseDoesNotSkipLocalReadiness() {
        BECPNode origin = node(0);
        BECPNode receiver = node(1);

        receiver.getNodeNetworkInterface().connectNetwork(
                receiver.getNetwork(),
                receiver.getNetwork().getRandom());

        receiver.getNeighborsLocalCache().add(origin);

        BECPBlock incoming = block(origin, 3, 1, 2, 1);
        incoming.setState(BECPBlock.State.CONFIRMATION);

        HashMap<Integer, BECPBlock> blocks = new HashMap<>();
        blocks.put(1, incoming);

        deliver(
                receiver,
                new GossipMessageBuilder()
                        .setCycleNumber(1)
                        .setValue(4)
                        .setWeight(1)
                        .setCriticalPushFlag(true)
                        .setRecoveryExchangeId(
                                new RecoveryExchangeId(0, 1, 0))
                        .setNeighborsLocalCache(new ArrayList<>())
                        .setBlockLocalCache(blocks)
                        .setJoinedNodes(origin.getJoinedNodes())
                        .buildPushGossip(origin, 100));

        BECPBlock local = receiver.getBlockLocalCache().get(1);

        assertEquals(BECPBlock.State.PROPAGATION, local.getState());
        assertEquals(4.0, local.getVPropagation(), 1e-12);
        assertEquals(2.0, local.getVAgreement(), 1e-12);
        assertEquals(BECPBlock.State.CONFIRMATION, incoming.getState());
        assertFalse(receiver.hasPersistentFinalVote(1));
    }
}