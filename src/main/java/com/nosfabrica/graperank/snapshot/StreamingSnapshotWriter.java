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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Writes the same file as {@link SnapshotFile#write} from id ranges appended in any order,
 * holding a few bytes per user, a fixed block and nothing per edge. Each section's ranges go to
 * a temporary file and into the snapshot in id order; {@link Section#FOLLOWS} is the followers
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

    /** The lists of the `counts.length` users from `firstId`, each sorted, one after another in `members`. */
    void append(Section section, int firstId, int[] counts, int[] members) throws IOException {
        int total = files.get(section).append(firstId, counts, members);
        if (section != Section.FOLLOWERS) return;
        for (int i = 0; i < total; i++) followCounts[members[i]]++;
    }

    void appendNip05(int firstId, byte[] codes) {
        System.arraycopy(codes, 0, nip05, firstId, codes.length);
    }

    int memberCount(Section section) {
        return files.get(section == Section.FOLLOWS ? Section.FOLLOWERS : section).memberCount;
    }

    /** The finished file, under a temporary name in the directory, for {@link SnapshotFile#stamp}. Call once. */
    Path finish() throws IOException {
        for (SectionFile file : files.values()) file.complete();
        int[] memberCounts = new int[Section.values().length];
        for (Section section : Section.values()) memberCounts[section.ordinal()] = memberCount(section);
        SnapshotFile.Layout layout = SnapshotFile.Layout.of(userCount, memberCounts);

        Path file = dir.resolve(name + ".bin");
        try (FileChannel channel = FileChannel.open(file,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            for (Map.Entry<Section, SectionFile> entry : files.entrySet()) {
                entry.getValue().writeTo(channel, layout.position(entry.getKey()));
            }
            writeFollows(channel, layout.position(Section.FOLLOWS), layout.position(Section.FOLLOWERS));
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
    private void writeFollows(FileChannel channel, long position, long followers) throws IOException {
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
            IntSource ends = new IntSource(channel, followers + Integer.BYTES);
            IntSource follower = new IntSource(channel, followers + offsetBytes());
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

    /** One section's ranges: the member count per user at its id, then the members in the order they came. */
    private final class SectionFile {
        final Section section;
        final Path path;
        final FileChannel channel;
        final IntSink members;
        final List<Range> ranges = new ArrayList<>();
        int memberCount;

        SectionFile(Section section) throws IOException {
            this.section = section;
            this.path = dir.resolve(name + "-" + section.name().toLowerCase() + ".bin");
            this.channel = FileChannel.open(path,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.READ, StandardOpenOption.WRITE);
            this.members = new IntSink(channel, membersPosition());
        }

        private long membersPosition() {
            return (long) userCount * Integer.BYTES;
        }

        /** Returns how many of `values` are members. */
        int append(int firstId, int[] counts, int[] values) throws IOException {
            ByteBuffer encoded = ByteBuffer.allocate(counts.length * Integer.BYTES).order(ByteOrder.LITTLE_ENDIAN);
            int from = memberCount;
            for (int count : counts) {
                if (count > Integer.MAX_VALUE - 8 - memberCount) throw new IllegalStateException(section + " has more edges than a section holds");
                memberCount += count;
                encoded.putInt(count);
            }
            writeFully(channel, encoded.flip(), (long) firstId * Integer.BYTES);
            for (int i = 0; i < memberCount - from; i++) members.put(values[i]);
            ranges.add(new Range(firstId, counts.length, from, memberCount - from));
            return memberCount - from;
        }

        void complete() throws IOException {
            members.flush();
            ranges.sort(Comparator.comparingInt(Range::firstId));
            int next = 0;
            for (Range range : ranges) {
                if (range.firstId != next) break;
                next += range.users;
            }
            if (next != userCount) throw new IllegalStateException(section + " lacks the users from " + next + " of " + userCount);
        }

        void writeTo(FileChannel target, long position) throws IOException {
            IntSource counts = new IntSource(channel, 0);
            IntSink offsets = new IntSink(target, position);
            int at = 0;
            offsets.put(0);
            for (int id = 0; id < userCount; id++) offsets.put(at += counts.next());
            offsets.flush();

            target.position(position + offsetBytes());
            for (Range range : ranges) {
                long from = membersPosition() + (long) range.firstMember * Integer.BYTES;
                long size = (long) range.members * Integer.BYTES;
                for (long done = 0; done < size; ) done += channel.transferTo(from + done, size - done, target);
            }
        }
    }

    private record Range(int firstId, int users, int firstMember, int members) {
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
