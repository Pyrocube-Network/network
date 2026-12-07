package net.pyrocube.core.internal.pump.level;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.pyrocube.core.internal.pump.PumpCorruptException;
import net.pyrocube.core.internal.pump.PumpException;
import net.pyrocube.core.internal.pump.PumpFormat;
import net.pyrocube.core.internal.pump.chunk.ChunkFrame;
import net.pyrocube.core.internal.pump.chunk.EncodedChunk;
import net.pyrocube.core.internal.pump.concurrent.Async;
import net.pyrocube.core.internal.pump.concurrent.Gate;
import net.pyrocube.core.internal.pump.io.ByteWriter;
import net.pyrocube.core.internal.pump.io.NbtIO;
import net.pyrocube.core.internal.pump.io.ZstdCodec;
import net.pyrocube.core.internal.pump.region.BackupReport;
import net.pyrocube.core.internal.pump.region.PumpOptions;

/**
 * A thread-safe store of named NBT compounds in a directory: the {@code level.dat} of a PUMP world,
 * and, because it is the same mechanism, Anvil's {@code data/*.dat} (maps, raids, scoreboards) and
 * {@code playerdata/<uuid>.dat} as well.
 *
 * <p>Each compound {@code name} lives in {@code <dir>/<name>.pdat}. The file is a {@code PDAT}
 * container, specified in {@code docs/pump/LEVEL.md}:
 *
 * <pre>
 * 0x00  4  magic "PDAT"
 * 0x04  1  version, 1
 * 0x05  .  chunk frame of §4.1: u32 uncompressed_len, u64 XXH64, Zstandard frame
 *          of an unnamed TAG_Compound
 * </pre>
 *
 * so it has the integrity checking, compression and size bound of a chunk without a second format.
 *
 * <h2>Atomic replacement</h2>
 *
 * Writing follows the idea of the region commit of §6.2, scaled to one small file:
 *
 * <ol>
 *   <li>the new bytes go to {@code <name>.pdat.tmp} and are flushed to stable storage (barrier 1);
 *   <li>the current file is renamed to {@code <name>.pdat_old}, the previous good version, the
 *       equivalent of {@code level.dat_old};
 *   <li>the temporary file is renamed over {@code <name>.pdat}, then the directory is flushed
 *       (barrier 2).
 * </ol>
 *
 * Renames are atomic, so a crash leaves the old file, the new file, or (between the two renames)
 * only the backup. A reader that finds the main file missing or damaged falls back to the backup,
 * so the worst outcome of any crash is losing the newest write, never a torn or missing compound.
 * The files are small and rarely written, so this store always flushes, whatever {@link
 * PumpOptions#durability()} says.
 *
 * <h2>Concurrency</h2>
 *
 * <ul>
 *   <li>Every method may be called from any thread. Reads take no lock while the main file is
 *       intact: they see either the old or the new complete file. Only a read that finds the main
 *       file missing or damaged waits for the writers of that name, to tell a crash from a write in
 *       progress, before it falls back to the backup.
 *   <li>Writes and deletes of the same name are serialized by a striped lock (64 stripes, so
 *       different names rarely wait for each other). CPU work (NBT and Zstandard) happens before
 *       the lock.
 *   <li>The first write takes an exclusive OS lock on {@code <dir>/session.lock} (the analog of
 *       Anvil's {@code session.lock}) and keeps it until {@link #close()}, so two servers cannot
 *       both write the same world. Opening, reading and read-only stores never lock.
 *   <li>{@link #close()} waits for running operations, see {@link Gate}.
 *   <li>Every blocking method has an {@code ...Async} twin on its own virtual thread.
 * </ul>
 *
 * <p>Names are 1 to 128 characters of {@code [A-Za-z0-9_.-]} starting with a letter or digit, which
 * makes a UUID or a name like {@code raids} valid and path traversal impossible.
 */
public final class PumpDataStore implements AutoCloseable {
    private static final System.Logger LOGGER = System.getLogger(PumpDataStore.class.getName());

    /** File extension of a stored compound. */
    public static final String EXTENSION = ".pdat";

    /** The name {@link #readLevel()} and {@link #writeLevel} use. */
    public static final String LEVEL = "level";

    /** The file holding the OS lock of a writing store. */
    public static final String LOCK_FILE = "session.lock";

