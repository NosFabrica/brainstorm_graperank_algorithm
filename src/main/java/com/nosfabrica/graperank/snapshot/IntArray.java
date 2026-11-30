package com.nosfabrica.graperank.snapshot;

import java.io.IOException;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.channels.FileChannel;

/** Read-only ints, possibly larger than one 2 GB mapping allows, as several `IntBuffer`s. */
final class IntArray {

    static final int DEFAULT_CHUNK_BITS = 28;

    private final IntBuffer[] chunks;
    private final int chunkBits;
    private final int mask;
    private final int length;

    private IntArray(IntBuffer[] chunks, int chunkBits, int length) {
        this.chunks = chunks;
        this.chunkBits = chunkBits;
        this.mask = (1 << chunkBits) - 1;
        this.length = length;
    }

    static IntArray map(FileChannel channel, long position, int length, int chunkBits) throws IOException {
        int chunkInts = 1 << chunkBits;
        int count = Math.max(1, (int) (((long) length + chunkInts - 1) / chunkInts));
        IntBuffer[] chunks = new IntBuffer[count];
        for (int i = 0; i < count; i++) {
            long first = (long) i * chunkInts;
            long ints = Math.min(chunkInts, length - first);
            chunks[i] = channel.map(FileChannel.MapMode.READ_ONLY, position + first * Integer.BYTES, ints * Integer.BYTES)
                    .order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
        }
        return new IntArray(chunks, chunkBits, length);
    }

    int get(int index) {
        return chunks[index >>> chunkBits].get(index & mask);
    }

    int length() {
        return length;
    }
}
