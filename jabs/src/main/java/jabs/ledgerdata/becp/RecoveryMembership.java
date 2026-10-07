package jabs.ledgerdata.becp;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

public final class RecoveryMembership<K> {
    public record Snapshot<K>(K sender, long heartbeat, Map<K, Long> suspicions, Map<K, Long> refutations) {
        public Snapshot {
            suspicions = Map.copyOf(suspicions);
            refutations = Map.copyOf(refutations);
        }
    }

    private final Map<K, Long> observedHeartbeats = new HashMap<>();
    private final Map<K, Long> suspicions = new HashMap<>();
    private final Map<K, Long> refutations = new HashMap<>();
    private long outgoingHeartbeat;

    public Snapshot<K> snapshot(K sender) {
        outgoingHeartbeat = Math.incrementExact(outgoingHeartbeat);
        observe(sender, outgoingHeartbeat);

        return new Snapshot<>(sender, outgoingHeartbeat, suspicions, refutations);
    }

    public long lastObservedHeartbeat(K member) {
        return observedHeartbeats.getOrDefault(member, 0L);
    }

    public void suspect(K member, long lastObservedHeartbeat) {
        if (lastObservedHeartbeat < 0L) {
            throw new IllegalArgumentException("A suspicion must name a non-negative heartbeat.");
        }

        suspicions.merge(member, lastObservedHeartbeat, Math::max);
        refuteIfNewer(member);
    }

    public void merge(Snapshot<K> incoming) {
        if (incoming == null) {
            return;
        }
        incoming.suspicions().forEach((member, heartbeat) -> suspicions.merge(member, heartbeat, Math::max));
        incoming.refutations().forEach((member, heartbeat) -> {
            refutations.merge(member, heartbeat, Math::max);
            observedHeartbeats.merge(member, heartbeat, Math::max);
        });

        observe(incoming.sender(), incoming.heartbeat());

        for (K member : suspicions.keySet()) {
            refuteIfNewer(member);
        }
    }

    private void observe(K member, long heartbeat) {
        observedHeartbeats.merge(member, heartbeat, Math::max);
        refuteIfNewer(member);
    }

    private void refuteIfNewer(K member) {
        Long suspectedHeartbeat = suspicions.get(member);
        long observedHeartbeat = lastObservedHeartbeat(member);

        if (suspectedHeartbeat != null && observedHeartbeat > suspectedHeartbeat) {
            refutations.merge(member, observedHeartbeat, Math::max);
        }
    }

    public Set<K> suspectedMembers() {
        Set<K> members = new HashSet<>();

        suspicions.forEach((member, heartbeat) -> {
            if (lastObservedHeartbeat(member) <= heartbeat) {
                members.add(member);
            }
        });

        return members;
    }
}