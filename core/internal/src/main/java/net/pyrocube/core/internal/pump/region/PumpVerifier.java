package net.pyrocube.core.internal.pump.region;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.pyrocube.core.internal.pump.PumpCorruptException;
import net.pyrocube.core.internal.pump.PumpFormat;
import net.pyrocube.core.internal.pump.chunk.ChunkFrame;
import net.pyrocube.core.internal.pump.chunk.PchkCodec;
import net.pyrocube.core.internal.pump.concurrent.Parallel;
import net.pyrocube.core.internal.pump.io.ZstdCodec;
import net.pyrocube.core.internal.pump.level.PumpDataStore;

/**
 * Offline maintenance of a world: checks every chunk and data file, and rewrites region files
 * without the free sectors that copy-on-write leaves between chunks.
 *
 * <p><b>The server must be stopped.</b> Compaction takes the same OS lock as a writer and refuses a
 * region that another process, or another storage in this one, has open; verification only reads
 * and is safe at any time, but a chunk that is being committed at that moment may be reported
 * wrongly. Regions are processed in parallel.
 *
 * <p>{@code directory} is a region directory ({@code r.X.Z.pump} files) or a dimension directory
 * that contains {@code region/}. Data files ({@code level.pdat}, ...) are looked for in the parent
 * of the region directory, where {@link net.pyrocube.core.internal.pump.minestom.PumpChunkLoader}
 * keeps them.
 */
public final class PumpVerifier {
    private static final Pattern REGION_FILE = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.pump");

    private PumpVerifier() {}

    /** A defect found in one file. */
    public record Problem(String file, String message) {
        @Override
        public String toString() {
            return file + ": " + message;
        }
    }

    /**
     * Result of {@link #verify}.
     *
     * @param regions region files checked
     * @param chunks chunks that decoded and passed every check
     * @param dataFiles {@code .pdat} files and backups checked
     * @param fileBytes size of the region files
     * @param reclaimableBytes bytes of region files that hold no sound chunk: free sectors between
     *     chunks and the sectors of damaged ones, what {@link #compact} can give back
     */
    public record Report(
            int regions,
            int chunks,
            int dataFiles,
            long fileBytes,
            long reclaimableBytes,
            List<Problem> problems,
            Duration took) {
        public boolean clean() {
            return problems.isEmpty();
        }

        @Override
        public String toString() {
            return "verified "
                    + regions
                    + " regions, "
                    + chunks
                    + " chunks, "
                    + dataFiles
                    + " data files: "
                    + (clean() ? "no problems" : problems.size() + " problems")
                    + "; "
                    + fileBytes / 1024
                    + " KiB on disk, "
                    + reclaimableBytes / 1024
                    + " KiB reclaimable, "
                    + took.toMillis()
                    + " ms";
        }
    }

    /**
     * Result of {@link #compact}.
     *
     * @param regionsRewritten region files replaced by a compact one
     * @param regionsUntouched region files left as they were: already compact, or not compacted
     *     because of a problem listed in {@code problems}
     * @param chunksDropped damaged chunks discarded
     * @param dropped what was discarded and why, one entry per chunk
     */
    public record CompactReport(
            int regionsRewritten,
            int regionsUntouched,
            int chunksDropped,
            long bytesBefore,
            long bytesAfter,
            List<Problem> problems,
            List<Problem> dropped,
            Duration took) {
        public boolean clean() {
            return problems.isEmpty();
        }

        @Override
        public String toString() {
            return "compacted "
                    + regionsRewritten
                    + " regions ("
                    + regionsUntouched
                    + " untouched), "
                    + chunksDropped
                    + " damaged chunks dropped, "
                    + bytesBefore / 1024
                    + " KiB -> "
                    + bytesAfter / 1024
                    + " KiB"
                    + (clean() ? "" : ", " + problems.size() + " problems")
                    + ", "
                    + took.toMillis()
                    + " ms";
        }
    }

    // ---------------------------------------------------------------------------------------
    // Verify
    // ---------------------------------------------------------------------------------------

