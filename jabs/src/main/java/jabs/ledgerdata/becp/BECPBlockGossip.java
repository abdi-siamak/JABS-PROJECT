package jabs.ledgerdata.becp;

import jabs.ledgerdata.Block;
import jabs.ledgerdata.Gossip;
import jabs.network.node.nodes.Node;
import jabs.consensus.algorithm.BECP;
import jabs.network.node.nodes.becp.BECPNode;

public abstract class BECPBlockGossip<B extends Block<B>> extends Gossip {
    private final GossipType gossipType;
    private final RecoveryMembership.Snapshot<BECPNode> recoveryMembership;
    public static final int BECP_GOSSIP_SIZE_OVERHEAD = 10;

    public enum GossipType {
        PUSH,
        PULL,
        FINAL_CONFIRMATION,
        INFORM,
        REQUEST_UPDATE,
        RECEIVE_UPDATE
    }

    protected BECPBlockGossip(int size, Node sender, GossipType gossipType) {
        super(size, sender);
        this.gossipType = gossipType;
        this.recoveryMembership = BECP.REAP_PLUS && sender instanceof BECPNode ? ((BECPNode) sender).snapshotRecoveryMembership() : null;
    }

    public GossipType getGossipType() {
        return this.gossipType;
    }

    public RecoveryMembership.Snapshot<BECPNode> getRecoveryMembership() {
        return recoveryMembership;
    }
}
