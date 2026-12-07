package net.pyrocube.core.internal.pump.minestom;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.CoordConversion;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.Player;
import net.minestom.server.event.instance.InstanceChunkLoadEvent;
import net.minestom.server.instance.Chunk;
import net.minestom.server.instance.EntityTracker;
import net.minestom.server.instance.Instance;
import net.minestom.server.tag.Tag;
import net.pyrocube.core.internal.pump.PumpLimitException;
import net.pyrocube.core.internal.pump.chunk.PumpChunk;
import net.pyrocube.core.internal.pump.entity.ChunkEntities;
import net.pyrocube.core.internal.pump.entity.PumpEntity;

/**
 * The entities a {@link PumpChunkLoader} persists: the registry of {@link EntityCodec}s and the
 * logic that stores the entities of a chunk when it is saved and spawns them when it is loaded.
 * Stored form: {@link ChunkEntities}, one compound per entity in the custom data of its chunk,
 * committed atomically with the chunk's blocks.
 *
 * <pre>{@code
 * PumpEntities entities = new PumpEntities().register(new BankerCodec());
 * PumpChunkLoader loader =
 *         new PumpChunkLoader(world, dimension, PumpLoaderOptions.defaults().withEntities(entities));
 * }</pre>
 *
 * <p><b>Saving.</b> Every entity in the chunk (the players never) that a codec {@linkplain
 * EntityCodec#handles handles} is stored. Entities no codec handles, such as items, projectiles and
 * plain entities, are not persisted.
 *
 * <p><b>Loading.</b> When Minestom has finished loading a chunk ({@link InstanceChunkLoadEvent}),
 * each stored entity is created by its codec and spawned. An entity stays in the file, unspawned,
 * and is tried again at the next load if its id has no codec (a plugin was removed), its data is
 * invalid, or the codec fails; nothing is lost. An entity whose UUID is already alive in the
 * instance is dropped, which is how the copy left behind by an entity that crossed a chunk border
 * between two saves disappears.
 *
 * <p><b>Rules for users.</b> Register every codec before the first chunk loads. One registry serves
 * one loader and so one instance. A chunk is saved when it is unloaded (the loader's {@code
 * saveOnUnload}, on by default), entities included, because Minestom removes the entities of an
 * unloaded chunk; with that option off, save a chunk before it is unloaded.
 *
 * <p>Thread-safe: codecs can be registered, and chunks loaded and saved, from any thread.
 */
public final class PumpEntities {
    private static final System.Logger LOG = System.getLogger(PumpEntities.class.getName());

    /** The stored entities of a loaded chunk that are not alive (yet). */
    private record Pending(Chunk chunk, List<CompoundBinaryTag> entities) {}

    private final Map<String, EntityCodec> byId = new ConcurrentHashMap<>();
    private final List<EntityCodec> codecs = new CopyOnWriteArrayList<>();
    private final Map<Long, Pending> pending = new ConcurrentHashMap<>();
    private final AtomicReference<Instance> listeningOn = new AtomicReference<>();

    /**
     * Adds a codec.
     *
     * @throws IllegalArgumentException if a codec with the same id is registered already
     */
    public PumpEntities register(EntityCodec codec) {
        if (byId.putIfAbsent(codec.id().asString(), codec) != null) {
            throw new IllegalArgumentException("Entity codec already registered: " + codec.id());
        }
        codecs.add(codec);
        return this;
    }

    // ---------------------------------------------------------------------------------------
    // Load
    // ---------------------------------------------------------------------------------------

    /**
     * Takes over the entities stored in {@code data} from the chunk, which the loader has just
     * populated, and makes sure they are spawned once the chunk is live.
     */
    void loaded(Instance instance, Chunk chunk, PumpChunk data) throws PumpLimitException {
        chunk.removeTag(Tag.NBT(ChunkEntities.KEY)); // the loader owns these, not the chunk's tags
        chunk.removeTag(Tag.NBT(ChunkEntities.PENDING_KEY));
        final List<CompoundBinaryTag> stored =
                data.customData() == null ? List.of() : ChunkEntities.read(data.customData());
        if (!stored.isEmpty()) pending.put(index(chunk), new Pending(chunk, List.copyOf(stored)));
        if (listeningOn.getAndSet(instance) != instance) {
            instance.eventNode()
                    .addListener(
                            InstanceChunkLoadEvent.class,
                            e -> spawn(e.getInstance(), e.getChunk()));
        }
    }

    void unloaded(Chunk chunk) {
        pending.computeIfPresent(index(chunk), (k, p) -> p.chunk() == chunk ? null : p);
    }

