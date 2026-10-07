package jabs.ledgerdata.becp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import jabs.consensus.algorithm.BECP;
import jabs.network.message.GossipMessageBuilder;

import org.junit.Test;

import java.util.BitSet;
import java.util.Set;

import jabs.network.networks.becp.BECPLocalLANNetwork;
import jabs.network.node.nodes.becp.BECPNode;
import jabs.simulator.Simulator;
import jabs.simulator.randengine.RandomnessEngine;

public class FinalConfirmationSafetyTest {

    private BECPNode createNode(int nodeId) {

        Simulator simulator = new Simulator();

        RandomnessEngine randomnessEngine =
                new RandomnessEngine(12345L);

        BECPLocalLANNetwork network =
                new BECPLocalLANNetwork(randomnessEngine);

        return new BECPNode(
                simulator,
                network,
                nodeId,
                1_000_000L,
                1_000_000L,
                1.0,
                1.0,
                0.0,
                0.0,
                0.0,
                0.0,
                0.0);
    }

    private BECPBlock createBlock(
            BECPNode creator,
            int height,
            int cycleNumber) {

        return new BECPBlock(
                100,
                height,
                cycleNumber,
                cycleNumber,
                creator,
                creator.getNodeID(),
                BECPNode.BECP_GENESIS_BLOCK,
                BECPBlock.State.CONFIRMATION,
                1.0,
                1.0,
                1.0,
                1.0,
                0.0,
                0.0,
                0.0,
                0.0,
                0.0);
    }

    @Test
    public void duplicateConfirmationFromSameNodeCountsOnlyOnce() {

        BECPNode receiver = createNode(0);
        BECPNode confirmer = createNode(1);

        BECPBlock block =
                createBlock(confirmer, 1, 1);

        assertTrue(
                receiver.recordFinalConfirmation(
                        1,
                        block,
                        confirmer.getNodeID()));

        assertFalse(
                receiver.recordFinalConfirmation(
                        1,
                        block,
                        confirmer.getNodeID()));

        assertEquals(
                1,
                receiver.getFinalConfirmationCount(
                        1,
                        block));
    }

    @Test
    public void differentConfirmersCountSeparately() {

        BECPNode receiver = createNode(0);
        BECPNode creator = createNode(1);

        BECPBlock block =
                createBlock(creator, 1, 1);

        assertTrue(
                receiver.recordFinalConfirmation(
                        1,
                        block,
                        1));

        assertTrue(
                receiver.recordFinalConfirmation(
                        1,
                        block,
                        2));

        assertEquals(
                2,
                receiver.getFinalConfirmationCount(
                        1,
                        block));
    }

    @Test
    public void sameConfirmerCannotConfirmTwoDifferentBlocksAtSameHeight() {

        BECPNode receiver = createNode(0);
        BECPNode creator = createNode(1);

        BECPBlock blockA =
                createBlock(creator, 1, 1);

        BECPBlock blockB =
                createBlock(creator, 1, 2);

        receiver.recordFinalConfirmation(
                1,
                blockA,
                7);

        assertThrows(
                IllegalStateException.class,
                () -> receiver.recordFinalConfirmation(
                        1,
                        blockB,
                        7));
    }

    @Test
    public void persistentFinalVoteCanBeRecordedOnlyOnce() {

        BECPNode node = createNode(3);

        BECPBlock block =
                createBlock(node, 1, 1);

        assertTrue(
                node.recordPersistentFinalVote(
                        1,
                        block));

        assertFalse(
                node.recordPersistentFinalVote(
                        1,
                        block));
    }

    @Test
    public void persistentFinalVoteCannotChangeCandidate() {

        BECPNode node = createNode(3);

        BECPBlock blockA =
                createBlock(node, 1, 1);

        BECPBlock blockB =
                createBlock(node, 1, 2);

        node.recordPersistentFinalVote(
                1,
                blockA);

        assertThrows(
                IllegalStateException.class,
                () -> node.recordPersistentFinalVote(
                        1,
                        blockB));
    }

    @Test
    public void unavailablePersistentVoteStatePreventsNewVote() {

        BECPNode node = createNode(3);

        BECPBlock block =
                createBlock(node, 2, 1);

        node.markFinalVoteStateUnavailable(2);

        assertTrue(
                node.isFinalVoteStateUnavailable(2));

        assertFalse(
                node.recordPersistentFinalVote(
                        2,
                        block));
    }

