package io.sift.broker.cluster;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Cluster routing table maintaining shard-to-node assignments and routing epochs (Section 6.5).
 */
public final class ClusterRoutingTable {

    public record ShardRoute(int shardId, String primaryUrl, List<String> replicaUrls) {
        public ShardRoute {
            Objects.requireNonNull(primaryUrl, "primaryUrl must not be null");
            replicaUrls = replicaUrls == null ? List.of() : List.copyOf(replicaUrls);
        }
    }

    private final int shardCount;
    private final AtomicLong epoch = new AtomicLong(1);
    private final Map<Integer, ShardRoute> routes = new HashMap<>();

    public ClusterRoutingTable(int shardCount) {
        if (shardCount <= 0) {
            throw new IllegalArgumentException("shardCount must be positive: " + shardCount);
        }
        this.shardCount = shardCount;
    }

    public synchronized void setRoute(int shardId, String primaryUrl, List<String> replicaUrls) {
        if (shardId < 0 || shardId >= shardCount) {
            throw new IllegalArgumentException("Invalid shardId " + shardId + " for shardCount " + shardCount);
        }
        routes.put(shardId, new ShardRoute(shardId, primaryUrl, replicaUrls));
    }

    public synchronized void promoteReplica(int shardId, String newPrimaryUrl) {
        ShardRoute current = routes.get(shardId);
        if (current == null) {
            throw new IllegalArgumentException("No existing route for shard " + shardId);
        }
        List<String> remainingReplicas = new ArrayList<>(current.replicaUrls());
        remainingReplicas.remove(newPrimaryUrl);
        routes.put(shardId, new ShardRoute(shardId, newPrimaryUrl, remainingReplicas));
        epoch.incrementAndGet(); // Bump epoch on failover / promotion (Section 6.5)
    }

    public synchronized ShardRoute getRoute(int shardId) {
        return routes.get(shardId);
    }

    public int getShardIdForDoc(String externalId) {
        Objects.requireNonNull(externalId);
        return Math.abs(externalId.hashCode()) % shardCount;
    }

    public int shardCount() {
        return shardCount;
    }

    public long epoch() {
        return epoch.get();
    }

    public synchronized Map<Integer, ShardRoute> allRoutes() {
        return Collections.unmodifiableMap(new HashMap<>(routes));
    }
}
