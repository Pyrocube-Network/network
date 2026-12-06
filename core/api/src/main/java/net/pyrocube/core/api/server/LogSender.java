package net.pyrocube.core.api.server;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.flattener.ComponentFlattener;
import net.minestom.server.command.ConsoleSender;
import org.slf4j.Logger;

/**
 * The console as a command sender. What a command tells it goes to the server's log, so it shows in
 * the console above the prompt and is kept in the log file. (Minestom's own console sender logs
 * under {@code net.minestom.server}, which the logging configuration silences.)
 */
final class LogSender extends ConsoleSender {
    private final Logger log;

    LogSender(Logger log) {
        this.log = log;
    }

    @Override
    public void sendMessage(String message) {
        message.lines().forEach(log::info);
    }

    @Override
    public void sendMessage(Component message) {
        final StringBuilder text = new StringBuilder();
        ComponentFlattener.basic().flatten(message, text::append);
        sendMessage(text.toString());
    }
}
