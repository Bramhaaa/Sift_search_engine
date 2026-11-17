package io.sift.engine;

/**
 * Thrown when an operation is attempted with an outdated cluster epoch (FR-REP-2, Fault F3).
 */
public class EpochFencedException extends RuntimeException {

    private final long currentEpoch;
    private final long attemptedEpoch;

    public EpochFencedException(long currentEpoch, long attemptedEpoch) {
        super(String.format("Fenced by epoch: current shard epoch is %d, but operation specified %d", currentEpoch, attemptedEpoch));
        this.currentEpoch = currentEpoch;
        this.attemptedEpoch = attemptedEpoch;
    }

    public long currentEpoch() {
        return currentEpoch;
    }

    public long attemptedEpoch() {
        return attemptedEpoch;
    }
}
