package net.pyrocube.core.internal.pump.entity;

import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.nbt.BinaryTag;
import net.kyori.adventure.nbt.BinaryTagTypes;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.kyori.adventure.nbt.ListBinaryTag;
import net.pyrocube.core.internal.pump.PumpLimitException;

/**
 * Where a chunk's entities live in the file: two lists of {@linkplain PumpEntity entity compounds}
 * in the chunk's custom data (spec §5.6), which every conforming reader and writer preserves, so
 * the entities commit atomically together with the blocks of their chunk and no new flag or file
 * type is needed.
 *
 * <table>
 *   <caption>Reserved custom data keys</caption>
 *   <tr><th>Key</th><th>Content</th></tr>
 *   <tr><td>{@value #KEY}</td><td>the entities that were alive when the chunk was saved</td></tr>
 *   <tr><td>{@value #PENDING_KEY}</td><td>entities the server could not spawn: no codec is
 *       registered for their id (a plugin was removed) or their data is invalid. They are kept
 *       unchanged so that nothing is lost, and tried again at the next load.</td></tr>
 * </table>
 *
 * <p>A reader merges both lists. A writer puts the live entities under {@code pump:entities} and
 * whatever it did not spawn under {@code pump:pending_entities}.
 *
 * <p>Pure functions on compounds, no state, safe to call from any thread.
 */
public final class ChunkEntities {
    /** Custom data key of the entities alive at the last save. */
    public static final String KEY = "pump:entities";

    /** Custom data key of the entities that were not spawned. */
    public static final String PENDING_KEY = "pump:pending_entities";

    /** Most entities one chunk may store, like the other per-chunk lists (spec §7.1). */
    public static final int MAX_ENTITIES = 65_536;

    private ChunkEntities() {}

    /**
     * The entity compounds of both keys, live ones first. Elements that are not compounds are
     * skipped; compounds are returned as they are, without validation (see {@link
     * PumpEntity#fromNbt}).
     *
     * @throws PumpLimitException if there are more than {@value #MAX_ENTITIES}
     */
    public static List<CompoundBinaryTag> read(CompoundBinaryTag customData)
            throws PumpLimitException {
        final List<CompoundBinaryTag> out = new ArrayList<>();
        for (String key : new String[] {KEY, PENDING_KEY}) {
            if (customData.get(key) instanceof ListBinaryTag list) {
                for (BinaryTag element : list) {
                    if (element instanceof CompoundBinaryTag entity) out.add(entity);
                }
            }
        }
        checkCount(out.size());
        return out;
    }

    /** {@code customData} without the two entity keys. */
    public static CompoundBinaryTag strip(CompoundBinaryTag customData) {
        return customData.remove(KEY).remove(PENDING_KEY);
    }

    /**
     * {@code customData} with its entity keys replaced.
     *
     * @param live the entities alive now, the key is omitted when empty
     * @param pending the entities that were not spawned, the key is omitted when empty
     * @throws PumpLimitException if there are more than {@value #MAX_ENTITIES} in all
     */
    public static CompoundBinaryTag write(
            CompoundBinaryTag customData,
            List<CompoundBinaryTag> live,
            List<CompoundBinaryTag> pending)
            throws PumpLimitException {
        checkCount(live.size() + pending.size());
        final CompoundBinaryTag.Builder out = CompoundBinaryTag.builder().put(strip(customData));
        if (!live.isEmpty()) out.put(KEY, list(live));
        if (!pending.isEmpty()) out.put(PENDING_KEY, list(pending));
        return out.build();
    }

    /** The compounds as a tag list. */
    public static ListBinaryTag list(List<CompoundBinaryTag> entities) {
        return ListBinaryTag.listBinaryTag(BinaryTagTypes.COMPOUND, List.copyOf(entities));
    }

    private static void checkCount(int count) throws PumpLimitException {
        if (count > MAX_ENTITIES)
            throw new PumpLimitException("entities per chunk", count, MAX_ENTITIES);
    }
}
