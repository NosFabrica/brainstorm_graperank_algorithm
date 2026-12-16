package com.nosfabrica.graperank.snapshot;

import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;

/**
 * Writes the same file as {@link SnapshotFile#write} from lists appended in id order, holding
 * a few bytes per user, a fixed block and nothing per edge. Each appended section goes to a
 * temporary file laid out as it is in the snapshot; {@link Section#FOLLOWS} is the followers
 * inverted block by block.
 */
final class StreamingSnapshotWriter implements Closeable {

    private static final int BUFFER_BYTES = 1 << 18;
    /** Follows inverted at a time, 128 MB of heap. */
    private static final int BLOCK_INTS = 1 << 25;

    private final Path dir;
    private final String name = "tmp-" + UUID.randomUUID();
    private final int userCount;
    private final int blockInts;
    private final Map<Section, SectionFile> files = new EnumMap<>(Section.class);
    private final byte[] nip05;
    private int nip05Users;
    private final int[] followCounts;

    StreamingSnapshotWriter(Path dir, int userCount) throws IOException {
        this(dir, userCount, BLOCK_INTS);
    }

    StreamingSnapshotWriter(Path dir, int userCount, int blockInts) throws IOException {
        this.dir = dir;
        this.userCount = userCount;
        this.blockInts = blockInts;
        this.nip05 = new byte[userCount];
        this.followCounts = new int[userCount];
        Files.createDirectories(dir);
        try {
            for (Section section : Section.values()) {
                if (section != Section.FOLLOWS) files.put(section, new SectionFile(section));
            }
        } catch (IOException e) {
            close();
            throw e;
        }
    }

    /** The lists of the next `counts.length` users, each sorted, one after another in `members`. */
    void append(Section section, int[] counts, int[] members) throws IOException {
        files.get(section).append(counts, members);
        if (section != Section.FOLLOWERS) return;
        int total = 0;
        for (int count : counts) total += count;
        for (int i = 0; i < total; i++) followCounts[members[i]]++;
    }

    void appendNip05(byte[] codes) {
        System.arraycopy(codes, 0, nip05, nip05Users, codes.length);
        nip05Users += codes.length;
    }

    int memberCount(Section section) {
        return files.get(section == Section.FOLLOWS ? Section.FOLLOWERS : section).memberCount;
    }