    @Test
        public void persistentFinalVoteSurvivesCrashAndRestore() {

        BECPNode node = createNode(3);

        BECPBlock blockA =
                createBlock(node, 1, 1);

        BECPBlock blockB =
                createBlock(node, 1, 2);

        assertTrue(
                node.recordPersistentFinalVote(
                        1,
                        blockA));

        node.crash();
        node.restore();

        assertTrue(
                node.hasPersistentFinalVote(1));

        assertSame(
                blockA.getHash(),
                node.getPersistentFinalVote(1));

        assertFalse(
                node.recordPersistentFinalVote(
                        1,
                        blockA));

        assertThrows(
                IllegalStateException.class,
                () -> node.recordPersistentFinalVote(
                        1,
                        blockB));
        }

    @Test
        public void recoveryExchangeSequenceSurvivesCrashAndRestore() {

        BECPNode node = createNode(3);

        RecoveryExchangeId beforeCrash =
                node.createRecoveryExchangeId();

        node.crash();
        node.restore();

        RecoveryExchangeId afterRestore =
                node.createRecoveryExchangeId();

        assertNotEquals(
                beforeCrash,
                afterRestore);

        assertEquals(
                beforeCrash.getSenderNodeId(),
                afterRestore.getSenderNodeId());

        assertEquals(
                beforeCrash.getSequenceNumber() + 1,
                afterRestore.getSequenceNumber());
        }
    @Test
    public void volatileConfirmationEvidenceIsClearedButDurableOwnVoteRemains() {

        BECPNode node = createNode(3);
        BECPBlock block = createBlock(node, 1, 1);

        assertTrue(node.recordPersistentFinalVote(1, block));
        assertTrue(node.recordFinalConfirmation(1, block, node.getNodeID()));
        assertTrue(node.recordFinalConfirmation(1, block, 7));
        assertEquals(2, node.getFinalConfirmationCount(1, block));

        node.clearVolatileFinalConfirmations();

        assertSame(block.getHash(), node.getPersistentFinalVote(1));
        assertTrue(node.hasFinalConfirmationFrom(1, block, node.getNodeID()));
        assertFalse(node.hasFinalConfirmationFrom(1, block, 7));
        assertEquals(1, node.getFinalConfirmationCount(1, block));
    }

    @Test
    public void confirmationBitmapMergesMatchingSnapshotAndCandidate() {

        BECPNode receiver = createNode(0);
        BECPNode creator = createNode(1);
        BECPBlock block = createBlock(creator, 1, 1);

        MembershipSnapshot snapshot = new MembershipSnapshot(1, Set.of(0, 1, 2));
        receiver.addMembershipSnapshot(snapshot);

        BitSet confirmations = new BitSet();
        confirmations.set(1);
        confirmations.set(2);

        BECPConfirmationBitmap bitmap = new BECPConfirmationBitmap(
                1, block.getHash(), snapshot.getSnapshotId(), confirmations);

        receiver.mergeFinalConfirmationBitmap(block, bitmap);

        assertEquals(2, receiver.getFinalConfirmationCount(1, block));
        assertTrue(receiver.hasFinalConfirmationFrom(1, block, 1));
        assertTrue(receiver.hasFinalConfirmationFrom(1, block, 2));
    }

    @Test
    public void confirmationBitmapWithWrongSnapshotIsIgnored() {

        BECPNode receiver = createNode(0);
        BECPNode creator = createNode(1);
        BECPBlock block = createBlock(creator, 1, 1);

        MembershipSnapshot localSnapshot = new MembershipSnapshot(1, Set.of(0, 1, 2));
        MembershipSnapshot differentSnapshot = new MembershipSnapshot(1, Set.of(0, 1, 2, 3));
        receiver.addMembershipSnapshot(localSnapshot);

        BitSet confirmations = new BitSet();
        confirmations.set(1);

        BECPConfirmationBitmap bitmap = new BECPConfirmationBitmap(
                1, block.getHash(), differentSnapshot.getSnapshotId(), confirmations);

        receiver.mergeFinalConfirmationBitmap(block, bitmap);

        assertEquals(0, receiver.getFinalConfirmationCount(1, block));
    }

