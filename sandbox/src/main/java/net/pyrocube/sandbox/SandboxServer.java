package net.pyrocube.sandbox;

import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.GameMode;
import net.minestom.server.event.player.AsyncPlayerConfigurationEvent;
import net.minestom.server.event.player.PlayerSpawnEvent;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.block.Block;
import net.minestom.server.world.DimensionType;
import net.pyrocube.core.api.server.PyroServer;

/** A server for trying out systems and content by hand. Not a game: nothing here is for players. */
public final class SandboxServer extends PyroServer {
    private InstanceContainer world;

    private SandboxServer() {
        super("sandbox");
    }

    @Override
    protected void onInitialize() {
        // saved while the server runs, saved and closed when it stops
        world = openWorld(DimensionType.OVERWORLD).instance();
        world.setGenerator(unit -> unit.modifier().fillHeight(0, 40, Block.GRASS_BLOCK));
        var events = MinecraftServer.getGlobalEventHandler();
        events.addListener(
                AsyncPlayerConfigurationEvent.class,
                event -> {
                    event.setSpawningInstance(world);
                    event.getPlayer().setRespawnPoint(new Pos(0, 41, 0));
                });
        // creative, to fly and build while testing
        events.addListener(
                PlayerSpawnEvent.class, event -> event.getPlayer().setGameMode(GameMode.CREATIVE));
    }

    public static void main(String[] args) {
        new SandboxServer().start();
    }
}