    /**
     * Decodes every chunk of every region file, checking the frame (size, checksum), the payload
     * and its coordinates, and every data file with its backup.
     *
     * @param parallelism regions checked at the same time
     */
    public static Report verify(Path directory, int parallelism) throws IOException {
        final long start = System.nanoTime();
        final Path regionDirectory = regionDirectoryOf(directory);
        final List<Problem> problems = new ArrayList<>();
        int chunks = 0;
        long fileBytes = 0;
        long reclaimable = 0;
        int regions = 0;
        try (ZstdCodec codec = new ZstdCodec(PumpOptions.defaults().compressionLevel());
                ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            final List<Path> files = listRegionFiles(regionDirectory);
            final List<RegionResult> results =
                    Parallel.map(files, f -> verifyRegion(f, codec), executor, parallelism);
            for (RegionResult r : results) {
                regions++;
                chunks += r.chunks;
                fileBytes += r.fileBytes;
                reclaimable += r.reclaimable;
                problems.addAll(r.problems);
            }
        }
        int dataFiles = 0;
        final Path dataDirectory = regionDirectory.toAbsolutePath().getParent();
        if (dataDirectory != null && Files.isDirectory(dataDirectory)) {
            try (PumpDataStore data =
                    PumpDataStore.open(dataDirectory, PumpOptions.defaults().withReadOnly(true))) {
                for (String name : data.names()) {
                    dataFiles += Files.exists(dataDirectory.resolve(name + ".pdat_old")) ? 2 : 1;
                }
                for (String message : data.verifyAll()) problems.add(new Problem("data", message));
            }
        }
        return new Report(
                regions,
                chunks,
                dataFiles,
                fileBytes,
                reclaimable,
                List.copyOf(problems),
                Duration.ofNanos(System.nanoTime() - start));
    }

    private record RegionResult(
            int chunks, long fileBytes, long reclaimable, List<Problem> problems) {}

    private static RegionResult verifyRegion(Path path, ZstdCodec codec) {
        final String name = path.getFileName().toString();
        final int[] coordinates = coordinatesOf(path);
        final List<Problem> problems = new ArrayList<>();
        int chunks = 0;
        long size = 0;
        long sound = PumpFormat.HEADER_BYTES;
        try {
            size = Files.size(path);
            try (PumpRegionFile file =
                    PumpRegionFile.open(
                            path,
                            coordinates[0],
                            coordinates[1],
                            PumpRegionFile.Mode.READ_ONLY,
                            Durability.STRICT)) {
                final BitSet stored = file.storedChunks();
                for (int i = stored.nextSetBit(0); i >= 0; i = stored.nextSetBit(i + 1)) {
                    final int chunkX = PumpFormat.chunkXOf(coordinates[0], i);
                    final int chunkZ = PumpFormat.chunkZOf(coordinates[1], i);
                    try {
                        final byte[] frame = file.readFrame(i);
                        final byte[] payload = ChunkFrame.decode(frame, 0, frame.length, codec);
                        PchkCodec.decode(payload, chunkX, chunkZ);
                        chunks++;
                        sound +=
                                (long) PumpFormat.sectorsFor(frame.length) * PumpFormat.SECTOR_SIZE;
                    } catch (PumpCorruptException e) {
                        problems.add(
                                new Problem(
                                        name,
                                        "chunk " + chunkX + ", " + chunkZ + ": " + e.getMessage()));
                    }
                }
            }
        } catch (PumpCorruptException e) {
            problems.add(new Problem(name, "header: " + e.getMessage()));
        } catch (IOException e) {
            problems.add(new Problem(name, e.toString()));
        }
        return new RegionResult(chunks, size, Math.max(0, size - sound), problems);
    }

    // ---------------------------------------------------------------------------------------
    // Compact
    // ---------------------------------------------------------------------------------------

    /**
     * Rewrites every region file that has free sectors between its chunks, or damaged chunks to
     * discard, as a compact file: chunks back to back right after the header. The new file is
     * written beside the old one, checked, flushed and moved over it with an atomic rename, so a
     * crash leaves the old file or the new one. The frames are copied as they are.
     *
     * <p>Every chunk is decoded first. A region with a damaged chunk is left alone unless {@code
     * dropDamaged}, in which case the damaged chunks are discarded (they are regenerated by the
     * server). A region that another process has open is left alone and reported.
     *
     * @param parallelism regions rewritten at the same time
     */
    public static CompactReport compact(Path directory, boolean dropDamaged, int parallelism)
            throws IOException {
        final long start = System.nanoTime();
        final Path regionDirectory = regionDirectoryOf(directory);
        final List<Problem> problems = new ArrayList<>();
        final List<Problem> dropList = new ArrayList<>();
        int rewritten = 0;
        int untouched = 0;
        int dropped = 0;
        long before = 0;
        long after = 0;
        try (ZstdCodec codec = new ZstdCodec(PumpOptions.defaults().compressionLevel());
                ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            final List<Path> files = listRegionFiles(regionDirectory);
            final List<Compaction> results =
                    Parallel.map(
                            files,
                            f -> compactRegion(f, dropDamaged, codec),
                            executor,
                            parallelism);
            for (Compaction c : results) {
                if (c.rewritten) rewritten++;
                else untouched++;
                dropped += c.dropped.size();
                dropList.addAll(c.dropped);
                before += c.before;
                after += c.after;
                problems.addAll(c.problems);
            }
        }
        return new CompactReport(
                rewritten,
                untouched,
                dropped,
                before,
                after,
                List.copyOf(problems),
                List.copyOf(dropList),
                Duration.ofNanos(System.nanoTime() - start));
    }

