# Commands

**Status:** Draft, 2026-12-07. **Depends on:** [Registry](../registry/README.md) (the `commands`
registry), [Permissions](../permissions/README.md) (nodes,
[§4.5](../permissions/README.md#45-commands)), [Menus §4.5](../menus/README.md#45-dialogs)
(confirmations), [Placeholders](../placeholders/README.md) (messages),
[Messaging](../messaging/README.md) (presence, for players on other servers),
[Storage](../storage/README.md) (players who are offline). **Code:** `core:api`, package
`net.pyrocube.core.api.command` (not written yet). **Used by:** every system that has commands.

## 1. Purpose

Every system adds commands: players' (`/party invite`, `/visit`, `/trade`), staff's (`/rank grant`,
`/punish`, `/region`), the console's (`stop`, `save-all`), development's (`/npc`, `/hologram`,
`/content reload`). Minestom gives a tree of commands with arguments and suggestions, but nothing
says who a command is for: every command is offered to every sender unless it adds its own
conditions, and an executor written for a player fails when the console runs it.

This design gives one framework for commands. Its rule: **a command declares an executor for each
kind of sender it serves, and a command, a subcommand or a syntax exists for a sender only if it has
an executor for that sender's kind.** A command with only a player executor is invisible to the
console, one with only a console executor is invisible to players, and one with both is available to
both. On top of it: permissions, typed arguments, help and usage built from the tree, and the checks
that keep commands from being abused.

## 2. Requirements

| # | Requirement |
|---|---|
| Y1 | A command, a subcommand and a syntax are available to players only if they have a player executor, and to the console only if they have a console executor. What is not available to a sender is not run, not completed, not listed in help and not sent to their client. |
| Y2 | Players also need the permission node of every part they use; what they may not use is as invisible as what does not exist ([permissions P5](../permissions/README.md)). |
| Y3 | An executor gets its sender with its real type (a `Player`, the `Console`), never a cast that can fail. |
| Y4 | Arguments are typed and checked before the executor runs: players by name, entries of the game's registries, durations, amounts. A wrong argument says which one and why. |
| Y5 | Executors never block a tick thread: arguments that need the database or another server are resolved first, asynchronously. |
| Y6 | Usage, errors and help come from the tree, never written by hand, and are translatable. |
| Y7 | Commands cannot be abused: a rate limit, cooldowns, confirmation of dangerous commands, an audit of staff commands. |
| Y8 | Every command is checked at start: names and aliases unique in the game, every part leads to an executor. |

## 3. Non-goals

| Not in this design | Who does it, or why not |
|---|---|
| Proxy commands (`/server`, `/send`, staff chat across servers) | The proxy plugin, with Velocity's command api and the same permissions ([permissions §4.6](../permissions/README.md#46-the-proxy)). Same rules, other code. |
| Remote consoles (RCON, a web admin panel) | Later, as a new kind of sender (§4.2): nothing becomes available to it until a command gives it an executor. |
| Command blocks, functions, `/execute` | Not planned. |
| Aliases and macros made by players | Not planned. |

## 4. Design

### 4.1 A command

A command is a tree: the command, **subcommands** (words, at any depth), and **syntaxes** (a list of
arguments) at each of them. Each syntax has its **executors**, at most one per kind of sender:

```java
public static final Command REGION = Command.builder("region")
        .description("command.pyrocube.region")             // a translation key, for help
        .sub("create", sub -> sub
                .syntax(s -> s.args(NAME).player(Regions::createFromSelection)))
        .sub("list", sub -> sub
                .syntax(s -> s.any(Regions::list)))
        .sub("delete", sub -> sub
                .syntax(s -> s.args(REGION_ID).any(Regions::delete).confirm()))
        .build();
```

* `create` needs the player's selection, so it has only a player executor; `list` and `delete` work
  the same for everyone, so they have one executor for both kinds (`any`).
* Permission nodes follow the tree: `pyrocube.command.region`, `pyrocube.command.region.create`, ...
  A part can name its own (`.permission("pyrocube.command.region.admin")`), and a few commands every
  player has from their first second take `.everyone()` (`/help`).

A path can have **different syntaxes for different senders**:

```java
public static final Command GIVE = Command.builder("give")
        .syntax(s -> s.args(ITEM, AMOUNT.optional(1))                // to yourself
                .player((player, args) -> Items.give(player, args.get(ITEM), args.get(AMOUNT))))
        .syntax(s -> s.args(TARGET, ITEM, AMOUNT.optional(1))        // to someone
                .any((sender, args) -> Items.give(args.get(TARGET), args.get(ITEM), args.get(AMOUNT))))
        .build();
```

The console has nobody to give to by default, so it never sees `give <item>`: `give diamond` from the
console is a usage error that shows `give <player> <item> [amount]`.

### 4.2 Senders and executors

```java
/** Who runs a command. */
public sealed interface Sender permits PlayerSender, ConsoleSender {
    void reply(Component message);
}

@FunctionalInterface public interface PlayerExecutor  { void run(Player player, Args args); }
@FunctionalInterface public interface ConsoleExecutor { void run(Console console, Args args); }
@FunctionalInterface public interface AnyExecutor     { void run(Sender sender, Args args); }
```

* `.player(...)`, `.console(...)` and `.any(...)` set the executors of a syntax. `any` is a player and
  a console executor with the same code. A syntax with two executors for one kind (`any` and
  `player`) is a validation problem.
* An executor gets its sender typed (Y3): a player executor has the `Player`, with no check or cast
  to write and none that can fail.
* **The kinds are players and the console.** The console is the server's own terminal, and holds every
  permission: whoever runs the process already controls the server.
* **Default deny for new kinds.** A later kind (a remote console) is a new executor type; no existing
  command becomes available to it until someone writes that executor.

### 4.3 Availability: the tree each sender sees

For a kind of sender (Y1):

* a **syntax** is available if it has an executor for that kind;
* a **subcommand** or a **command** is available if one of its syntaxes or subcommands is;
* for a **player**, each part is available only if they also hold its node (Y2).

What is not available to a sender **does not exist for them**: it is not parsed, not completed, not
listed by help, and for players not in the command tree their client receives. The `region` command
of §4.1:

| | player with `pyrocube.command.region.*` | player without it | console |
|---|---|---|---|
| `region create <name>` | yes | no | no: no console executor |
| `region list` | yes | no | yes |
| `region delete <id>` | yes | no | yes |
| `region` in help and completion | yes | no | yes, with `list` and `delete` |

* **Built on Minestom's own conditions.** Each command and subcommand gets a condition, and each
  syntax is a conditional syntax, computed from its executors and node. Minestom already builds the
  tree each player's client receives from those conditions, so tab completion never offers what a
  player cannot run.
* **The tree is sent again** when a player's permissions change
  ([permissions §4.5](../permissions/README.md#45-commands)): Minestom's `refreshCommands`.
* **Typing something unavailable:**
  * a player gets the answer of an unknown command, `Unknown command. Type /help.`, word for word:
    console commands and staff commands are never revealed by a different message;
  * the console, which is trusted, gets the reason: `region create is only for players`.

### 4.4 Arguments

Minestom's argument types (words, numbers, positions, enums), and these on top:

| Argument | Resolves to | Suggests |
|---|---|---|
| `Arguments.onlinePlayer(name)` | a player on this server | the names of players here the sender can see (not vanished ones, for those who cannot see them) |
| `Arguments.networkPlayer(name)` | a player online anywhere on the network, by presence ([messaging §4.5](../messaging/README.md#45-presence)) | names of players online on the network |
| `Arguments.anyPlayer(name)` | the account of anyone who ever joined, online or not, from storage | names online, then the sender's friends and recent players |
| `Arguments.entry(name, registry)` | an entry of a registry of this game; `#tags` too with `.tags()` | the ids that match what is typed |
| `Arguments.duration(name)` | `30m`, `1d12h`; `permanent` with `.permanent()` | the common ones |
| `Arguments.amount(name)` | `1500`, `1.5k`, `2M`; `all` with `.all()` | |
| `Arguments.text(name)` | the rest of the line | |

* `.optional(default)` makes an argument optional, only at the end of a syntax.
* **Errors name the argument:** `Unknown item: pyrocube:flame_swrod (did you mean
  pyrocube:flame_sword?)`, with the closest id when one is near.
* **Ids are per game** ([registry §4.4](../registry/README.md#44-ids)): `entry` reads and suggests the
  registry of the server's own game.
* **Arguments that need a lookup resolve before the executor** (Y5): `networkPlayer` asks presence and
  `anyPlayer` asks storage, off the tick thread. When every argument is ready, the executor runs on the
  sender's thread. A lookup that takes more than a second tells the player `Looking up Steve...`; a
  failure answers with the error and runs nothing; a player who left meanwhile is forgotten.

### 4.5 Running a command

For every line a sender runs, on their thread:

```
1. rate limit       players: 10 lines in 5 seconds, then ignored for 5 seconds ("Slow down")
2. parse            against the sender's available tree (§4.3); unknown or usage error
3. cooldown         of the part, per player, if it has one ("You can use this again in 3s")
4. arguments        resolved, asynchronously when they need it (§4.4)
5. confirmation     if the syntax has .confirm() (below)
6. CommandEvent     cancellable: a mute blocks /msg, a region can forbid /trade
7. executor         the one for the sender's kind
8. log and audit    the line in the log; staff commands also in staff_actions (below)
```

* **Confirmation** for what cannot be undone (`region delete`, `rank revoke`): a player gets a dialog
  screen with the command in words, Confirm and Cancel ([menus §4.5](../menus/README.md#45-dialogs)); the
  console is asked to type `confirm` within 30 seconds. Arguments are resolved before, so the
  question names what will happen ("Delete region spawn?").
* **Audit:** parts marked `.audited()` (every staff command) write the sender, the line and the
  target to `staff_actions` ([moderation §4.8](../moderation/README.md#48-audit)), the moderation log that is
  never deleted.
* **Logs:** every line run is logged with its sender, except the arguments of parts marked
  `.sensitive()` (`/msg`, whose text belongs to the chat log with its own retention,
  [social](../social/README.md)).
* **An executor that throws** is a bug: the error is logged with the line, the sender and a short
  reference, and the sender gets `Something went wrong (ref 4f2a)`, so a report can be matched to the
  log.

### 4.6 Messages

* Replies go through the sender: `sender.reply(...)`, and the shared forms `Feedback.success`,
  `Feedback.error`, `Feedback.info` with a translation key and [placeholders](../placeholders/README.md), so
  every command answers in the same style and the player's language.
* **Usage is built from the tree** (Y6): `Usage: /region delete <id>`, with the argument names
  translated, listing only the syntaxes the sender has.
* **The console has no client** to translate keys: its replies are drawn with the English texts the
  server already has ([registry §4.13](../registry/README.md#413-translations)), as plain text.

### 4.7 Help

* `/help` lists the commands available to the sender (§4.3) with their descriptions, in pages for
  players; `/help <command>` shows its available syntaxes. For a player, each line suggests the
  command when clicked.
* The console's `help` is the same command with a console executor: it lists what the console has.
* `help` is registered by this system on every server, `.everyone()`.

### 4.8 Registering and checking

* Commands are entries of the `commands` registry, per game like every id
  ([registry §4.4](../registry/README.md#44-ids)), registered by their systems in `onInitialize`; the registry
  registers them with Minestom's command manager. Shared commands (`/help`, `/msg`, `/party`) are
  registered by their systems on every server that runs them.
* **Development commands** (`/npc`, `/hologram`, `/content reload`) are marked `.development()` and
  registered only when `PYRO_DEV=true`: on production servers they are not hidden, they do not exist.
* **Validation at start** (Y8, [registry §4.6](../registry/README.md#46-validation)):
  * names and aliases are unique among the game's commands;
  * every command and subcommand leads to at least one executor: a part available to nobody is a bug;
  * at most one executor per kind on a syntax;
  * optional arguments only at the end;
  * two syntaxes of one part that a sender of one kind could not tell apart (the same argument types
    in the same order) are a problem.

### 4.9 Commands as data

Commands that only do one thing for a player (open a menu, send a link, warp) need no Java:

```json
// content/commands.json
[ { "name": "warps", "aliases": ["wp"], "description": {"translate": "command.alpha.warps", "fallback": "Opens the warps"},
    "action": { "type": "pyrocube:open_menu", "menu": "pyrocube:warps" } },
  { "name": "discord",
    "action": { "type": "pyrocube:message", "text": {"text": "Join us: discord.gg/...", "color": "aqua"} } } ]
```

* Actions are the shared action types of menus and holograms
  ([menus §4.8](../menus/README.md#48-data-driven-menus)). An action acts on a player, so **a data command has a
  player executor only**, and never exists for the console (Y1).
* The node is `pyrocube.command.<name>`, or the file's `permission`.

### 4.10 Threads

* A player executor runs on the player's tick thread, like every event of the player.
* A console executor runs on the console's thread, which is not a tick thread: code that changes an
  instance goes through the instance's scheduler, like everything that comes from outside the tick.
* `any` executors follow the sender's kind, so they assume neither.
* Lookups of arguments (§4.4) run on virtual threads.

## 5. Where the code lives

| What | Module | Package |
|---|---|---|
| `Command`, builders, `Sender`, executors, `Arguments`, `Feedback`, help, data commands | `core:api` | `net.pyrocube.core.api.command` |
| The commands of a system | that system | its own package |
| A game's own commands | the game's module | Java, and `content/commands.json` |

## 6. Alternatives considered

| Alternative | Why not |
|---|---|
| **Minestom commands with `sender instanceof Player` conditions** (the usual way) | Every command must remember it, a syntax for one kind only needs its own condition, and executors still cast. With an executor per kind, availability follows from what exists (Y1, Y3). |
| **One executor that checks the sender's kind inside** | The command is offered to everyone and fails when run ("only players can do this"), so completion and help promise what does not work. |
| **"You do not have permission" messages** | They reveal staff and console commands. An unknown command and an unavailable one answer the same (§4.3). |
| **Annotated methods** (`@Command("region create")`, as ACF or cloud do) | Reflection, names in strings checked late, and a new dependency. The builder is plain code, checked at start (Y8). |
| **Brigadier directly** | Minestom has its own tree and already builds each player's command packet from conditions. |

## 7. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | A remote console (web panel, RCON) as a kind of sender? | not in this version; it would start with no command available (§4.2) |
| Q2 | Are the rate limit's numbers right, and are staff exempt? | 10 lines in 5 seconds, staff not exempt |
| Q3 | Does core provide a staff set like vanilla's (`/tp`, `/gamemode`, `/heal`)? | only `help`; systems add their own commands |

## 8. Testing plan

* **Availability by kind** (Y1): a command with only a player executor is not in the console's help,
  completion or parsing (`... is only for players`); one with only a console executor is not in a
  player's command packet, completion or help, and a player typing it gets exactly the answer of a
  command that does not exist.
* **Per syntax:** `give` from the console accepts only `give <player> <item>`; from a player both.
* **Permissions:** a player without a node sees neither the part nor its children; after a grant the
  tree is sent again and they appear; after a revoke they disappear.
* **Typed senders:** a player executor receives the `Player`, a console executor the `Console`, an
  `any` executor either, and nothing is ever cast.
* **Arguments:** each type, its errors and its closest-id hint; a lookup of an offline player runs off
  the tick thread and the executor runs on it; a player who leaves during a lookup runs nothing.
* **Running:** the rate limit, cooldowns, a confirmed and a cancelled confirmation (dialog and console),
  a cancelled `CommandEvent` runs nothing; an executor that throws gives a reference found in the log.
* **Logs:** a `.sensitive()` part logs no arguments; an `.audited()` part writes `staff_actions`.
* **Validation:** a duplicate name or alias, a part with no executor, two executors of one kind on a
  syntax, an optional argument before a required one, and two syntaxes that cannot be told apart each
  stop the start.
* **Development commands** do not exist when `PYRO_DEV` is not set.
* **Data commands** open their menu for a player and do not exist for the console.
