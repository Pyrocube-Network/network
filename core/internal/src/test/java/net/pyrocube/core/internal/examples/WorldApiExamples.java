package net.pyrocube.core.internal.examples;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityCreature;
import net.minestom.server.entity.EntityType;
import net.minestom.server.event.player.AsyncPlayerConfigurationEvent;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.block.BlockHandler;
import net.minestom.server.world.DimensionType;
import net.pyrocube.core.api.server.PyroServer;
import net.pyrocube.core.api.world.EntityCodec;
import net.pyrocube.core.api.world.StoredEntity;
import net.pyrocube.core.api.world.World;
import net.pyrocube.core.api.world.WorldConfig;
import net.pyrocube.core.api.world.Worlds;

/**
 * What a server does with the worlds api. Only {@code net.pyrocube.core.api} and Minestom are
 * imported: no server needs anything else. The code between the {@code example} markers is what
 * {@code docs/api/WORLDS.md} shows; {@code WorldApiExamplesTest} runs it and checks the document.
 */
final class WorldApiExamples {
    private WorldApiExamples() {}

    // example:begin server
    /** A server: its world is saved while it runs and saved and closed when it stops. */
    static final class LobbyServer extends PyroServer {
        private InstanceContainer lobby;

        LobbyServer() {
            super("lobby");
        }

        @Override
        protected void onInitialize() {
            // WORLD_DIR (default "world"), the overworld, autosave every 5 minutes
            lobby = openWorld(DimensionType.OVERWORLD).instance();
            // used where the world has no chunk yet
            lobby.setGenerator(unit -> unit.modifier().fillHeight(0, 40, Block.GRASS_BLOCK));
            MinecraftServer.getGlobalEventHandler()
                    .addListener(
                            AsyncPlayerConfigurationEvent.class,
                            event -> {
                                event.setSpawningInstance(lobby);
                                event.getPlayer().setRespawnPoint(new Pos(0, 41, 0));
                            });
        }

        public static void main(String[] args) {
            new LobbyServer().start();
        }
    }
    // example:end server

    /** Several worlds with their own settings, from {@code onInitialize}. Returns the config. */
    static WorldConfig configuration(Path directory) {
        // example:begin configuration
        WorldConfig config =
                WorldConfig.builder(directory, DimensionType.OVERWORLD)
                        .autosave(Duration.ofMinutes(2)) // default 5, noAutosave() for never
                        .compressionLevel(6) // Zstandard, higher is smaller and slower
                        .parallelism(4) // threads for compression and decoding
                        .saveOnUnload(true) // a chunk is saved when Minestom unloads it (default)
                        .skipUnchanged(true) // an autosave writes only what changed (default)
                        .onDamagedChunk(WorldConfig.OnDamagedChunk.REGENERATE) // or FAIL
                        .onOtherVersion(WorldConfig.OnOtherVersion.REJECT) // or ACCEPT
                        .build();

        // in a PyroServer: World nether = openWorld(config);
        // anywhere else:   World nether = Worlds.open(config);
        // example:end configuration
        return config;
    }

    /** A world without a PyroServer: tests, tools, a second world. Returns the block after a restart. */
    static int withoutAServer(Path directory) {
        // example:begin without-a-server
        WorldConfig config = WorldConfig.of(directory, DimensionType.OVERWORLD);

        World world = Worlds.open(config);
        world.instance().setGenerator(unit -> unit.modifier().fillHeight(0, 40, Block.GRASS_BLOCK));
        world.instance().loadChunk(0, 0).join();
        world.instance().setBlock(3, 41, 3, Block.GOLD_BLOCK);
        world.save().join(); // everything is durable when the future completes
        world.close(); // saves again, releases the files, stops the autosave

        World again = Worlds.open(config); // the same world, as it was
        again.instance().loadChunk(0, 0).join();
        int block = again.instance().getBlock(3, 41, 3).stateId(); // gold
        again.close();
        // example:end without-a-server
        return block;
    }

    // example:begin machine
    /** A machine is a block with a handler (its type) and NBT (its state). Nothing else is needed. */
    static final Key SMELTER = Key.key("pyrocube", "smelter");

    static final BlockHandler SMELTER_HANDLER =
            new BlockHandler() {
                @Override
                public Key getKey() {
                    return SMELTER;
                }
            };
    // example:end machine

    /** Place a machine: it keeps its handler and state across restarts. */
    static void placeMachine(World world) {
        // example:begin place-machine
        // register the handler before the first chunk loads
        MinecraftServer.getBlockManager().registerHandler(SMELTER, () -> SMELTER_HANDLER);

        CompoundBinaryTag state = CompoundBinaryTag.builder().putInt("progress", 37).build();
        world.instance()
                .setBlock(4, 41, 4, Block.BLAST_FURNACE.withHandler(SMELTER_HANDLER).withNbt(state));
        // example:end place-machine
    }

    // example:begin banker
    /** A custom NPC. */
    static final class Banker extends EntityCreature {
        final String name;

        Banker(UUID uuid, String name) {
            super(EntityType.VILLAGER, uuid);
            this.name = name;
        }
    }

    /** Position, rotation, UUID and tags are stored for you; the codec adds what is specific. */
    static final class BankerCodec implements EntityCodec {
        @Override
        public Key id() {
            return Key.key("pyrocube", "banker");
        }

