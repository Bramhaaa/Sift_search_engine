package io.sift.storage.wal;

/**
 * Fsync policies for WAL durability (FR-ING-3).
 */
public enum SyncPolicy {
    /**
     * fsync on every single write request before acknowledging. Zero acknowledged writes lost.
     */
    EVERY_REQUEST,

    /**
     * Relaxed periodic fsync. Higher throughput, but may lose the last un-synced interval of writes on power crash.
     */
    PERIODIC
}
