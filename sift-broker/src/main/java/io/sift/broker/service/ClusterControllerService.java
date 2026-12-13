package io.sift.broker.service;

import io.sift.broker.client.ShardClient;
import io.sift.broker.cluster.ClusterRoutingTable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Broker-embedded cluster controller: tracks node health, executes manual or automatic
 * replica promotion on primary failure, and pushes bumped epochs to fence stale primaries.
 *
 * Non-goal: No Raft/Paxos consensus; this is a single-controller primary-backup design (see docs/GUARANTEES.md).
 */
public final class ClusterControllerService {

    private static final Logger log = LoggerFactory.getLogger(ClusterControllerService.class);
    public static final int FAILURE_THRESHOLD = 3;

    private final ClusterRoutingTable routingTable;
    private final ShardClient shardClient;
    private final Duration healthTimeout;
    private final Map<String, AtomicInteger> consecutiveFailures = new ConcurrentHashMap<>();
    private final Map<String, Boolean> nodeHealthy = new ConcurrentHashMap<>();

    public ClusterControllerService(ClusterRoutingTable routingTable, ShardClient shardClient) {
        this(routingTable, shardClient, Duration.ofMillis(500));
    }

    public ClusterControllerService(ClusterRoutingTable routingTable, ShardClient shardClient, Duration healthTimeout) {
        this.routingTable = Objects.requireNonNull(routingTable);
        this.shardClient = Objects.requireNonNull(shardClient);
        this.healthTimeout = healthTimeout;
    }

    /**
     * Runs one health-check sweep across all configured shards/nodes.
     * Promotes an in-sync replica if a primary misses {@link #FAILURE_THRESHOLD} consecutive checks.
     */
    public void checkClusterHealth() {
        for (Map.Entry<Integer, ClusterRoutingTable.ShardRoute> entry : routingTable.allRoutes().entrySet()) {
            int shardId = entry.getKey();
            ClusterRoutingTable.ShardRoute route = entry.getValue();

            boolean primaryUp = shardClient.checkHealth(route.primaryUrl(), healthTimeout);
            nodeHealthy.put(route.primaryUrl(), primaryUp);

            for (String repUrl : route.replicaUrls()) {
                boolean repUp = shardClient.checkHealth(repUrl, healthTimeout);
                nodeHealthy.put(repUrl, repUp);
                if (repUp) {
                    consecutiveFailures.computeIfAbsent(repUrl, k -> new AtomicInteger()).set(0);
                } else {
                    consecutiveFailures.computeIfAbsent(repUrl, k -> new AtomicInteger()).incrementAndGet();
                }
            }

            if (primaryUp) {
                consecutiveFailures.computeIfAbsent(route.primaryUrl(), k -> new AtomicInteger()).set(0);
            } else {
                int misses = consecutiveFailures.computeIfAbsent(route.primaryUrl(), k -> new AtomicInteger()).incrementAndGet();
                if (misses >= FAILURE_THRESHOLD && !route.replicaUrls().isEmpty()) {
                    // Pick first healthy in-sync replica
                    for (String candidate : route.replicaUrls()) {
                        if (Boolean.TRUE.equals(nodeHealthy.get(candidate))) {
                            log.warn("Primary {} for shard {} failed {} checks; promoting replica {}",
                                route.primaryUrl(), shardId, misses, candidate);
                            promoteReplica(shardId, candidate);
                            break;
                        }
                    }
                }
            }
        }
    }

    /**
     * Promotes {@code targetReplicaUrl} to primary for {@code shardId}, bumps the routing epoch,
     * and pushes the new epoch to the new primary and surviving replicas to fence the old primary.
     */
    public long promoteReplica(int shardId, String targetReplicaUrl) {
        long newEpoch = routingTable.promoteReplica(shardId, targetReplicaUrl);
        ClusterRoutingTable.ShardRoute updated = routingTable.getRoute(shardId);
        if (updated != null) {
            try {
                shardClient.pushEpoch(updated.primaryUrl(), shardId, newEpoch, Duration.ofSeconds(2));
            } catch (Exception e) {
                log.warn("Failed pushing epoch {} to new primary {}", newEpoch, updated.primaryUrl(), e);
            }
            for (String rep : updated.replicaUrls()) {
                try {
                    shardClient.pushEpoch(rep, shardId, newEpoch, Duration.ofSeconds(2));
                } catch (Exception ignored) {
                }
            }
        }
        return newEpoch;
    }

    public Map<String, Boolean> nodeHealthSnapshot() {
        return Map.copyOf(nodeHealthy);
    }
}
