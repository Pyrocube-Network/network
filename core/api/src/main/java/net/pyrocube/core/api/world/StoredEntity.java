package net.pyrocube.core.api.world;

import java.util.UUID;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.minestom.server.coordinate.Pos;

/**
 * An entity as it was stored, given to {@link EntityCodec#create}.
 *
 * @param uuid the UUID the created entity must have
 * @param position where it stood, with its rotation
 * @param data what {@link EntityCodec#save} returned, never {@code null}
 */
public record StoredEntity(UUID uuid, Pos position, CompoundBinaryTag data) {}