    /** The finished file, under a temporary name in the directory, for {@link SnapshotFile#stamp}. Call once. */
    Path finish() throws IOException {
        if (nip05Users != userCount) throw new IllegalStateException("nip05 of " + nip05Users + " of " + userCount + " users");
        for (SectionFile file : files.values()) file.complete();
        int[] memberCounts = new int[Section.values().length];
        for (Section section : Section.values()) memberCounts[section.ordinal()] = memberCount(section);
        SnapshotFile.Layout layout = SnapshotFile.Layout.of(userCount, memberCounts);

        Path file = dir.resolve(name + ".bin");
        try (FileChannel channel = FileChannel.open(file,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            for (Map.Entry<Section, SectionFile> entry : files.entrySet()) {
                entry.getValue().copyTo(channel, layout.position(entry.getKey()));
            }
            writeFollows(channel, layout.position(Section.FOLLOWS));
            writeFully(channel, ByteBuffer.wrap(nip05), layout.nip05Position());
            writeFully(channel, layout.header(0, 0), 0);
        } catch (IOException | RuntimeException | Error e) {
            Files.deleteIfExists(file);
            throw e;
        }
        return file;
    }

    /**
     * The followers inverted, one block of users at a time: each block reads all followers once
     * and is written in one piece. Not scattered writes to a mapping: those took minutes at 100M
     * follows. The followed are walked in ascending order, so each user's follows come out sorted.
     */
    private void writeFollows(FileChannel channel, long position) throws IOException {
        SectionFile followers = files.get(Section.FOLLOWERS);
        IntSink offsets = new IntSink(channel, position);
        IntSink members = new IntSink(channel, position + offsetBytes());
        offsets.put(0);
        int longest = 0;
        int total = 0;
        for (int count : followCounts) {
            longest = Math.max(longest, count);
            offsets.put(total += count);
        }
        offsets.flush();

        int[] block = new int[Math.min(total, Math.max(blockInts, longest))];
        int[] cursor = followCounts;
        for (int from = 0, to; from < userCount; from = to) {
            int size = 0;
            for (to = from; to < userCount && cursor[to] <= block.length - size; to++) {
                int count = cursor[to];
                cursor[to] = size;
                size += count;
            }
            if (size == 0) continue;
            IntSource ends = new IntSource(followers.channel, Integer.BYTES);
            IntSource follower = new IntSource(followers.channel, offsetBytes());
            int read = 0;
            for (int id = 0; id < userCount; id++) {
                for (int end = ends.next(); read < end; read++) {
                    int user = follower.next();
                    if (user >= from && user < to) block[cursor[user]++] = id;
                }
            }
            for (int i = 0; i < size; i++) members.put(block[i]);
        }
        members.flush();
    }

    private long offsetBytes() {
        return ((long) userCount + 1) * Integer.BYTES;
    }

    /** Deletes the section files; the finished file stays. */
    @Override
    public void close() throws IOException {
        for (SectionFile file : files.values()) {
            file.channel.close();
            Files.deleteIfExists(file.path);
        }
    }

    private static void writeFully(FileChannel channel, ByteBuffer buffer, long position) throws IOException {
        while (buffer.hasRemaining()) position += channel.write(buffer, position);
    }

    /** One section as the snapshot holds it: the offsets, whose size is known, then the members as they come. */
    private final class SectionFile {
        final Section section;
        final Path path;
        final FileChannel channel;
        final IntSink offsets;
        final IntSink members;
        int users;
        int memberCount;

        SectionFile(Section section) throws IOException {
            this.section = section;
            this.path = dir.resolve(name + "-" + section.name().toLowerCase() + ".bin");
            this.channel = FileChannel.open(path,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.READ, StandardOpenOption.WRITE);
            this.offsets = new IntSink(channel, 0);
            this.members = new IntSink(channel, offsetBytes());
            offsets.put(0);
        }

        void append(int[] counts, int[] values) throws IOException {
            int from = memberCount;
            for (int count : counts) {
                if (count > Integer.MAX_VALUE - 8 - memberCount) throw new IllegalStateException(section + " has more edges than a section holds");
                memberCount += count;
                offsets.put(memberCount);
            }
            for (int i = 0; i < memberCount - from; i++) members.put(values[i]);
            users += counts.length;
        }

        void complete() throws IOException {
            if (users != userCount) throw new IllegalStateException(section + " of " + users + " of " + userCount + " users");
            offsets.flush();
            members.flush();
        }

        void copyTo(FileChannel target, long position) throws IOException {
            long size = offsetBytes() + (long) memberCount * Integer.BYTES;
            target.position(position);
            for (long done = 0; done < size; ) done += channel.transferTo(done, size - done, target);
        }
    }

    private static final class IntSink {
        private final FileChannel channel;
        private final ByteBuffer buffer = ByteBuffer.allocateDirect(BUFFER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        private long position;

        IntSink(FileChannel channel, long position) {
            this.channel = channel;
            this.position = position;
        }

        void put(int value) throws IOException {
            if (!buffer.hasRemaining()) flush();
            buffer.putInt(value);
        }

        void flush() throws IOException {
            buffer.flip();
            int length = buffer.remaining();
            writeFully(channel, buffer, position);
            position += length;
            buffer.clear();
        }
    }

    private static final class IntSource {
        private final FileChannel channel;
        private final ByteBuffer buffer = ByteBuffer.allocateDirect(BUFFER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        private final int[] values = new int[BUFFER_BYTES / Integer.BYTES];
        private long position;
        private int next;
        private int filled;

        IntSource(FileChannel channel, long position) {
            this.channel = channel;
            this.position = position;
        }

        int next() throws IOException {
            if (next == filled) fill();
            return values[next++];
        }

        private void fill() throws IOException {
            buffer.clear();
            do {
                int read = channel.read(buffer, position);
                if (read < 0) throw new EOFException();
                position += read;
            } while (buffer.position() % Integer.BYTES != 0);
            buffer.flip();
            filled = buffer.remaining() / Integer.BYTES;
            buffer.asIntBuffer().get(values, 0, filled);
            next = 0;
        }
    }
}
