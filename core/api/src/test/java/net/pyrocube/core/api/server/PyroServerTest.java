package net.pyrocube.core.api.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.ArrayList;
import java.util.List;
import net.minestom.server.MinecraftServer;
import net.minestom.server.world.DimensionType;
import net.pyrocube.core.api.log.Log;
import net.pyrocube.core.api.world.FakeWorldService;
import net.pyrocube.core.api.world.WorldConfig;
import org.junit.jupiter.api.Test;

class PyroServerTest {
    private static final class Recording extends PyroServer {
        final List<String> events = new ArrayList<>();

        Recording() {
            super("test");
        }

        @Override
        protected String env(String key, String fallback) {
            return key.equals("SERVER_PORT") ? "0" : fallback;
        }

        @Override
        protected void onInitialize() {
            events.add("configure alive=" + MinecraftServer.process().isAlive());
            openWorld(WorldConfig.of(java.nio.file.Path.of("first"), DimensionType.OVERWORLD));
            openWorld(WorldConfig.of(java.nio.file.Path.of("second"), DimensionType.THE_NETHER));
            openWorld(DimensionType.THE_END); // WORLD_DIR is not set: "world"
        }

        @Override
        protected void onStop() {
            events.add("stop");
            events.addAll(FakeWorldService.EVENTS); // what happened to the worlds until now
        }
    }

    @Test
    void configureRunsBeforeListeningAndStopIsIdempotent() {
        FakeWorldService.EVENTS.clear(); // other tests share the fake service
        final Recording server = new Recording();
        final ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        final ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) Log.of("test");
        logger.addAppender(logs);
        server.start();
        assertTrue(MinecraftServer.process().isAlive(), "start() must leave the server listening");
        server.host().execute("no-such-command");
        server.stop();
        server.stop();
        logger.detachAppender(logs);
        assertInOrder(
                logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList(),
                "Starting test on Java",
                "test listening on",
                "Console command: no-such-command",
                "Unknown command: no-such-command",
                "Stopping test",
                "test stopped after");
        assertEquals(
                List.of(
                        "configure alive=false",
                        "stop",
                        // the worlds were open while onStop ran, so it could still use them
                        "open first",
                        "open second",
                        "open world"),
                server.events);
        assertEquals(
                List.of(
                        "open first",
                        "open second",
                        "open world",
                        // closed after onStop, the last one opened first
                        "close world",
                        "close second",
                        "close first"),
                FakeWorldService.EVENTS);
    }

    /** Each prefix is found, in this order, among the messages. */
    private static void assertInOrder(List<String> messages, String... prefixes) {
        int from = 0;
        for (String prefix : prefixes) {
            int found = -1;
            for (int i = from; i < messages.size() && found < 0; i++) {
                if (messages.get(i).startsWith(prefix)) found = i;
            }
            assertTrue(found >= 0, "'" + prefix + "' not logged after message " + from + " in " + messages);
            from = found + 1;
        }
    }
}
