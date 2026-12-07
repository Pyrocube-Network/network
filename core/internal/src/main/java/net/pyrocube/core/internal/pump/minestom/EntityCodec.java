package net.pyrocube.core.internal.pump.minestom;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.minestom.server.entity.Entity;
import net.pyrocube.core.internal.pump.entity.PumpEntity;

/**
 * Teaches {@link PumpEntities} to save and recreate one kind of entity: a mob, an NPC, a shop
 * keeper, anything that has to survive a restart. Register one per kind.
 *
 * <pre>{@code
 * entities.register(new EntityCodec() {
 *     public Key id() { return Key.key("pyrocube", "banker"); }
 *     public boolean handles(Entity entity) { return entity instanceof Banker; }
 *     public CompoundBinaryTag save(Entity entity) {
 *         return CompoundBinaryTag.builder().putString("name", ((Banker) entity).name()).build();
 *     }
 *     public Entity create(PumpEntity stored) {
 *         return new Banker(stored.uuid(), stored.data().getString("name"));
 *     }
 * });
 * }</pre>
 *
 * <p>Position, rotation, UUID and the entity's tag handler are saved and restored by {@link
 * PumpEntities}, the codec only owns what is specific to the kind (its {@code data}). Everything
 * that is not derivable from those, for instance equipment, a dialogue state or an owner, belongs
 * in {@link #save}. Metadata and AI goals are not stored: {@link #create} rebuilds them, the same
 * way it does for a freshly spawned one.
 *
 * <p>Implementations must be thread-safe: {@link #handles} and {@link #save} run on the thread that
 * saves the chunk, {@link #create} on the thread that loads it, normally not the tick thread and
 * concurrently for different chunks. Read state through fields that are safe to read from there
 * (volatile fields, atomics, tags).
 */
public interface EntityCodec {
    /** The id stored with every entity of this kind, unique among the registered codecs. */
    Key id();

    /** Whether this codec stores {@code entity}. The first registered codec that says yes wins. */
    boolean handles(Entity entity);

    /**
     * The state of {@code entity} that {@link #create} needs, besides what {@link PumpEntities}
     * stores itself. May be empty. An exception aborts the save of the chunk, so that the previous
     * contents of the file stay in place rather than the entity vanishing from it.
     */
    CompoundBinaryTag save(Entity entity);

    /**
     * A new entity for {@code stored}, not yet in an instance. Its UUID <b>must</b> be {@code
     * stored.uuid()}. {@link PumpEntities} spawns it at the stored position and rotation and
     * restores its tag handler. An exception keeps the entity in the file, unspawned, for the next
     * load.
     */
    Entity create(PumpEntity stored);
}
