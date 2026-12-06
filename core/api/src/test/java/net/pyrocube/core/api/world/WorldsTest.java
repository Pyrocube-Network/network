package net.pyrocube.core.api.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import net.minestom.server.world.DimensionType;
import org.junit.jupiter.api.Test;

/** {@link Worlds} finds its service and passes everything to it. */
class WorldsTest {
    @Test
    void everythingGoesToTheServiceOnTheClasspath() throws Exception {
        Worlds.Check check = Worlds.verify(Path.of("somewhere"));
        assertFalse(check.clean());
        assertEquals("fake: somewhere", check.problems().get(0));

        assertTrue(Worlds.compact(Path.of("x"), false).clean());
        assertEquals(1, Worlds.compact(Path.of("x"), true).chunksDropped());
        assertTrue(
                Worlds.anvilToPump(Path.of("a"), Path.of("b"), WorldConfig.UnknownBlocks.AIR)
                        .levelConverted());
        assertFalse(Worlds.pumpToAnvil(Path.of("b"), Path.of("a"), WorldConfig.UnknownBlocks.AIR).clean());

        Worlds.writeStateTable(Path.of("states.txt"));
        assertTrue(FakeWorldService.EVENTS.contains("table states.txt"));

        try (World world = Worlds.open(WorldConfig.of(Path.of("opened"), DimensionType.OVERWORLD))) {
            assertEquals(Path.of("opened"), world.directory());
        }
        assertTrue(FakeWorldService.EVENTS.contains("close opened"));
    }
}