    private static final byte[] MAGIC = {'P', 'D', 'A', 'T'};
    private static final int VERSION = 1;
    private static final int PREFIX_BYTES = MAGIC.length + 1;
    private static final long MAX_FILE_BYTES =
            PREFIX_BYTES
                    + PumpFormat.FRAME_HEADER_BYTES
                    + ZstdCodec.compressBound(PumpFormat.MAX_DECOMPRESSED_CHUNK_BYTES);
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}");
    private static final Pattern FILE = Pattern.compile("(.+)\\.pdat(_old)?");
    private static final int STRIPES = 64;

    /**
     * Session locks held by this JVM. POSIX locks belong to the process, not to the channel: a
     * second channel on the same file that is opened and closed would silently release the lock of
     * the first. So a second store of the same world in this JVM is refused here, before it opens
     * the file at all.
     */
    private static final Set<Path> HELD_IN_THIS_JVM = ConcurrentHashMap.newKeySet();

    private final Path directory;
    private final PumpOptions options;
    private final ZstdCodec codec;
    private final Gate gate;
    private final AtomicBoolean closeStarted = new AtomicBoolean();
    private final ReentrantLock[] stripes = new ReentrantLock[STRIPES];

    private final ReentrantLock sessionMonitor = new ReentrantLock();
    private volatile boolean sessionHeld;
    private FileChannel sessionChannel; // guarded by sessionMonitor
    private FileLock sessionLock; // guarded by sessionMonitor
    private Path sessionKey; // guarded by sessionMonitor

    private PumpDataStore(Path directory, PumpOptions options) {
        this.directory = directory;
        this.options = options;
        this.codec = new ZstdCodec(options.compressionLevel());
        this.gate = new Gate("PUMP data store " + directory);
        for (int i = 0; i < STRIPES; i++) stripes[i] = new ReentrantLock();
    }

    /** Opens a store rooted at {@code directory}, which is created on the first write. */
    public static PumpDataStore open(Path directory, PumpOptions options) {
        return new PumpDataStore(directory, options);
    }

    public static PumpDataStore open(Path directory) {
        return open(directory, PumpOptions.defaults());
    }

    public Path directory() {
        return directory;
    }

    // ---------------------------------------------------------------------------------------
    // Reads
    // ---------------------------------------------------------------------------------------

    /**
     * Reads the compound {@code name}. If the main file is missing or damaged the backup of the
     * previous write is returned instead (with a warning in the log).
     *
     * @return the compound, or {@code null} if nothing is stored under that name
     * @throws PumpCorruptException if the stored data cannot be read and there is no usable backup
     */
    public CompoundBinaryTag read(String name) throws IOException {
        checkName(name);
        gate.enter();
        try {
            final Path main = file(name, EXTENSION);
            try {
                return decode(main); // the common case takes no lock
            } catch (NoSuchFileException | PumpCorruptException unsettled) {
                // Missing: nothing was written, a crash left only the backup, or a writer is
                // between its two renames. Damaged: a bad disk. Only a writer-free look can tell
                // them apart, so wait for the writers of this name and decide again.
            }
            final ReentrantLock lock = stripe(name);
            lock.lock();
            try {
                return readSettled(name, main, file(name, EXTENSION + "_old"));
            } finally {
                lock.unlock();
            }
        } finally {
            gate.exit();
        }
    }

    /** The slow path of {@link #read}: no writer of this name is running. */
    private CompoundBinaryTag readSettled(String name, Path main, Path backup) throws IOException {
        PumpCorruptException mainFailure = null;
        try {
            return decode(main);
        } catch (NoSuchFileException absent) {
            // fall through to the backup
        } catch (PumpCorruptException e) {
            mainFailure = e;
            LOGGER.log(
                    System.Logger.Level.WARNING,
                    "{0} is damaged ({1}), trying the backup",
                    main,
                    e.getMessage());
        }
        try {
            final CompoundBinaryTag recovered = decode(backup);
            LOGGER.log(
                    System.Logger.Level.WARNING,
                    "Recovered {0} from its backup {1}, the newest write is lost",
                    name,
                    backup);
            return recovered;
        } catch (NoSuchFileException absent) {
            if (mainFailure != null) throw mainFailure;
            return null;
        } catch (PumpCorruptException e) {
            if (mainFailure == null) throw e;
            mainFailure.addSuppressed(e);
            throw mainFailure;
        }
    }

    /** Whether a compound is stored under {@code name} (without reading it). */
    public boolean exists(String name) throws IOException {
        checkName(name);
        gate.enter();
        try {
            return Files.isRegularFile(file(name, EXTENSION))
                    || Files.isRegularFile(file(name, EXTENSION + "_old"));
        } finally {
            gate.exit();
        }
    }

    /** The stored names in alphabetical order. */
    public List<String> names() throws IOException {
        gate.enter();
        try {
            return listNames();
        } finally {
            gate.exit();
        }
    }

    private List<String> listNames() throws IOException {
        final TreeSet<String> names = new TreeSet<>();
        if (!Files.isDirectory(directory)) return List.of();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory)) {
            for (Path p : stream) {
                final Matcher m = FILE.matcher(p.getFileName().toString());
                if (m.matches() && NAME.matcher(m.group(1)).matches()) names.add(m.group(1));
            }
        }
        return new ArrayList<>(names);
    }

    /**
     * Replaces the compound {@code name} with {@code change} applied to it, as one step: no other
     * write of the same name happens between the read and the write, so concurrent updates add up
     * instead of overwriting each other.
     *
     * @param change receives the stored compound, an empty one if nothing is stored, and returns
     *     the compound to store; runs while the name is locked, so keep it short
     * @return the stored compound
     */
    public CompoundBinaryTag update(String name, UnaryOperator<CompoundBinaryTag> change)
            throws IOException {
        checkName(name);
        requireWritable();
        gate.enter();
        try {
            final ReentrantLock lock = stripe(name); // reentrant: read and write take it again
            lock.lock();
            try {
                final CompoundBinaryTag current = read(name);
                final CompoundBinaryTag next =
                        change.apply(current == null ? CompoundBinaryTag.empty() : current);
                write(name, next);
                return next;
            } finally {
                lock.unlock();
            }
        } finally {
            gate.exit();
        }
    }

    /**
     * Copies every stored compound into {@code target} (created if needed) while the store stays in
     * use. Each name is copied under its write lock, so it is the version of one instant, never a
     * file between two renames. The backups ({@code _old}) are not copied. Each file appears under
     * its final name only when complete and flushed.
     */
    public BackupReport backupTo(Path target) throws IOException {
        gate.enter();
        try {
            Files.createDirectories(target);
            int files = 0;
            long bytes = 0;
            for (String name : listNames()) {
                final ReentrantLock lock = stripe(name);
                lock.lock();
                try {
                    Path source = file(name, EXTENSION);
                    if (!Files.isRegularFile(source)) source = file(name, EXTENSION + "_old");
                    if (!Files.isRegularFile(source)) continue; // deleted meanwhile
                    final Path destination = target.resolve(name + EXTENSION);
                    if (Files.exists(destination)) {
                        throw new FileAlreadyExistsException(destination.toString());
                    }
                    final Path partial = target.resolve(name + EXTENSION + ".partial");
                    Files.copy(source, partial, StandardCopyOption.REPLACE_EXISTING);
                    try (FileChannel channel =
                            FileChannel.open(partial, StandardOpenOption.WRITE)) {
                        channel.force(true);
                    }
                    bytes += Files.size(partial);
                    Files.move(partial, destination, StandardCopyOption.ATOMIC_MOVE);
                    files++;
                } finally {
                    lock.unlock();
                }
            }
            syncDirectory(target);
            return new BackupReport(files, bytes);
        } finally {
            gate.exit();
        }
    }

    public CompletableFuture<BackupReport> backupToAsync(Path target) {
        return Async.supply(() -> backupTo(target));
    }

    /**
     * Checks every stored file, the backups included, without changing anything.
     *
     * @return one description per file that cannot be read, empty if all are sound
     */
    public List<String> verifyAll() throws IOException {
        gate.enter();
        try {
            final List<String> problems = new ArrayList<>();
            for (String name : listNames()) {
                for (String suffix : new String[] {EXTENSION, EXTENSION + "_old"}) {
                    final Path path = file(name, suffix);
                    try {
                        decode(path);
                    } catch (NoSuchFileException absent) {
                        // a name may have only one of the two files
                    } catch (PumpCorruptException e) {
                        problems.add(e.getMessage());
                    }
                }
            }
            return problems;
        } finally {
            gate.exit();
        }
    }

    /** Reads the level of this directory, {@code null} if it was never saved. */
    public LevelData readLevel() throws IOException {
        final CompoundBinaryTag tag = read(LEVEL);
        return tag == null ? null : LevelData.fromNbt(tag);
    }

    // ---------------------------------------------------------------------------------------
    // Writes
    // ---------------------------------------------------------------------------------------

    /**
     * Stores {@code data} under {@code name}, replacing the previous version atomically and keeping
     * it as the backup.
     *
     * @throws PumpException if the store is read-only, closed, or another process holds the world
     */
    public void write(String name, CompoundBinaryTag data) throws IOException {
        checkName(name);
        requireWritable();
        gate.enter();
        try {
            final byte[] bytes = encode(data);
            acquireSessionLock();
            final ReentrantLock lock = stripe(name);
            lock.lock();
            try {
                Files.createDirectories(directory);
                final Path main = file(name, EXTENSION);
                final Path temp = file(name, EXTENSION + ".tmp");
                final Path backup = file(name, EXTENSION + "_old");
                writeAndFlush(temp, bytes);
                final boolean hadMain = Files.exists(main);
                if (hadMain) replace(main, backup);
                try {
                    replace(temp, main);
                } catch (IOException | RuntimeException e) {
                    if (hadMain) restore(backup, main, e);
                    throw e;
                }
                syncDirectory(directory);
            } finally {
                lock.unlock();
            }
        } finally {
            gate.exit();
        }
    }

    /**
     * Removes {@code name} and its backup.
     *
     * @return whether anything was stored
     */
    public boolean delete(String name) throws IOException {
        checkName(name);
        requireWritable();
        gate.enter();
        try {
            acquireSessionLock();
            final ReentrantLock lock = stripe(name);
            lock.lock();
            try {
                // The backup goes first: a crash in between must not resurrect the deleted data.
                final boolean a = Files.deleteIfExists(file(name, EXTENSION + "_old"));
                final boolean b = Files.deleteIfExists(file(name, EXTENSION + ".tmp"));
                final boolean c = Files.deleteIfExists(file(name, EXTENSION));
                if (a || b || c) syncDirectory(directory);
                return a || c;
            } finally {
                lock.unlock();
            }
        } finally {
            gate.exit();
        }
    }

    /** Stores the level of this directory. */
    public void writeLevel(LevelData level) throws IOException {
        write(LEVEL, level.toNbt());
    }

    // ---------------------------------------------------------------------------------------
    // Asynchronous variants
    // ---------------------------------------------------------------------------------------

    public CompletableFuture<CompoundBinaryTag> readAsync(String name) {
        return Async.supply(() -> read(name));
    }

    public CompletableFuture<Void> writeAsync(String name, CompoundBinaryTag data) {
        return Async.run(() -> write(name, data));
    }

    public CompletableFuture<Boolean> deleteAsync(String name) {
        return Async.supply(() -> delete(name));
    }

    public CompletableFuture<Boolean> existsAsync(String name) {
        return Async.supply(() -> exists(name));
    }

    public CompletableFuture<List<String>> namesAsync() {
        return Async.supply(this::names);
    }

    public CompletableFuture<LevelData> readLevelAsync() {
        return Async.supply(this::readLevel);
    }

    public CompletableFuture<Void> writeLevelAsync(LevelData level) {
        return Async.run(() -> writeLevel(level));
    }

    /** Closes the store on its own virtual thread, see {@link #close()}. */
    public CompletableFuture<Void> closeAsync() {
        return Async.run(this::close);
    }

    // ---------------------------------------------------------------------------------------
    // Lifecycle
    // ---------------------------------------------------------------------------------------

    /**
     * Waits for running operations (at most {@link PumpOptions#closeTimeout()}), releases the
     * session lock and the Zstandard contexts. Operations started afterwards fail with a {@link
     * PumpException}. Calling it twice is harmless.
     */
    @Override
    public void close() throws IOException {
        if (!closeStarted.compareAndSet(false, true)) return;
        if (!gate.close(options.closeTimeout())) {
            LOGGER.log(
                    System.Logger.Level.WARNING,
                    "Closing {0} while operations are still running after {1}",
                    directory,
                    options.closeTimeout());
        }
        IOException failure = null;
        sessionMonitor.lock();
        try {
            sessionHeld = false;
            if (sessionLock != null && sessionLock.isValid()) {
                try {
                    sessionLock.release();
                } catch (IOException e) {
                    failure = e;
                }
            }
            if (sessionChannel != null) {
                try {
                    sessionChannel.close();
                } catch (IOException e) {
                    if (failure == null) failure = e;
                }
            }
            if (sessionKey != null) HELD_IN_THIS_JVM.remove(sessionKey);
        } finally {
            sessionMonitor.unlock();
        }
        codec.close();
        if (failure != null) throw failure;
    }

    // ---------------------------------------------------------------------------------------
    // Internals
    // ---------------------------------------------------------------------------------------

    private static void checkName(String name) {
        if (name == null || !NAME.matcher(name).matches()) {
            throw new IllegalArgumentException(
                    "Invalid data name '" + name + "', expected [A-Za-z0-9][A-Za-z0-9_.-]{0,127}");
        }
    }

    private void requireWritable() throws PumpException {
        if (options.readOnly()) throw new PumpException("Data store is read-only: " + directory);
    }

    private Path file(String name, String suffix) {
        return directory.resolve(name + suffix);
    }

    private ReentrantLock stripe(String name) {
        return stripes[(name.hashCode() & 0x7FFFFFFF) % STRIPES];
    }

    /** Takes the OS level lock of the world once, on the first write. */
    private void acquireSessionLock() throws IOException {
        if (sessionHeld) return;
        sessionMonitor.lock();
        try {
            if (sessionHeld) return;
            Files.createDirectories(directory);
            final Path key = directory.toRealPath().resolve(LOCK_FILE);
            if (!HELD_IN_THIS_JVM.add(key)) throw locked(key);
            FileChannel channel = null;
            boolean acquired = false;
            try {
                channel =
                        FileChannel.open(key, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                final FileLock lock = channel.tryLock();
                if (lock == null) throw locked(key); // another process
                // Informational only, the OS lock is what protects the world.
                final String owner =
                        "pid " + ProcessHandle.current().pid() + " " + Instant.now() + "\n";
                channel.truncate(0);
                channel.write(ByteBuffer.wrap(owner.getBytes(StandardCharsets.UTF_8)), 0);
                sessionChannel = channel;
                sessionLock = lock;
                sessionKey = key;
                sessionHeld = true;
                acquired = true;
            } catch (OverlappingFileLockException e) {
                throw locked(key); // locked through some other channel of this JVM
            } finally {
                if (!acquired) {
                    if (channel != null) channel.close();
                    HELD_IN_THIS_JVM.remove(key);
                }
            }
        } finally {
            sessionMonitor.unlock();
        }
    }

    private static PumpException locked(Path lockFile) {
        return new PumpException(
                "World is locked by another writer: "
                        + lockFile
                        + " (a world must only be opened by one server at a time)");
    }

    private byte[] encode(CompoundBinaryTag data) throws IOException {
        final ByteWriter nbt = new ByteWriter(256);
        NbtIO.write(data, nbt);
        final EncodedChunk frame = ChunkFrame.frame(nbt.array(), 0, nbt.size(), codec);
        final byte[] out = new byte[PREFIX_BYTES + frame.length()];
        System.arraycopy(MAGIC, 0, out, 0, MAGIC.length);
        out[MAGIC.length] = VERSION;
        System.arraycopy(frame.array(), 0, out, PREFIX_BYTES, frame.length());
        return out;
    }

    private CompoundBinaryTag decode(Path path) throws IOException {
        final long size = Files.size(path);
        if (size > MAX_FILE_BYTES) {
            throw new PumpCorruptException(
                    path.getFileName() + " is " + size + " bytes, more than any valid PDAT file");
        }
        final byte[] bytes = Files.readAllBytes(path);
        try {
            if (bytes.length <= PREFIX_BYTES + PumpFormat.FRAME_HEADER_BYTES) {
                throw new PumpCorruptException("file is truncated (" + bytes.length + " bytes)");
            }
            for (int i = 0; i < MAGIC.length; i++) {
                if (bytes[i] != MAGIC[i]) {
                    throw new PumpCorruptException("bad magic, not a PUMP data file");
                }
            }
            if (bytes[MAGIC.length] != VERSION) {
                throw new PumpCorruptException(
                        "unsupported PDAT version " + (bytes[MAGIC.length] & 0xFF));
            }
            final byte[] payload =
                    ChunkFrame.decode(bytes, PREFIX_BYTES, bytes.length - PREFIX_BYTES, codec);
            return NbtIO.read(payload, 0, payload.length);
        } catch (PumpCorruptException e) {
            throw new PumpCorruptException(path.getFileName() + ": " + e.getMessage(), e);
        }
    }

    private static void writeAndFlush(Path file, byte[] bytes) throws IOException {
        try (FileChannel channel =
                FileChannel.open(
                        file,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE)) {
            final ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) channel.write(buffer);
            channel.force(true);
        }
    }

    private static void replace(Path from, Path to) throws IOException {
        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** Puts the backup back after a failed swap so the main file is not left missing. */
    private static void restore(Path backup, Path main, Throwable cause) {
        try {
            replace(backup, main);
        } catch (IOException | RuntimeException e) {
            cause.addSuppressed(e);
        }
    }

    /** Flushes the directory entry of a rename. Not possible on every platform, then skipped. */
    private static void syncDirectory(Path directory) {
        try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
            channel.force(true);
        } catch (IOException | UnsupportedOperationException ignored) {
            // Windows cannot open a directory; the renames are still atomic there
        }
    }
}
