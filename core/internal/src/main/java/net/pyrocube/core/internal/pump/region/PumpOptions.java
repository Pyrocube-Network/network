package net.pyrocube.core.internal.pump.region;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Executor;
import net.pyrocube.core.internal.pump.io.ZstdCodec;

/**
 * Tuning knobs of a {@link PumpStorage} and of a {@link
 * net.pyrocube.core.internal.pump.level.PumpDataStore}. Instances are immutable, use the {@code
 * with} methods to derive variants of {@link #defaults()}.
 *
 * <p>The data store ignores {@code maxOpenRegions} and {@code parallelism}.
 *
 * @param compressionLevel Zstandard level, 3 is the default, higher trades CPU for size
 * @param maxOpenRegions region files kept open at once, least recently used ones are closed
 * @param durability flush barrier policy, see {@link Durability}
 * @param executor runs the parallel stages, {@code null} for an internal virtual-thread executor
 * @param parallelism maximum concurrently running encode, decode and commit tasks
 * @param readOnly never write, never create files and do not lock them
 * @param closeTimeout how long {@code close()} waits for running operations before closing the
 *     files under them
 */
public record PumpOptions(
        int compressionLevel,
        int maxOpenRegions,
        Durability durability,
        Executor executor,
        int parallelism,
        boolean readOnly,
        Duration closeTimeout) {

    public PumpOptions {
        if (maxOpenRegions < 1) throw new IllegalArgumentException("maxOpenRegions must be >= 1");
        if (parallelism < 1) throw new IllegalArgumentException("parallelism must be >= 1");
        if (durability == null) throw new IllegalArgumentException("durability");
        Objects.requireNonNull(closeTimeout, "closeTimeout");
        if (closeTimeout.isNegative()) throw new IllegalArgumentException("closeTimeout < 0");
    }

    public static PumpOptions defaults() {
        return new PumpOptions(
                ZstdCodec.DEFAULT_LEVEL,
                64,
                Durability.STRICT,
                null,
                Runtime.getRuntime().availableProcessors(),
                false,
                Duration.ofSeconds(30));
    }

    public PumpOptions withCompressionLevel(int level) {
        return new PumpOptions(
                level, maxOpenRegions, durability, executor, parallelism, readOnly, closeTimeout);
    }

    public PumpOptions withMaxOpenRegions(int max) {
        return new PumpOptions(
                compressionLevel, max, durability, executor, parallelism, readOnly, closeTimeout);
    }

    public PumpOptions withDurability(Durability value) {
        return new PumpOptions(
                compressionLevel,
                maxOpenRegions,
                value,
                executor,
                parallelism,
                readOnly,
                closeTimeout);
    }

    public PumpOptions withExecutor(Executor value) {
        return new PumpOptions(
                compressionLevel,
                maxOpenRegions,
                durability,
                value,
                parallelism,
                readOnly,
                closeTimeout);
    }

    public PumpOptions withParallelism(int value) {
        return new PumpOptions(
                compressionLevel,
                maxOpenRegions,
                durability,
                executor,
                value,
                readOnly,
                closeTimeout);
    }

    public PumpOptions withReadOnly(boolean value) {
        return new PumpOptions(
                compressionLevel,
                maxOpenRegions,
                durability,
                executor,
                parallelism,
                value,
                closeTimeout);
    }

    public PumpOptions withCloseTimeout(Duration value) {
        return new PumpOptions(
                compressionLevel,
                maxOpenRegions,
                durability,
                executor,
                parallelism,
                readOnly,
                value);
    }
}
