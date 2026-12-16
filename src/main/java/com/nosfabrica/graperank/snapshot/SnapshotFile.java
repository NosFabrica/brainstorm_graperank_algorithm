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
    private static final int BUILT_AT_POSITION = 16;

    private SnapshotFile() {}

    /** Writes `graph` to `file`, which must not exist, and forces it to disk. The reference for
     * {@link StreamingSnapshotWriter}, which builds the real files. */
    public static void write(GraphArrays graph, Path file, long generation, long builtAtMillis) throws IOException {
        int n = graph.userCount();
        Section[] sections = Section.values();
        int[] memberCounts = new int[sections.length];
        for (int s = 0; s < sections.length; s++) memberCounts[s] = graph.members()[s].length;
        ByteBuffer header = Layout.of(n, memberCounts).header(generation, builtAtMillis);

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

    /** Sets a written file's generation and built-at, and forces the file to disk. */
    static void stamp(Path file, long generation, long builtAtMillis) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            ByteBuffer stamp = ByteBuffer.allocate(2 * Long.BYTES).order(ByteOrder.LITTLE_ENDIAN);
            stamp.putLong(builtAtMillis).putLong(generation).flip();
            while (stamp.hasRemaining()) channel.write(stamp, BUILT_AT_POSITION + stamp.position());
            channel.force(true);
        }
    }

    /** Where everything goes, given the user count and the member count per section. */
    record Layout(int userCount, int[] memberCounts, long[] positions, long nip05Position) {

        static Layout of(int userCount, int[] memberCounts) {
            long[] positions = new long[memberCounts.length];
            long at = HEADER_BYTES;
            for (int s = 0; s < memberCounts.length; s++) {
                positions[s] = at;
                at += ((long) userCount + 1 + memberCounts[s]) * Integer.BYTES;
            }
            return new Layout(userCount, memberCounts, positions, at);
        }

        long position(Section section) {
            return positions[section.ordinal()];
        }

        ByteBuffer header(long generation, long builtAtMillis) {
            ByteBuffer header = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
            header.putInt(MAGIC).putInt(VERSION).putLong(nip05Position + userCount).putLong(builtAtMillis).putLong(generation)
                    .putInt(userCount).putInt(positions.length);
            for (int s = 0; s < positions.length; s++) header.putLong(positions[s]).putInt(memberCounts[s]).putInt(0);
            header.putLong(nip05Position).putInt(GraphArrays.NIP05_STATUSES.size());
            for (String status : GraphArrays.NIP05_STATUSES) {
                byte[] name = status.getBytes(StandardCharsets.UTF_8);
                header.putInt(name.length).put(name);
            }
            return header.clear();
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
