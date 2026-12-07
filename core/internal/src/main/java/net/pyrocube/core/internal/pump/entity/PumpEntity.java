package net.pyrocube.core.internal.pump.entity;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.nbt.BinaryTagTypes;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.kyori.adventure.nbt.DoubleBinaryTag;
import net.kyori.adventure.nbt.FloatBinaryTag;
import net.kyori.adventure.nbt.IntArrayBinaryTag;
import net.kyori.adventure.nbt.ListBinaryTag;
import net.kyori.adventure.nbt.NumberBinaryTag;
import net.kyori.adventure.nbt.StringBinaryTag;
import net.pyrocube.core.internal.pump.PumpCorruptException;

/**
 * One persistent entity (a mob, an NPC, anything a server wants to survive a restart) as stored in
 * the chunk it stands in. Server independent: the Minestom side turns entities into these records
 * and back, see {@code PumpEntityCodec}.
 *
 * <p>The stored form is a compound, the first four keys with the names and types vanilla uses for
 * entities so that tools that know vanilla NBT can read them:
 *
 * <pre>
 * {
 *   id: "pyrocube:banker",             // TAG_String, a namespaced key, selects the codec
 *   UUID: [I; a, b, c, d],             // TAG_Int_Array of 4: most significant half first
 *   Pos: [x, y, z],                    // TAG_List of 3 TAG_Double, absolute world coordinates
 *   Rotation: [yaw, pitch],            // TAG_List of 2 TAG_Float, optional, default 0 0
 *   "pump:tags": { ... },              // optional, the entity's tag handler content
 *   "pump:data": { ... }               // optional, state of the codec, opaque to the format
 * }
 * </pre>
 *
 * <p>The two {@code pump:} keys are prefixed because vanilla uses {@code Tags} for a list of
 * strings. Keys other than these six are ignored when reading, so a newer writer's additions do not
 * break an older reader (an entity that is not spawned keeps its original compound, see {@link
 * ChunkEntities}).
 *
 * @param id namespaced type key of the codec that owns the entity
 * @param uuid the entity's UUID
 * @param x absolute world X
 * @param y absolute world Y
 * @param z absolute world Z
 * @param yaw rotation in degrees
 * @param pitch rotation in degrees
 * @param tags content of the entity's tag handler, never {@code null}
 * @param data codec defined state, never {@code null}
 */
public record PumpEntity(
        String id,
        UUID uuid,
        double x,
        double y,
        double z,
        float yaw,
        float pitch,
        CompoundBinaryTag tags,
        CompoundBinaryTag data) {

    public static final String ID = "id";
    public static final String UUID_KEY = "UUID";
    public static final String POS = "Pos";
    public static final String ROTATION = "Rotation";
    public static final String TAGS = "pump:tags";
    public static final String DATA = "pump:data";

    public PumpEntity {
        Objects.requireNonNull(uuid, "uuid");
        if (!Key.parseable(Objects.requireNonNull(id, "id"))) {
            throw new IllegalArgumentException("Entity id is not a namespaced key: '" + id + "'");
        }
        if (!(Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z))) {
            throw new IllegalArgumentException(
                    "Entity position is not finite: " + x + ", " + y + ", " + z);
        }
        if (!(Float.isFinite(yaw) && Float.isFinite(pitch))) {
            throw new IllegalArgumentException(
                    "Entity rotation is not finite: " + yaw + ", " + pitch);
        }
        tags = tags == null ? CompoundBinaryTag.empty() : tags;
        data = data == null ? CompoundBinaryTag.empty() : data;
    }

    /** The compound described in the class documentation. */
    public CompoundBinaryTag toNbt() {
        final CompoundBinaryTag.Builder out = CompoundBinaryTag.builder();
        out.putString(ID, id);
        out.put(
                UUID_KEY,
                IntArrayBinaryTag.intArrayBinaryTag(
                        (int) (uuid.getMostSignificantBits() >> 32),
                        (int) uuid.getMostSignificantBits(),
                        (int) (uuid.getLeastSignificantBits() >> 32),
                        (int) uuid.getLeastSignificantBits()));
        out.put(
                POS,
                ListBinaryTag.listBinaryTag(
                        BinaryTagTypes.DOUBLE,
                        List.of(
                                DoubleBinaryTag.doubleBinaryTag(x),
                                DoubleBinaryTag.doubleBinaryTag(y),
                                DoubleBinaryTag.doubleBinaryTag(z))));
        out.put(
                ROTATION,
                ListBinaryTag.listBinaryTag(
                        BinaryTagTypes.FLOAT,
                        List.of(
                                FloatBinaryTag.floatBinaryTag(yaw),
                                FloatBinaryTag.floatBinaryTag(pitch))));
        if (!tags.isEmpty()) out.put(TAGS, tags);
        if (!data.isEmpty()) out.put(DATA, data);
        return out.build();
    }

    /**
     * Reads the stored form. Numbers of any width are accepted where a double or float is expected,
     * a missing {@code Rotation}, {@code pump:tags} or {@code pump:data} take their defaults.
     *
     * @throws PumpCorruptException if {@code id}, {@code UUID} or {@code Pos} is missing or
     *     malformed, or a value is not finite
     */
    public static PumpEntity fromNbt(CompoundBinaryTag tag) throws PumpCorruptException {
        if (!(tag.get(ID) instanceof StringBinaryTag id)) {
            throw new PumpCorruptException("Entity is missing the TAG_String 'id'");
        }
        final UUID parsed = uuidOf(tag);
        if (parsed == null) {
            throw new PumpCorruptException("Entity '" + id.value() + "' needs 'UUID' as 4 TAG_Int");
        }
        if (!(tag.get(POS) instanceof ListBinaryTag pos) || !isNumbers(pos, 3)) {
            throw new PumpCorruptException("Entity '" + id.value() + "' needs 'Pos' as 3 numbers");
        }
        float yaw = 0;
        float pitch = 0;
        if (tag.get(ROTATION) instanceof ListBinaryTag rotation && isNumbers(rotation, 2)) {
            yaw = rotation.getFloat(0);
            pitch = rotation.getFloat(1);
        }
        try {
            return new PumpEntity(
                    id.value(),
                    parsed,
                    pos.getDouble(0),
                    pos.getDouble(1),
                    pos.getDouble(2),
                    yaw,
                    pitch,
                    tag.getCompound(TAGS),
                    tag.getCompound(DATA));
        } catch (IllegalArgumentException e) {
            throw new PumpCorruptException("Invalid entity: " + e.getMessage(), e);
        }
    }

    private static boolean isNumbers(ListBinaryTag list, int size) {
        if (list.size() != size) return false;
        for (int i = 0; i < size; i++) if (!(list.get(i) instanceof NumberBinaryTag)) return false;
        return true;
    }

    /** The {@code UUID} of a stored entity, or {@code null} if it is missing or not 4 integers. */
    public static UUID uuidOf(CompoundBinaryTag tag) {
        if (!(tag.get(UUID_KEY) instanceof IntArrayBinaryTag uuid) || uuid.size() != 4) return null;
        final int[] u = uuid.value();
        return new UUID(
                ((long) u[0] << 32) | (u[1] & 0xFFFFFFFFL),
                ((long) u[2] << 32) | (u[3] & 0xFFFFFFFFL));
    }
}
