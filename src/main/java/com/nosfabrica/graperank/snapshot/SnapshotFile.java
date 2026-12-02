package com.nosfabrica.graperank.snapshot;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * The file layout, little-endian. A header of {@link #HEADER_BYTES}: magic, version, file length,
 * built-at (epoch ms), generation, user count `n`, section count, then per section its position
 * and member count, the NIP-05 position and the NIP-05 status names. Then each {@link Section}:
 * `n+1` int offsets followed by its int members. Last, one NIP-05 code byte per user.
 */
public final class SnapshotFile {

    static final int MAGIC = 0x50534752;
    static final int VERSION = 1;
    static final int HEADER_BYTES = 4096;

    private SnapshotFile() {}

    /** Writes `graph` to `file`, which must not exist, and forces it to disk. */
    public static void write(GraphArrays graph, Path file, long generation, long builtAtMillis) throws IOException {
        int n = graph.userCount();
        Section[] sections = Section.values();
        long[] positions = new long[sections.length];
        long at = HEADER_BYTES;
        for (int s = 0; s < sections.length; s++) {
            positions[s] = at;
            at += ((long) n + 1 + graph.members()[s].length) * Integer.BYTES;
        }
        long nip05Position = at;
        long fileLength = nip05Position + n;

        ByteBuffer header = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(MAGIC).putInt(VERSION).putLong(fileLength).putLong(builtAtMillis).putLong(generation)
                .putInt(n).putInt(sections.length);
        for (int s = 0; s < sections.length; s++) header.putLong(positions[s]).putInt(graph.members()[s].length).putInt(0);
        header.putLong(nip05Position).putInt(GraphArrays.NIP05_STATUSES.size());
        for (String status : GraphArrays.NIP05_STATUSES) {
            byte[] name = status.getBytes(StandardCharsets.UTF_8);
            header.putInt(name.length).put(name);
        }
        header.clear();

        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            ByteBuffer buffer = ByteBuffer.allocateDirect(1 << 20).order(ByteOrder.LITTLE_ENDIAN);
            channel.position(HEADER_BYTES);
            for (int s = 0; s < sections.length; s++) {
                putInts(channel, buffer, graph.offsets()[s]);
                putInts(channel, buffer, graph.members()[s]);
            }
            for (int i = 0; i < n; i += buffer.capacity()) {
                int length = Math.min(buffer.capacity(), n - i);
                buffer.put(graph.nip05(), i, length);
                drain(channel, buffer);
            }
            while (header.hasRemaining()) channel.write(header, header.position());
            channel.force(true);
        }
    }

    private static void putInts(FileChannel channel, ByteBuffer buffer, int[] values) throws IOException {
        for (int value : values) {
            if (buffer.remaining() < Integer.BYTES) drain(channel, buffer);
            buffer.putInt(value);
        }
        drain(channel, buffer);
    }

    private static void drain(FileChannel channel, ByteBuffer buffer) throws IOException {
        buffer.flip();
        while (buffer.hasRemaining()) channel.write(buffer);
        buffer.clear();
    }
}
