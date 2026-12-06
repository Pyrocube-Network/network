package net.pyrocube.core.api.world;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.minestom.server.entity.Entity;

/**
 * Teaches a world to keep one kind of entity (a mob, an NPC) with the chunk it stands in. Minestom
 * does not persist entities; every kind a codec {@linkplain #handles handles} is saved with its
 * chunk and created again when the chunk loads. Entities no codec handles, and players, are not
 * stored. Add codecs with {@link WorldConfig.Builder#entity}.
 *
 * <p>The world stores position, rotation, UUID and the entity's tags itself; the codec only owns
 * what is specific to the kind:
 *
 * <pre>{@code
 * final class BankerCodec implements EntityCodec {
 *     public Key id() { return Key.key("pyrocube", "banker"); }
 *     public boolean handles(Entity entity) { return entity instanceof Banker; }
 *     public CompoundBinaryTag save(Entity entity) {
 *         return CompoundBinaryTag.builder().putString("name", ((Banker) entity).name()).build();
 *     }
 *     public Entity create(StoredEntity stored) {
 *         return new Banker(stored.uuid(), stored.data().getString("name"));
 *     }
 * }
 * }</pre>
 *
 * <p>An entity whose codec is missing (a plugin was removed) stays in the world file and comes back
 * when the codec is registered again; nothing is lost. Implementations must be thread safe: {@link
 * #handles} and {@link #save} run on the thread that saves the chunk, {@link #create} on the thread
 * that loads it, normally not the tick thread.
 */
public interface EntityCodec {
    /** The id stored with every entity of this kind, unique among the codecs of a world. */
    Key id();

    /** Whether this codec stores {@code entity}. The first codec that says yes wins. */
    boolean handles(Entity entity);

    /** What is specific to {@code entity}, to be given back to {@link #create}. */
    CompoundBinaryTag save(Entity entity);

    /**
     * Builds the entity again, with the UUID of {@code stored}. The world then restores its tags
     * and puts it at its position.
     */
    Entity create(StoredEntity stored);
}
