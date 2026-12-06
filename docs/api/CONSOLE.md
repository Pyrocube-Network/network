# The server console

Every `PyroServer` has a console: commands typed in the terminal the server runs in. On a real terminal it is
interactive (line editing, history, **Tab completion** of commands and their arguments); anywhere else it
reads plain lines. A server imports nothing for it: `PyroServer` starts the console, `core:api` has the
contract and `core:internal` the JLine implementation that is found at runtime.

```
lobby> he<Tab>              →  help
lobby> help k<Tab>          →  help kick
lobby> s<Tab>               →  lists save-all, say, status, stop, each with its description
lobby> kick St<Tab>         →  kick Steve        (the names of the players online)
```

Log lines that arrive while you type are printed above the prompt, so the line you are typing is never cut.

## Keys

| Key | |
|---|---|
| Tab | complete; again to move through the choices |
| Up / Down, Ctrl+R | history of this run (not kept between runs), search |
| Ctrl+C | stops the server, saving its worlds (same as `stop`) |
| Ctrl+D | closes the console; the server keeps running (stop it with Ctrl+C or SIGTERM from another terminal) |
| Ctrl+U, Ctrl+A, Ctrl+E, Ctrl+W … | the usual line editing keys |

## Commands every server has

| Command | |
|---|---|
| `help [command]` (`?`) | the commands with their descriptions, or the syntaxes of one |
| `stop` | saves the worlds and stops the server |
| `list` | the players online |
| `status` | uptime, players, worlds, memory, Java version |
| `save-all` | saves every world now and tells how long it took |
| `say <message...>` | sends a message to every player |
| `kick <player> [reason...]` | disconnects a player |

What a command answers is logged by the server (`lobby - 2 player(s) online: Alex, Steve`), so it shows in the
console and in `logs/latest.log`. Each line you run is logged too (`Console command: status`), and an unknown
command or a wrong syntax is a warning.

## Adding a command

Commands are Minestom commands, so arguments, syntaxes and suggestions are Minestom's. Use `ConsoleCommand` for
one that only the console may run: players cannot run it and do not see it in their chat completion.

```java
ConsoleCommand whois = new ConsoleCommand("whois", "Shows who a player is");
Argument<String> player = ArgumentType.Word("player")
        .setSuggestionCallback((sender, context, suggestion) ->
                MinecraftServer.getConnectionManager().getOnlinePlayers()
                        .forEach(p -> suggestion.addEntry(new SuggestionEntry(p.getUsername()))));
whois.addSyntax((sender, context) -> sender.sendMessage("..."), player);
MinecraftServer.getCommandManager().register(whois);
```

* The first word completes to the name of every command the console may run (aliases too), with the
  description of a `ConsoleCommand` beside it. A plain Minestom `Command` works from the console as well and
  is completed, but has no description.
* The words after it complete with what the argument's `SuggestionCallback` offers, the same engine players'
  Tab uses. An argument without one (free text, numbers) has nothing to offer.
* `sender.sendMessage(...)` goes to the server's log, not to a player.

## When there is no terminal

When the input of the process is not a terminal (Gradle's `runServer`, a service manager, a pipe, `docker run`
without `-t`) or `TERM=dumb`, the console reads lines from standard input and runs each one as a command: no
editing, no completion, the same commands. The end of the input does **not** stop the server. This is what
`runNetworkDev` uses: what you type goes to every server.

For Tab completion run the jar in a terminal:

```
java --enable-native-access=ALL-UNNAMED -jar build/network-jars/lobby-0.0.0-dev.jar
```

If the terminal library cannot start for any reason (a warning with the cause is logged), the server falls back
to plain lines.

## How it is built

| | |
|---|---|
| `core:api` `console.ConsoleHost` | what a console needs from its server: `execute(line)`, `complete(line)`, `stop()` |
| `core:api` `console.ConsoleService` | what `core:internal` provides, found with a `ServiceLoader` |
| `core:api` `console.Consoles.open` | the interactive console if there is a terminal and a service, else the plain one |
| `core:api` `server.ServerCommands` | the built-in commands and the completion, from Minestom's `CommandManager` |
| `core:internal` `console.JLineConsole` | the prompt (JLine 4), the completer, and the redirection of standard output above the prompt |

Standard output is replaced by a stream that prints above the prompt while the console is open, and given back
when it closes (the first thing `stop()` does), so the shutdown log is plain text again.
