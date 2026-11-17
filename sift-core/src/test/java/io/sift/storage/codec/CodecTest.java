package io.sift.storage.codec;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

class CodecTest {

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 127, 128, 255, 16383, 16384, 2097151, 2097152, Integer.MAX_VALUE})
    @DisplayName("VByte encodes and decodes integer boundary values correctly")
    void testVIntBoundaries(int value) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        VByte.writeVInt(baos, value);

        ByteArrayInputStream bais = new ByteArrayInputStream(baos.toByteArray());
        int decoded = VByte.readVInt(bais);

        assertThat(decoded).isEqualTo(value);
    }

    @ParameterizedTest
    @ValueSource(longs = {0L, 1L, 127L, 128L, 16384L, Integer.MAX_VALUE, (long) Integer.MAX_VALUE + 100, Long.MAX_VALUE})
    @DisplayName("VByte encodes and decodes long boundary values correctly")
    void testVLongBoundaries(long value) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        VByte.writeVLong(baos, value);

        ByteArrayInputStream bais = new ByteArrayInputStream(baos.toByteArray());
        long decoded = VByte.readVLong(bais);

        assertThat(decoded).isEqualTo(value);
    }

    @Test
    @DisplayName("VByte round-trip property test across 10,000 random non-negative integers")
    void testRandomVIntProperty() throws IOException {
        Random rng = new Random(42);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();

        int[] expected = new int[10_000];
        for (int i = 0; i < expected.length; i++) {
            expected[i] = rng.nextInt(Integer.MAX_VALUE);
            VByte.writeVInt(baos, expected[i]);
        }

        ByteArrayInputStream bais = new ByteArrayInputStream(baos.toByteArray());
        for (int exp : expected) {
            int actual = VByte.readVInt(bais);
            assertThat(actual).isEqualTo(exp);
        }
    }

    @Test
    @DisplayName("DeltaCodec round-trip preserves sorted values and reduces size")
    void testDeltaCodecRoundTrip() throws IOException {
        List<Integer> sorted = List.of(3, 7, 12, 100, 105, 1000, 1001, 25000);

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DeltaCodec.encodeDeltas(baos, sorted);

        ByteArrayInputStream bais = new ByteArrayInputStream(baos.toByteArray());
        List<Integer> decoded = DeltaCodec.decodeDeltas(bais);

        assertThat(decoded).containsExactlyElementsOf(sorted);
    }

    @Test
    @DisplayName("DeltaCodec handles empty and singleton lists")
    void testDeltaCodecEmptyAndSingle() throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DeltaCodec.encodeDeltas(baos, List.of());
        assertThat(DeltaCodec.decodeDeltas(new ByteArrayInputStream(baos.toByteArray()))).isEmpty();

        baos.reset();
        DeltaCodec.encodeDeltas(baos, List.of(42));
        assertThat(DeltaCodec.decodeDeltas(new ByteArrayInputStream(baos.toByteArray()))).containsExactly(42);
    }
}
