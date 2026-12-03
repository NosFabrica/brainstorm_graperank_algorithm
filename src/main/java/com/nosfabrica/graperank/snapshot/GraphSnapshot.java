package com.nosfabrica.graperank.snapshot;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

/** A snapshot file mapped read-only. The mapping outlives the file's deletion. */
public final class GraphSnapshot {

    private final long generation;
    private final long builtAtMillis;
    private final int userCount;
    private final Adjacency[] sections;
    private final MappedByteBuffer nip05;
    private final List<String> nip05Statuses;

    private GraphSnapshot(long generation, long builtAtMillis, int userCount, Adjacency[] sections,
                          MappedByteBuffer nip05, List<String> nip05Statuses) {
        this.generation = generation;
        this.builtAtMillis = builtAtMillis;
        this.userCount = userCount;
        this.sections = sections;
        this.nip05 = nip05;
        this.nip05Statuses = nip05Statuses;
    }

    public static GraphSnapshot open(Path file) throws IOException {
        return open(file, IntArray.DEFAULT_CHUNK_BITS);
    }

    static GraphSnapshot open(Path file, int chunkBits) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            if (channel.size() < SnapshotFile.HEADER_BYTES) throw invalid(file, "shorter than its header");
            ByteBuffer header = ByteBuffer.allocate(SnapshotFile.HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
            while (header.hasRemaining()) channel.read(header, header.position());
            header.flip();
            if (header.getInt() != SnapshotFile.MAGIC) throw invalid(file, "not a graph snapshot");
            int version = header.getInt();
            if (version != SnapshotFile.VERSION) throw invalid(file, "version " + version + ", expected " + SnapshotFile.VERSION);
            long fileLength = header.getLong();
            if (channel.size() != fileLength) throw invalid(file, channel.size() + " bytes, header says " + fileLength);
            long builtAtMillis = header.getLong();
            long generation = header.getLong();
            int userCount = header.getInt();
            int sectionCount = header.getInt();
            if (sectionCount != Section.values().length) throw invalid(file, sectionCount + " sections");

            Adjacency[] sections = new Adjacency[sectionCount];
            for (int s = 0; s < sectionCount; s++) {
                long position = header.getLong();
                int memberCount = header.getInt();
                header.getInt();
                IntArray offsets = IntArray.map(channel, position, userCount + 1, chunkBits);
                IntArray members = IntArray.map(channel, position + ((long) userCount + 1) * Integer.BYTES, memberCount, chunkBits);
                if (offsets.get(0) != 0 || offsets.get(userCount) != memberCount) {
                    throw invalid(file, "offsets of " + Section.values()[s] + " do not match its members");
                }
                sections[s] = new Adjacency(offsets, members);
            }
            long nip05Position = header.getLong();
            List<String> statuses = new ArrayList<>();
            for (int i = header.getInt(); i > 0; i--) {
                byte[] name = new byte[header.getInt()];
                header.get(name);
                statuses.add(new String(name, StandardCharsets.UTF_8));
            }
            MappedByteBuffer nip05 = channel.map(FileChannel.MapMode.READ_ONLY, nip05Position, userCount);
            return new GraphSnapshot(generation, builtAtMillis, userCount, sections, nip05, List.copyOf(statuses));
        }
    }

    private static IOException invalid(Path file, String why) {
        return new IOException("Graph snapshot " + file + " refused: " + why);
    }

    public long generation() {
        return generation;
    }

    public long builtAtMillis() {
        return builtAtMillis;
    }

    /** One more than the highest User id held. */
    public int userCount() {
        return userCount;
    }

    public boolean holds(int id) {
        return id >= 0 && id < userCount;
    }

    public Adjacency section(Section section) {
        return sections[section.ordinal()];
    }

    /** The user's penalised NIP-05 status; null if none or the id is not held. */
    public String nip05Status(int id) {
        if (id < 0 || id >= userCount) return null;
        int code = nip05.get(id);
        return code == 0 ? null : nip05Statuses.get(code - 1);
    }
}
