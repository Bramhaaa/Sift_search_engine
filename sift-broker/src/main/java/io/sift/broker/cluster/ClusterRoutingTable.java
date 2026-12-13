package io.sift.broker.cluster;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Cluster routing table maintaining shard-to-node assignments, in-sync replica sets,
 * and monotonically increasing routing epochs (Section 6.5).
 */
public final class ClusterRoutingTable {

    public record ShardRoute(
        int shardId,
        String primaryUrl,
        List<String> replicaUrls,
        List<String> outOfSyncUrls
    ) {
        public ShardRoute(int shardId, String primaryUrl, List<String> replicaUrls) {
            this(shardId, primaryUrl, replicaUrls, List.of());
        }

        public ShardRoute {
            Objects.requireNonNull(primaryUrl, "primaryUrl must not be null");
            replicaUrls = replicaUrls == null ? List.of() : List.copyOf(replicaUrls);
            outOfSyncUrls = outOfSyncUrls == null ? List.of() : List.copyOf(outOfSyncUrls);
        }

        public List<String> allNodeUrls() {
            List<String> all = new ArrayList<>();
            all.add(primaryUrl);
            all.addAll(replicaUrls);
            all.addAll(outOfSyncUrls);
            return all;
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
        routes.put(shardId, new ShardRoute(shardId, primaryUrl, replicaUrls, List.of()));
    }

    /**
     * Promotes an in-sync replica to primary, bumps the cluster epoch, and moves the previous primary
     * to {@code outOfSyncUrls} (fenced until resynchronized).
     */
    public synchronized long promoteReplica(int shardId, String newPrimaryUrl) {
        ShardRoute current = routes.get(shardId);
        if (current == null) {
            throw new IllegalArgumentException("No existing route for shard " + shardId);
        }
        List<String> remainingReplicas = new ArrayList<>(current.replicaUrls());
        remainingReplicas.remove(newPrimaryUrl);

        Set<String> oos = new LinkedHashSet<>(current.outOfSyncUrls());
        oos.remove(newPrimaryUrl);
        if (!current.primaryUrl().equals(newPrimaryUrl)) {
            oos.add(current.primaryUrl());
        }

        routes.put(shardId, new ShardRoute(shardId, newPrimaryUrl, remainingReplicas, new ArrayList<>(oos)));
        return epoch.incrementAndGet();
    }

    /**
     * Drops a failed replica from the in-sync set and bumps the epoch.
     */
    public synchronized long dropReplicaFromInSync(int shardId, String replicaUrl) {
        ShardRoute current = routes.get(shardId);
        if (current == null || !current.replicaUrls().contains(replicaUrl)) {
            return epoch.get();
        }
        List<String> remaining = new ArrayList<>(current.replicaUrls());
        remaining.remove(replicaUrl);
        Set<String> oos = new LinkedHashSet<>(current.outOfSyncUrls());
        oos.add(replicaUrl);
        routes.put(shardId, new ShardRoute(shardId, current.primaryUrl(), remaining, new ArrayList<>(oos)));
        return epoch.incrementAndGet();
    }

    /**
     * Re-admits a recovered replica into the in-sync set.
     */
    public synchronized long markReplicaInSync(int shardId, String replicaUrl) {
        ShardRoute current = routes.get(shardId);
        if (current == null || current.primaryUrl().equals(replicaUrl)) {
            return epoch.get();
        }
        Set<String> isr = new LinkedHashSet<>(current.replicaUrls());
        isr.add(replicaUrl);
        List<String> oos = new ArrayList<>(current.outOfSyncUrls());
        oos.remove(replicaUrl);
        routes.put(shardId, new ShardRoute(shardId, current.primaryUrl(), new ArrayList<>(isr), oos));
        return epoch.incrementAndGet();
    }

    public synchronized ShardRoute getRoute(int shardId) {
        return routes.get(shardId);
    }

    /**
     * Deterministic non-negative Murmur3-32 hash partitioning across fixed shardCount.
     */
    public int getShardIdForDoc(String externalId) {
        Objects.requireNonNull(externalId);
        int h = murmur3Hash32(externalId.getBytes(StandardCharsets.UTF_8));
        return Math.floorMod(h, shardCount);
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

    private static int murmur3Hash32(byte[] data) {
        final int c1 = 0xcc9e2d51;
        final int c2 = 0x1b873593;
        int h1 = 0x9747b28c;
        int len = data.length;
        int roundedEnd = len & ~3;

        for (int i = 0; i < roundedEnd; i += 4) {
            int k1 = (data[i] & 0xff)
                | ((data[i + 1] & 0xff) << 8)
                | ((data[i + 2] & 0xff) << 16)
                | ((data[i + 3] & 0xff) << 24);
            k1 *= c1;
            k1 = Integer.rotateLeft(k1, 15);
            k1 *= c2;
            h1 ^= k1;
            h1 = Integer.rotateLeft(h1, 13);
            h1 = h1 * 5 + 0xe6546b64;
        }

        int k1 = 0;
        switch (len & 3) {
            case 3: k1 = (data[roundedEnd + 2] & 0xff) << 16;
            case 2: k1 |= (data[roundedEnd + 1] & 0xff) << 8;
            case 1:
                k1 |= (data[roundedEnd] & 0xff);
                k1 *= c1;
                k1 = Integer.rotateLeft(k1, 15);
                k1 *= c2;
                h1 ^= k1;
        }

        h1 ^= len;
        h1 ^= (h1 >>> 16);
        h1 *= 0x85ebca6b;
        h1 ^= (h1 >>> 13);
        h1 *= 0xc2b2ae35;
        h1 ^= (h1 >>> 16);
        return h1;
    }
}
