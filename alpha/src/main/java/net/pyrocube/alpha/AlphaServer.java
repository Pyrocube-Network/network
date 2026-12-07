package net.pyrocube.alpha;

import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.event.player.AsyncPlayerConfigurationEvent;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.block.Block;
import net.minestom.server.world.DimensionType;
import net.pyrocube.core.api.server.PyroServer;

/** The server of Project Alpha, a skyblock game. */
public final class AlphaServer extends PyroServer {
    private InstanceContainer world;

    private AlphaServer() {
        super("alpha");
    }

    @Override
    protected void onInitialize() {
        // saved while the server runs, saved and closed when it stops
        world = openWorld(DimensionType.OVERWORLD).instance();
        // placeholder generator for chunks the world does not have yet
        world.setGenerator(unit -> unit.modifier().fillHeight(0, 40, Block.GRASS_BLOCK));
        MinecraftServer.getGlobalEventHandler()
                .addListener(
                        AsyncPlayerConfigurationEvent.class,
                        event -> {
                            event.setSpawningInstance(world);
                            event.getPlayer().setRespawnPoint(new Pos(0, 41, 0));
                        });
    }

    public static void main(String[] args) {
        new AlphaServer().start();
    }
}
