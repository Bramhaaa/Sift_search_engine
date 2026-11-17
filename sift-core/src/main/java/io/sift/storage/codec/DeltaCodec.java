package io.sift.storage.codec;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Delta (gap) encoding and decoding combined with Variable-Byte compression (FR-IDX-3).
 * Given sorted integers [d0, d1, d2, ...], stores:
 * g0 = d0
 * g1 = d1 - d0
 * g2 = d2 - d1
 * ...
 */
public final class DeltaCodec {

    private DeltaCodec() {}

    /**
     * Encodes a sorted list of non-negative integers as delta gaps with VByte.
     */
    public static void encodeDeltas(OutputStream out, List<Integer> sortedValues) throws IOException {
        if (sortedValues == null || sortedValues.isEmpty()) {
            VByte.writeVInt(out, 0);
            return;
        }

        int count = sortedValues.size();
        VByte.writeVInt(out, count);

        int prev = 0;
        for (int val : sortedValues) {
            if (val < prev) {
                throw new IllegalArgumentException("Values must be sorted in non-descending order: " + val + " < " + prev);
            }
            int gap = val - prev;
            VByte.writeVInt(out, gap);
            prev = val;
        }
    }

    /**
     * Decodes delta gaps with VByte back into the original sorted integer list.
     */
    public static List<Integer> decodeDeltas(InputStream in) throws IOException {
        int count = VByte.readVInt(in);
        if (count == 0) {
            return List.of();
        }

        List<Integer> result = new ArrayList<>(count);
        int current = 0;
        for (int i = 0; i < count; i++) {
            int gap = VByte.readVInt(in);
            current += gap;
            result.add(current);
        }
        return result;
    }
}
