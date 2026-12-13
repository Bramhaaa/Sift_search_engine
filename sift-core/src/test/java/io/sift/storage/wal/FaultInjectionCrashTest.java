package io.sift.storage.wal;

import io.sift.engine.DiskShardEngine;
import io.sift.model.Document;
import io.sift.storage.fs.FaultInjectingFileSystem;
import io.sift.storage.fs.StandardFileSystem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Exhaustive & randomized crash-consistency verification using {@link FaultInjectingFileSystem}
 * with power-loss simulation (unsynced trailing bytes truncated back to last fsync).
 *
 * Enforces NFR-DUR-1 (0 acknowledged writes lost) and NFR-DUR-3 (index always opens cleanly).
 */
class FaultInjectionCrashTest {

    @TempDir
    Path rootTempDir;

    private static Document doc(String id, String version) {
        return Document.builder(id)
            .title("Title " + id + " " + version)
            .body("durable payload " + id + " " + version)
            .build();
    }

    @Test
    @DisplayName("NFR-DUR-3: Exhaustive crash enumeration at every filesystem operation across flush, delete, update, and merge")
    void testExhaustiveCrashPointEnumeration() throws IOException {
        StandardFileSystem rawFs = new StandardFileSystem();

        // 1. Measure total structural FS operations K (create, append, sync, truncate, rename, delete, syncDir)
        FaultInjectingFileSystem probeFs = new FaultInjectingFileSystem(rawFs);
        probeFs.setCountByteWrites(false);
        Path probeDir = rootTempDir.resolve("probe");
        runCanonicalWorkload(probeDir, probeFs, new HashMap<>());
        int totalOps = probeFs.getOperationCount();
        assertThat(totalOps).isGreaterThan(30);

        // 2. Crash at EVERY single structural FS operation k in 1..totalOps
        int verifiedCrashPoints = 0;
        for (int k = 1; k <= totalOps; k++) {
            Path trialDir = rootTempDir.resolve("enum-" + k);
            FaultInjectingFileSystem faultFs = new FaultInjectingFileSystem(rawFs);
            faultFs.setCountByteWrites(false);
            faultFs.setFailAtOperation(k);

            Map<String, String> ackedState = new HashMap<>();
            try {
                runCanonicalWorkload(trialDir, faultFs, ackedState);
            } catch (IOException expectedCrash) {
                // Simulated crash occurred at op k
            }

            // Simulate power loss (truncate unsynced bytes, close open descriptors without sync)
            faultFs.simulatePowerLossAndReset();

            // Reopen shard cleanly and verify EVERY acknowledged write/delete survived
            try (DiskShardEngine recovered = new DiskShardEngine(trialDir, rawFs)) {
                for (Map.Entry<String, String> entry : ackedState.entrySet()) {
                    String id = entry.getKey();
                    String expectedVersion = entry.getValue();
                    Document actual = recovered.getDocument(id);
                    if (expectedVersion == null) {
                        assertThat(actual)
                            .as("Crash at op #%d: acknowledged delete of %s must hold", k, id)
                            .isNull();
                    } else {
                        assertThat(actual)
                            .as("Crash at op #%d: acknowledged doc %s (%s) must survive", k, id, expectedVersion)
                            .isNotNull();
                        assertThat(actual.body())
                            .as("Crash at op #%d: doc %s must contain at least version %s", k, id, expectedVersion)
                            .contains(expectedVersion);
                    }
                }
                // Post-recovery write + refresh must also succeed
                recovered.index(doc("post-recovery", "v1"));
                recovered.refresh();
                assertThat(recovered.getDocument("post-recovery")).isNotNull();
            }
            verifiedCrashPoints++;
        }

        assertThat(verifiedCrashPoints).isEqualTo(totalOps);
        writeCrashReport("exhaustive_fault_points", verifiedCrashPoints);
    }

    @Test
    @DisplayName("NFR-DUR-1: Randomized crash trials (default 200; configurable via -Dsift.crash.trials)")
    void testRandomizedCrashTrials() throws IOException {
        int trials = Integer.getInteger("sift.crash.trials", 200);
        StandardFileSystem rawFs = new StandardFileSystem();
        Random rng = new Random(20261213L);

        int totalAckedOpsVerified = 0;

        for (int t = 0; t < trials; t++) {
            Path trialDir = rootTempDir.resolve("rand-" + t);
            FaultInjectingFileSystem faultFs = new FaultInjectingFileSystem(rawFs);
            // Crash at a random FS operation (including mid-write byte-level faults) between 5 and 300
            int crashOp = 5 + rng.nextInt(295);
            faultFs.setCountByteWrites(true);
            faultFs.setFailAtOperation(crashOp);

            Map<String, String> ackedState = new HashMap<>();
            try (DiskShardEngine engine = new DiskShardEngine(trialDir, faultFs)) {
                int steps = 10 + rng.nextInt(15);
                for (int s = 0; s < steps; s++) {
                    int action = rng.nextInt(10);
                    String id = "doc-" + rng.nextInt(6);
                    if (action < 5) {
                        String ver = "v" + t + "_" + s;
                        engine.index(doc(id, ver));
                        ackedState.put(id, ver);
                    } else if (action < 7) {
                        engine.delete(id);
                        ackedState.put(id, null);
                    } else if (action < 9) {
                        engine.refresh();
                    } else {
                        engine.forceMerge(1);
                    }
                }
            } catch (IOException expectedCrash) {
                // Expected simulated crash
            }

            faultFs.simulatePowerLossAndReset();

            try (DiskShardEngine recovered = new DiskShardEngine(trialDir, rawFs)) {
                for (Map.Entry<String, String> entry : ackedState.entrySet()) {
                    String id = entry.getKey();
                    String expectedVersion = entry.getValue();
                    Document actual = recovered.getDocument(id);
                    if (expectedVersion == null) {
                        assertThat(actual)
                            .as("Trial %d (crashOp=%d): deleted doc %s must not resurrect", t, crashOp, id)
                            .isNull();
                    } else {
                        assertThat(actual)
                            .as("Trial %d (crashOp=%d): acked doc %s (%s) lost!", t, crashOp, id, expectedVersion)
                            .isNotNull();
                    }
                    totalAckedOpsVerified++;
                }
            }
        }

        assertThat(totalAckedOpsVerified).isGreaterThan(0);
        writeCrashReport("randomized_trials", trials);
    }

    private void runCanonicalWorkload(Path dir, FaultInjectingFileSystem fs, Map<String, String> ackedState) throws IOException {
        try (DiskShardEngine engine = new DiskShardEngine(dir, fs)) {
            engine.index(doc("d1", "v1"));
            ackedState.put("d1", "v1");
            engine.index(doc("d2", "v1"));
            ackedState.put("d2", "v1");
            engine.refresh();

            engine.index(doc("d1", "v2")); // update across segments
            ackedState.put("d1", "v2");
            engine.delete("d2"); // delete across segments
            ackedState.put("d2", null);
            engine.index(doc("d3", "v1"));
            ackedState.put("d3", "v1");
            engine.refresh();

            engine.forceMerge(1);
        }
    }

    private static void writeCrashReport(String key, int value) {
        try {
            Path report = Path.of("target", "crash-report.txt");
            Files.createDirectories(report.getParent());
            Files.writeString(report, key + "=" + value + System.lineSeparator(),
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException ignored) {
        }
    }
}