        @Override
        public boolean handles(Entity entity) {
            return entity instanceof Banker;
        }

        @Override
        public CompoundBinaryTag save(Entity entity) {
            return CompoundBinaryTag.builder().putString("name", ((Banker) entity).name).build();
        }

        @Override
        public Entity create(StoredEntity stored) {
            // stored.uuid(), stored.position(), stored.data(): what save returned
            return new Banker(stored.uuid(), stored.data().getString("name"));
        }
    }
    // example:end banker

    /** Opens a world that keeps bankers. */
    static World worldWithBankers(Path directory) {
        // example:begin entities
        WorldConfig config =
                WorldConfig.builder(directory, DimensionType.OVERWORLD)
                        .entity(new BankerCodec()) // every codec, before the first chunk loads
                        .build();
        World world = Worlds.open(config);

        // a banker in the world is saved with its chunk, also when the chunk unloads, and is
        // back, at the same place, when the chunk loads again
        new Banker(UUID.randomUUID(), "Mira").setInstance(world.instance(), new Pos(5.5, 41, 5.5));
        // example:end entities
        return world;
    }

    /** Player data and data of your own. Returns the coins of the player. */
    static int playersAndData(World world, UUID player) throws IOException {
        // example:begin players-and-data
        // one compound per player, kept in <world>/playerdata/<uuid>.pdat
        CompoundBinaryTag saved = world.players().load(player); // null for a new player
        world.players().save(player, CompoundBinaryTag.builder().putInt("coins", 10).build());

        // a quit and an autosave at the same moment cannot overwrite each other
        world.players().update(player, tag -> tag.putInt("coins", tag.getInt("coins") + 5));

        // everything blocking has a twin that returns a future
        world.players().updateAsync(player, tag -> tag.putInt("coins", tag.getInt("coins") + 5)).join();

        // data of your own, by name, kept in <world>/data/<name>.pdat
        world.data().update("islands", tag -> tag.putInt("count", tag.getInt("count") + 1));
        List<String> names = world.data().keys(); // ["islands"]

        int coins = world.players().load(player).getInt("coins"); // 20
        // example:end players-and-data
        return coins;
    }

    /** Backup while running, then check the copy. Returns the files copied. */
    static int backup(World world, Path target) throws IOException {
        // example:begin backup
        // save first if the copy should hold the present state
        world.save().join();

        // the same layout as the world directory: regions, level, playerdata, data
        World.Backup backup = world.backup(target.resolve("monday")); // backup.files(), backup.bytes()
        world.backupAsync(target.resolve("tuesday")).join(); // or without blocking the thread

        // exact for a backup; a live world can report a chunk that was rewritten meanwhile
        Worlds.Check check = Worlds.verify(target.resolve("monday"));
        // check.clean(), check.chunks(), check.problems(): one line each, with file and chunk
        // example:end backup
        return check.clean() ? backup.files() : -1;
    }

    /** Look after a world that is not open. Returns the problems found. */
    static List<String> maintenance(Path directory) throws IOException {
        // example:begin maintenance
        // a world, dimension or region directory; every chunk is decoded and checksummed
        Worlds.Check check = Worlds.verify(directory);
        if (!check.clean()) {
            check.problems().forEach(System.out::println); // "dimensions/minecraft/overworld: r.0.0.pump: chunk 3, 4: ..."
        }

        // with the server stopped: give back the space of free sectors. A region with a damaged
        // chunk is left alone, unless dropDamaged is true: the damaged chunks are then discarded
        // and generated again
        Worlds.Compaction compaction = Worlds.compact(directory, false);
        // compaction.regionsRewritten(), compaction.bytesBefore(), compaction.bytesAfter()
        // example:end maintenance
        return check.problems();
    }

    /** A world written by another Minecraft version. */
    static World upgrade(Path directory, Path table) throws IOException {
        // example:begin upgrade
        // 1. on the OLD server version, before upgrading: write down what its ids mean
        Worlds.writeStateTable(table); // table.txt

        // 2. on the NEW version: chunks of that version are upgraded while they load, and stored
        //    upgraded when they are saved. A chunk of any other version is refused.
        WorldConfig config =
                WorldConfig.builder(directory, DimensionType.OVERWORLD)
                        // AIR: a block that no longer exists becomes air; FAIL: the chunk fails
                        .migrateFrom(table, WorldConfig.UnknownBlocks.FAIL)
                        .build();
        // example:end upgrade
        return Worlds.open(config);
    }

    /** Import a vanilla world and export it again. Returns what was converted. */
    static int convert(Path pumpRegions, Path anvilRegions, Path importedRegions) throws IOException {
        // example:begin convert
        // the region directories; the level.dat / level.pdat beside them is converted too
        Worlds.Conversion export =
                Worlds.pumpToAnvil(pumpRegions, anvilRegions, WorldConfig.UnknownBlocks.FAIL);

        Worlds.Conversion imported =
                Worlds.anvilToPump(anvilRegions, importedRegions, WorldConfig.UnknownBlocks.AIR);
        // imported.converted(), imported.failed(), imported.failures(), imported.levelConverted()
        // example:end convert
        return export.converted() + imported.converted();
    }
}