    private void spawn(Instance instance, Chunk chunk) {
        final Pending todo = pending.get(index(chunk));
        if (todo == null || todo.chunk() != chunk) return;
        for (CompoundBinaryTag tag : todo.entities()) {
            try {
                final PumpEntity stored = PumpEntity.fromNbt(tag);
                final EntityCodec codec = byId.get(stored.id());
                if (codec == null) {
                    LOG.log(
                            System.Logger.Level.WARNING,
                            "No codec for entity '{0}', keeping it unspawned",
                            stored.id());
                    continue;
                }
                if (instance.getEntityByUuid(stored.uuid()) != null) {
                    LOG.log(
                            System.Logger.Level.WARNING,
                            "Entity {0} is alive already, dropping its stored copy",
                            stored.uuid());
                    forget(chunk, stored.uuid());
                    continue;
                }
                final Entity entity = codec.create(stored);
                if (!entity.getUuid().equals(stored.uuid())) {
                    throw new IllegalStateException(
                            "Codec " + codec.id() + " created an entity with another UUID");
                }
                entity.tagHandler().updateContent(stored.tags());
                final var spawned =
                        entity.setInstance(
                                instance,
                                new Pos(
                                        stored.x(),
                                        stored.y(),
                                        stored.z(),
                                        stored.yaw(),
                                        stored.pitch()));
                if (spawned != null) {
                    spawned.thenRun(() -> {
                        if (entity.getInstance() == instance) forget(chunk, stored.uuid());
                    });
                }
            } catch (Exception e) {
                MinecraftServer.getExceptionManager().handleException(e); // stays stored
            }
        }
    }

    /** The entity is alive (or a duplicate): its stored form must not be written back. */
    private void forget(Chunk chunk, UUID uuid) {
        pending.computeIfPresent(
                index(chunk),
                (k, p) -> {
                    if (p.chunk() != chunk) return p;
                    final List<CompoundBinaryTag> rest = without(p.entities(), Set.of(uuid));
                    return rest.isEmpty() ? null : new Pending(chunk, rest);
                });
    }

    // ---------------------------------------------------------------------------------------
    // Save
    // ---------------------------------------------------------------------------------------

    /**
     * {@code data} with the entities of {@code chunk} in its custom data: the living ones a codec
     * handles, plus the stored ones that have not been spawned.
     */
    PumpChunk capture(Chunk chunk, PumpChunk data) throws PumpLimitException {
        final Pending todo = pending.get(index(chunk));
        final boolean hasUnspawned = todo != null && todo.chunk() == chunk;
        if (codecs.isEmpty() && !hasUnspawned) return data; // nothing to store: the common default
        final Instance instance = chunk.getInstance();
        final List<CompoundBinaryTag> live = new ArrayList<>();
        final Set<UUID> alive = new HashSet<>();
        for (Entity entity :
                instance.getEntityTracker()
                        .chunkEntities(
                                chunk.getChunkX(),
                                chunk.getChunkZ(),
                                EntityTracker.Target.ENTITIES)) {
            if (entity instanceof Player || entity.isRemoved()) continue;
            final EntityCodec codec = codecFor(entity);
            if (codec == null) continue;
            final Pos at = entity.getPosition();
            live.add(
                    new PumpEntity(
                                    codec.id().asString(),
                                    entity.getUuid(),
                                    at.x(),
                                    at.y(),
                                    at.z(),
                                    at.yaw(),
                                    at.pitch(),
                                    entity.tagHandler().asCompound(),
                                    codec.save(entity))
                            .toNbt());
            alive.add(entity.getUuid());
        }
        final List<CompoundBinaryTag> unspawned =
                hasUnspawned ? without(todo.entities(), alive) : List.of();
        final CompoundBinaryTag custom =
                data.customData() == null ? CompoundBinaryTag.empty() : data.customData();
        return data.toBuilder().customData(ChunkEntities.write(custom, live, unspawned)).build();
    }

    private EntityCodec codecFor(Entity entity) {
        for (EntityCodec codec : codecs) if (codec.handles(entity)) return codec;
        return null;
    }

    private static List<CompoundBinaryTag> without(List<CompoundBinaryTag> list, Set<UUID> uuids) {
        return list.stream()
                .filter(t -> {
                    final UUID uuid = PumpEntity.uuidOf(t);
                    return uuid == null || !uuids.contains(uuid);
                })
                .toList();
    }

    private static long index(Chunk chunk) {
        return CoordConversion.chunkIndex(chunk.getChunkX(), chunk.getChunkZ());
    }
}