    private record Compaction(
            boolean rewritten,
            List<Problem> dropped,
            long before,
            long after,
            List<Problem> problems) {}

    private static Compaction compactRegion(Path path, boolean dropDamaged, ZstdCodec codec) {
        final String name = path.getFileName().toString();
        final int[] coordinates = coordinatesOf(path);
        final List<Problem> problems = new ArrayList<>();
        final List<Problem> damagedChunks = new ArrayList<>();
        final Path partial = path.resolveSibling(name + ".compact");
        long before = 0;
        try {
            before = Files.size(path);
            Files.deleteIfExists(partial); // left behind by an interrupted run
            try (PumpRegionFile file =
                    PumpRegionFile.open(
                            path,
                            coordinates[0],
                            coordinates[1],
                            PumpRegionFile.Mode.READ_WRITE,
                            Durability.STRICT)) {
                final BitSet bad = new BitSet();
                long sound = PumpFormat.HEADER_BYTES;
                final BitSet stored = file.storedChunks();
                for (int i = stored.nextSetBit(0); i >= 0; i = stored.nextSetBit(i + 1)) {
                    try {
                        final byte[] frame = file.readFrame(i);
                        final byte[] payload = ChunkFrame.decode(frame, 0, frame.length, codec);
                        PchkCodec.decode(
                                payload,
                                PumpFormat.chunkXOf(coordinates[0], i),
                                PumpFormat.chunkZOf(coordinates[1], i));
                        sound +=
                                (long) PumpFormat.sectorsFor(frame.length) * PumpFormat.SECTOR_SIZE;
                    } catch (PumpCorruptException e) {
                        bad.set(i);
                        damagedChunks.add(new Problem(name, "slot " + i + ": " + e.getMessage()));
                    }
                }
                if (!bad.isEmpty() && !dropDamaged) {
                    problems.addAll(damagedChunks);
                    problems.add(
                            new Problem(
                                    name,
                                    "not compacted: "
                                            + bad.cardinality()
                                            + " damaged chunks, nothing is discarded unless asked to"));
                    return new Compaction(false, List.of(), before, before, problems);
                }
                if (bad.isEmpty() && before == sound) {
                    return new Compaction(
                            false, List.of(), before, before, problems); // compact already
                }
                final int kept = file.compactTo(partial, bad);
                try (PumpRegionFile copy =
                        PumpRegionFile.open(
                                partial,
                                coordinates[0],
                                coordinates[1],
                                PumpRegionFile.Mode.READ_ONLY,
                                Durability.STRICT)) {
                    if (copy.chunkCount() != kept) {
                        throw new PumpCorruptException(
                                "compacted copy holds "
                                        + copy.chunkCount()
                                        + " chunks, expected "
                                        + kept);
                    }
                }
                // the rename happens while the old file is still open and locked, so no writer
                // can slip in between (POSIX; replacing an open file is not possible on Windows)
                Files.move(
                        partial,
                        path,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
                syncDirectory(path.getParent());
                return new Compaction(true, damagedChunks, before, Files.size(path), problems);
            }
        } catch (IOException | RuntimeException e) {
            problems.add(new Problem(name, "not compacted: " + e.getMessage()));
            return new Compaction(false, List.of(), before, before, problems);
        } finally {
            try {
                Files.deleteIfExists(partial);
            } catch (IOException ignored) {
                // the next run removes it
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------

    private static Path regionDirectoryOf(Path directory) {
        final Path inner = directory.resolve("region");
        return Files.isDirectory(inner) ? inner : directory;
    }

    private static List<Path> listRegionFiles(Path regionDirectory) throws IOException {
        final List<Path> out = new ArrayList<>();
        if (!Files.isDirectory(regionDirectory)) return out;
        try (DirectoryStream<Path> stream =
                Files.newDirectoryStream(regionDirectory, "r.*.*.pump")) {
            for (Path p : stream) {
                if (!REGION_FILE.matcher(p.getFileName().toString()).matches()) continue;
                try {
                    coordinatesOf(p);
                    out.add(p);
                } catch (NumberFormatException ignored) {
                    // coordinates outside the int range are not valid regions
                }
            }
        }
        out.sort(Comparator.comparing(p -> p.getFileName().toString()));
        return out;
    }

    private static int[] coordinatesOf(Path path) {
        final Matcher m = REGION_FILE.matcher(path.getFileName().toString());
        if (!m.matches()) throw new IllegalArgumentException("Not a region file: " + path);
        return new int[] {Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))};
    }

    private static void syncDirectory(Path directory) {
        try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
            channel.force(true);
        } catch (IOException | UnsupportedOperationException ignored) {
            // not every file system can flush a directory; the rename is still atomic
        }
    }
}