    @Test
    public void confirmationBitmapForDifferentCandidateIsIgnored() {

        BECPNode receiver = createNode(0);
        BECPNode creator = createNode(1);
        BECPBlock blockA = createBlock(creator, 1, 1);
        BECPBlock blockB = createBlock(creator, 1, 2);

        MembershipSnapshot snapshot = new MembershipSnapshot(1, Set.of(0, 1, 2));
        receiver.addMembershipSnapshot(snapshot);

        BitSet confirmations = new BitSet();
        confirmations.set(1);

        BECPConfirmationBitmap bitmap = new BECPConfirmationBitmap(
                1, blockB.getHash(), snapshot.getSnapshotId(), confirmations);

        receiver.mergeFinalConfirmationBitmap(blockA, bitmap);

        assertEquals(0, receiver.getFinalConfirmationCount(1, blockA));
    }

    @Test
        public void splitFinalVotesRemainBelowQuorumAfterAllVotesAreKnown() {
        BECPNode[] nodes = {createNode(0), createNode(1), createNode(2), createNode(3)
        };

        BECPBlock blockA = createBlock(nodes[0], 1, 1);
        BECPBlock blockB = createBlock(nodes[2], 1, 2);
        BECPBlock[] votes = {blockA, blockA, blockB, blockB};
        MembershipSnapshot snapshot = new MembershipSnapshot(1, Set.of(0, 1, 2, 3));
        assertNotEquals(blockA.getHash(), blockB.getHash());
        assertEquals(3, snapshot.getQuorumSize());

        // Each node permanently records its own vote.
        for (int i = 0; i < nodes.length; i++) {
                nodes[i].addMembershipSnapshot(snapshot);
                assertTrue(nodes[i].recordPersistentFinalVote(1, votes[i]));
        }

        // Every receiver learns every vote.
        for (BECPNode receiver : nodes) {
                for (int i = 0; i < nodes.length; i++) {
                assertTrue(receiver.recordFinalConfirmation(1, votes[i], nodes[i].getNodeID()));
                }

                assertEquals(2, receiver.getFinalConfirmationCount(1, blockA));
                assertEquals(2, receiver.getFinalConfirmationCount(1, blockB));
                assertTrue(receiver.getFinalConfirmationCount(1, blockA) < snapshot.getQuorumSize());
                assertTrue(receiver.getFinalConfirmationCount(1, blockB) < snapshot.getQuorumSize());
        }

        // Repeating a vote adds nothing; switching candidates is forbidden.
        for (int i = 0; i < nodes.length; i++) {
                BECPNode voter = nodes[i];
                BECPBlock original = votes[i];
                BECPBlock other = original == blockA ? blockB : blockA;

                assertFalse(voter.recordPersistentFinalVote(1, original));
                assertThrows(IllegalStateException.class, () -> voter.recordPersistentFinalVote(1, other));
                assertSame(original.getHash(), voter.getPersistentFinalVote(1));
        }
     }

     @Test
        public void minorityVoterLearnsMajorityCandidateFromPush() {
        BECPNode sender = createNode(0);
        BECPNode receiver = createNode(3);
        BECPBlock blockA = createBlock(sender, 1, 2);
        BECPBlock blockB = createBlock(receiver, 1, 1);
        blockA.setCreationTime(0.0);
        MembershipSnapshot snapshot = new MembershipSnapshot(1, Set.of(0, 1, 2, 3));
        sender.addMembershipSnapshot(snapshot);
        receiver.addMembershipSnapshot(snapshot);
        sender.getBlockLocalCache().put(1, blockA);
        sender.recordPersistentFinalVote(1, blockA);
        for (int id = 0; id < 3; id++) sender.recordFinalConfirmation(1, blockA, id);

        receiver.addToLocalLedger(BECPNode.BECP_GENESIS_BLOCK);
        receiver.getBlockLocalCache().put(1, blockB);
        receiver.setCurrentPreferredBlock(blockB);
        receiver.recordPersistentFinalVote(1, blockB);
        receiver.recordFinalConfirmation(1, blockB, 3);
        receiver.getNeighborsLocalCache().add(sender);
        receiver.getNodeNetworkInterface().connectNetwork(
                receiver.getNetwork(), receiver.getNetwork().getRandom());

        java.util.HashMap<Integer, BECPBlock> incoming = new java.util.HashMap<>();
        incoming.put(1, blockA.clone());
        BECP<?, ?> consensus = (BECP<?, ?>) receiver.getConsensusAlgorithm();
        consensus.newIncomingGossip(new GossipMessageBuilder()
                .setNeighborsLocalCache(new java.util.ArrayList<>())
                .setBlockLocalCache(incoming)
                .setFinalConfirmationBitmaps(sender.getFinalConfirmationBitmaps())
                .buildPushGossip(sender, 100));
        consensus.newCycle(receiver);

        assertSame(blockA.getHash(), receiver.getLastConfirmedBlock().getHash());
        assertEquals(BECPBlock.State.COMMIT, receiver.getLastConfirmedBlock().getState());
        assertTrue(receiver.getLocalLedger().contains(receiver.getLastConfirmedBlock()));
        assertSame(blockA.getHash(), receiver.getBlockLocalCache().get(1).getHash());
        assertEquals(3, receiver.getFinalConfirmationCount(1, blockA));
        assertSame(blockB.getHash(), receiver.getPersistentFinalVote(1));
        assertFalse(receiver.hasFinalConfirmationFrom(1, blockA, 3));
     }

