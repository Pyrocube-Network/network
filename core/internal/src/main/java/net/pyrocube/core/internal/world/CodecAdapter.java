package net.pyrocube.core.internal.world;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.pyrocube.core.api.world.StoredEntity;
import net.pyrocube.core.internal.pump.entity.PumpEntity;

/** An api {@link net.pyrocube.core.api.world.EntityCodec} as the codec of the PUMP loader. */
final class CodecAdapter implements net.pyrocube.core.internal.pump.minestom.EntityCodec {
    private final net.pyrocube.core.api.world.EntityCodec codec;

    CodecAdapter(net.pyrocube.core.api.world.EntityCodec codec) {
        this.codec = codec;
    }

    @Override
    public Key id() {
        return codec.id();
    }

    @Override
    public boolean handles(Entity entity) {
        return codec.handles(entity);
    }

    @Override
    public CompoundBinaryTag save(Entity entity) {
        return codec.save(entity);
    }

    @Override
    public Entity create(PumpEntity stored) {
        return codec.create(
                new StoredEntity(
                        stored.uuid(),
                        new Pos(stored.x(), stored.y(), stored.z(), stored.yaw(), stored.pitch()),
                        stored.data()));
    }
}