     @Test
        public void membershipSnapshotsUseFixedLocalConfiguration() {
        BECPNode node = createNode(0);
        assertTrue(node.getNetwork().getAllNodes().isEmpty());
        assertThrows(IllegalStateException.class, () -> node.getOrCreateMembershipSnapshot(1));

        java.util.HashSet<Integer> configured = new java.util.HashSet<>(Set.of(0, 1, 2));
        node.initializeVotingMembership(configured);
        configured.add(99);
        MembershipSnapshot first = node.getOrCreateMembershipSnapshot(1);
        node.crash();
        node.restore();
        MembershipSnapshot second = node.getOrCreateMembershipSnapshot(2);
        assertEquals(Set.of(0, 1, 2), first.getMemberIds());
        assertEquals(first.getMemberIds(), second.getMemberIds());
        assertEquals(2, second.getQuorumSize());
        assertNotEquals(first.getSnapshotId(), second.getSnapshotId());
        assertSame(first, node.getOrCreateMembershipSnapshot(1));
        assertThrows(IllegalStateException.class, () -> node.initializeVotingMembership(Set.of(0, 1)));
        assertThrows(IllegalStateException.class, () -> node.addMembershipSnapshot(new MembershipSnapshot(3, Set.of(0, 1))));
     }

     @Test
        public void childFinalVoteWaitsForCommittedParent() {
        BECPNode node = createNode(0);
        node.initializeVotingMembership(Set.of(0, 1));
        node.addToLocalLedger(BECPNode.BECP_GENESIS_BLOCK);
        node.getNeighborsLocalCache().add(createNode(1));
        node.getNodeNetworkInterface().connectNetwork(node.getNetwork(), node.getNetwork().getRandom());

        BECPBlock parent = createBlock(node, 1, 1);
        BECPBlock child = new BECPBlock(
                100, 2, 0.0, 2, node, node.getNodeID(), parent,
                BECPBlock.State.CONFIRMATION,
                1.0, 1.0, 1.0, 1.0,
                0.0, 0.0, 0.0, 0.0, 0.0);
        node.getBlockLocalCache().put(1, parent);
        node.getBlockLocalCache().put(2, child);
        node.setCurrentPreferredBlock(child);
        BECP<?, ?> consensus = (BECP<?, ?>) node.getConsensusAlgorithm();

        consensus.newCycle(node);
        assertFalse(node.hasPersistentFinalVote(2));
        assertEquals(0, node.getFinalConfirmationCount(2, child));

        // The parent's COMMIT flag alone is insufficient.
        parent.setState(BECPBlock.State.COMMIT);
        consensus.newCycle(node);
        assertFalse(node.hasPersistentFinalVote(2));

        BECPFinalConfirmation parentConfirmation = new BECPFinalConfirmation(
                node.getNeighborsLocalCache().get(0), 1, parent,
                node.getOrCreateMembershipSnapshot(1).getSnapshotId());
        consensus.newIncomingGossip(parentConfirmation);
        assertTrue(node.getLocalLedger().contains(parent));
        assertSame(child.getHash(), node.getPersistentFinalVote(2));
        assertEquals(1, node.getFinalConfirmationCount(2, child));
        assertEquals(BECPBlock.State.CONFIRMATION, child.getState());
        consensus.newIncomingGossip(parentConfirmation);
        assertEquals(1, node.getFinalConfirmationCount(2, child));

        node.recordFinalConfirmation(2, child, 1);
        consensus.newCycle(node);
        assertEquals(BECPBlock.State.COMMIT, child.getState());
        assertTrue(node.getLocalLedger().contains(child));
        assertSame(child.getHash(), node.getLastConfirmedBlock().getHash());
     }
}