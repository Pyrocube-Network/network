# Placeholders

**Status:** Draft, 2026-12-07. **Depends on:** [Registry](../registry/README.md) (the `placeholders`
registry, validation), [HUD §4.12](../hud/README.md#412-player-settings) (the compact numbers
setting). **Code:** `core:api`, package `net.pyrocube.core.api.placeholder` (not written yet).
**Used by:** [holograms](../holograms/README.md), [NPCs](../npcs/README.md) (names and dialogue
lines), [data-driven menus](../menus/README.md#48-data-driven-menus) (button names and lore), and
any text from content that shows a player's values.

## 1. Purpose

Text written in content files shows values of the player who reads it: "Welcome back, Steve", "Your
rank: #42", "Spiders: 7/10", "Coins: 1.2M". The text is written once by a designer, and the values
come from systems the text knows nothing about (skills, quests, the economy, a game's islands).

This design gives one way to write those values in any text, `{skill:pyrocube:mining}`, and one way
for systems to provide them. Text is checked when the server starts, values are typed and formatted
the same way everywhere, they can never inject formatting, and the places that show them learn when
a value changed, so they redraw only that.

## 2. Requirements

| # | Requirement |
|---|---|
| F1 | Any system or game provides placeholders for its own values; this system names none ([principle 14](../README.md#principles-every-design-follows)). |
| F2 | A placeholder written in content is checked at start: an unknown key, a wrong argument or a format that does not fit its value is a problem, and the server does not start. |
| F3 | A value is inserted as plain text: it can never add formatting, click events, or another placeholder, whatever a player put in it (a name, a guild name). |
| F4 | Resolving never waits for the database or the network: values come from memory. |
| F5 | The places that show text learn when a value changed for a player, and redraw only the text that uses it, at most once per tick. |
| F6 | Numbers, durations and dates look the same everywhere, and follow the player's settings (compact numbers). |
| F7 | One syntax for data files and code, and text from players (chat, signs, names) is never read as a template. |

## 3. Non-goals

| Not in this design | Who does it, or why not |
|---|---|
| Where the text is shown and when it is redrawn | Each consumer: [Holograms](../holograms/README.md), [HUD](../hud/README.md), [Menus](../menus/README.md), [NPCs](../npcs/README.md). This design tells them what changed. |
| Item lore that differs per player | Out of scope of items ([items Q3](../items/README.md#30-open-questions)): lore is the same for everyone. |
| Translating text | The client does, from translation keys ([registry §4.13](../registry/README.md#413-translations)); placeholders fill their arguments (§4.6). |
| A scripting language (conditions, arithmetic in text) | Conditional text uses quest conditions where the consumer allows it (§4.6); computing belongs in the provider. |

## 4. Design

### 4.1 Syntax

```
Welcome back, {name}!
Mining {skill:pyrocube:mining|roman}, rank #{leaderboard_rank:pyrocube:mining}
Coins: {money|compact}      Guild: {guild|or:No guild}
{entry.rank}. {entry.name}  {entry.value}
Price: {{not a placeholder}}
```

| Part | Meaning |
|---|---|
| `{key}` | A placeholder about the **subject**: the player reading the text, unless the place says otherwise. |
| `{key:argument}` | With an argument, read by the placeholder's own codec: `pyrocube:mining` for `skill`. Everything after the first `:` up to `\|` or `}` is the argument, so ids with their own `:` need no quoting. |
| `{key\|format}` | A format (§4.4), several in a chain: `{money\|compact\|or:0}`. |
| `{context.key}` | A value given by the place that shows the text (§4.5): `{entry.name}` in a list slot, `{killer.name}` in a death message. |
| `{{` and `}}` | A literal `{` and `}`. |

* **Keys are short.** A placeholder is an entry of the `placeholders` registry with an id like any
  other (`pyrocube:skill`), and text writes its path: `{skill}`. Paths are unique within a game like
  every id ([registry §4.4](../registry/README.md#44-ids)), and contain no `:`.
* Placeholders go **inside the text of a text component**: the `text` of a JSON text in a data file,
  each `text` of its children, and the arguments (`with`) of a translatable component. The style of
  the component they are in is the style of the value.

### 4.2 Templates

Text is parsed **once**, when it is loaded:

```java
/** Text with placeholders, parsed and checked. Immutable; shared by every viewer. */
public final class Template {
    public static Template parse(Component text, Problems problems);   // at load: content files
    public static Template parse(String text);                         // in code: throws on errors

    /** The text for one subject, with the place's context values. */
    public Component resolve(Player subject, PlaceholderContext context);

    /** The placeholders it uses: what its consumer must watch (§4.7). */
    public Set<Placeholder<?, ?>> uses();

    /** Whether it has no placeholder at all: shown the same to everyone. */
    public boolean constant();
}
```

* **Checked at start** (F2) by the registry's validation ([registry §4.6](../registry/README.md#46-validation)):
  the key exists, the argument decodes with the placeholder's codec (`{skill:pyrocube:minign}` is an
  unknown skill), each format fits the value's type (`{name|roman}` is a problem), and each context
  name is one the place gives (§4.5). A problem names the file, the path in it and the text.
* **`constant()`** lets a consumer skip per-player work entirely: a hologram line without
  placeholders is shared ([holograms §4.5](../holograms/README.md#45-per-player-content)).
* Templates are the only way text gets placeholders: a string from a player is never parsed (F7). A
  player who types `{money}` in chat, on a sign or as a guild name shows those characters, as they are.

### 4.3 Placeholders and values

```java
/** A value a template can show, about a subject. A: its argument (Unit when it takes none). */
public interface Placeholder<A, V extends Value> extends Keyed {
    Codec<A> argument();
    Class<V> type();                                   // checked against formats at start
    V resolve(Player subject, A argument);
    Signals signals();                                 // when it changes (§4.7)
    @Nullable String privacy();                        // API category it needs when about others (§4.5)
}

/** What placeholders return: typed, so formatting is done once, here (§4.4). */
public sealed interface Value {
    record Text(String text) implements Value {}
    record Number(double number) implements Value {}
    record Duration(java.time.Duration duration) implements Value {}
    record Time(Instant instant) implements Value {}
    record Flag(boolean flag) implements Value {}
    record Styled(Component component) implements Value {}  // content-defined style only (§4.9)
    record Empty() implements Value {}                 // no value: "or" decides what is shown
}
```

Most placeholders are one line:

```java
// in the skills system, onInitialize
Placeholders.register(Placeholder.of(Key.key("pyrocube:skill"), Skills.REGISTRY.codec(), Value.Number.class,
        (player, skill) -> new Value.Number(Skills.level(player, skill)))
    .changesOn(SkillLevelUpEvent.class, SkillLevelUpEvent::getPlayer)
    .privacy("skills"));
```

* **Providers return values, not text.** A number is a number: whether it shows as `12,000`, `12K` or
  `XII` is the format's choice (§4.4), so a skill level looks the same in a hologram, a dialogue and
  a menu.
* **Text values are plain** (F3): inserted as a text node with the surrounding style; the characters
  `§`, `<`, `{` and JSON mean nothing in them. Text values are cut at 256 characters.
* **From memory only** (F4): a provider reads the player's loaded data (sections, the session). A value
  kept elsewhere (a leaderboard rank, in the `leaderboards` collection) is cached by its provider,
  refreshed in the background, and returned from the cache: `Empty` until the first load.
* **A provider that throws** is a bug: the value shows `?`, and the error is logged once a minute per
  placeholder, never breaking the rest of the text.

### 4.4 Formats

| Format | On | Result |
|---|---|---|
| (none) | number | grouped, `12,000`; compact (`12K`, `1.2M`) when the subject's compact numbers setting is on ([HUD §4.12](../hud/README.md#412-player-settings)) |
| `number` | number | always grouped, never compact |
| `compact` | number | always compact |
| `decimals:2` | number | two decimals, `3.14` |
| `percent` | number | `0.42` as `42%` |
| `roman` | number | `XII`, for levels and tiers; 1 to 3999, plain number beyond |
| `ordinal` | number | `1st`, `2nd` |
| (none) | duration | `1h 02m`, `45s` |
| `clock` | duration | `01:02:00` |
| (none) | time | relative, `3 minutes ago`, `in 2 days` |
| `date` | time | `2026-12-07` (UTC) |
| `yes_no` | flag | `yes` or `no` |
| `upper`, `lower` | text | case |
| `or:<text>` | any | shown when the value is `Empty` |

* Numbers are formatted the same way whatever the server's locale, as item lore is
  ([items §12](../items/README.md#12-lore)).
* Formats are a fixed list in this system, not a registry: a provider that needs another presentation
  returns a `Text`.

### 4.5 Subjects and context

* **The subject** is the player the text is about, which is the viewer unless the place says
  otherwise. A hologram over another player, a death message, a guild's board can be about someone
  else.
* **Context values** are given by the place that shows the text, by name: a hologram list slot gives
  `entry` ([holograms §4.6](../holograms/README.md#46-lists-and-pages)), a dialogue gives `npc`, a death message
  gives `killer` and `victim`. A context value is either **fields** (`{entry.name}` reads the field)
  or **a player** (`{killer.skill:pyrocube:mining}` resolves the placeholder with that player as
  subject).
* Each place declares the context names it gives, so `{entry.name}` outside a list is a problem at
  start (F2).
* **Privacy:** a placeholder resolved about someone other than the viewer must have a `privacy`
  category, and the subject must allow that category ([web API §7](../web-api/README.md#7-privacy)); otherwise
  it shows as `Empty` ("hidden"). A placeholder without a category is never shown about others. A
  player's skills on a leaderboard follow the same rule as the leaderboard itself
  ([skills §4.7](../skills/README.md#47-leaderboards)).

### 4.6 Translations and conditions

* **Translatable text** gets placeholders in its arguments:
  `{"translate": "hologram.alpha.rank", "with": [{"text": "{leaderboard_rank:pyrocube:mining}"}]}`.
  The server resolves the argument, the client translates the sentence around it in the player's
  language ([registry §4.13](../registry/README.md#413-translations)).
* **Conditional text** is the consumer's: where a place accepts `"if": [...]` on a line (dialogue
  lines, hologram elements, menu buttons), it picks the text, then resolves it. There is no
  condition syntax inside text.

### 4.7 Knowing when values change

A consumer must redraw text when one of its values changes (F5), without resolving everything every
few seconds:

* **Signals.** A placeholder says when it changes:
  * `changesOn(EventClass, event -> player)`: on a Minestom event of its system (a level up, a purse
    change), for the player the function returns. The placeholder system listens to the event once;
    the provider writes nothing else.
  * `every(Duration)`: a value that changes on its own (`{time}`, a countdown), polled.
  * `never()`: fixed for the session (`{name}`).
  * `Placeholders.changed(player, placeholder)`: called by code that knows better.
* **Watching.** A consumer registers what it shows: `Placeholders.watch(player, template, onChange)`.
  When a signal fires for a player, every watch of that player whose template uses the placeholder is
  marked; marked watches run `onChange` **once, at the end of the tick**, however many values changed
  in it. A watch is closed when the text stops being shown (the player leaves a hologram's range, a
  menu closes).
* **Polled values** run on their interval only while a watch uses them: a `{time}` nobody sees costs
  nothing.
* Consumers keep comparing what they send with what the player has
  ([HUD §4.3](../hud/README.md#43-sidebar), [holograms §4.5](../holograms/README.md#45-per-player-content)), so a value
  that changed back to what was shown sends nothing.

### 4.8 The first placeholders

Registered by the systems that own the values, each in its own design; the list is an example, not
fixed:

| Placeholder | Value | Provided by |
|---|---|---|
| `{name}`, `{rank}` | the player's name, their rank's display name (with its colour, §4.9) | storage, [permissions](../permissions/README.md) |
| `{money}`, `{money:<currency>}`, `{bank:<currency>}` | the game's main currency held, any currency held, a bank balance | [economy](../economy/README.md#421-costs-and-payments) |
| `{skill:<skill>}`, `{skill_xp:<skill>}` | a skill level, the XP into the level | [skills](../skills/README.md) |
| `{leaderboard_rank:<board>}` | the player's rank on a leaderboard, `Empty` when unranked | [skills §4.7](../skills/README.md#47-leaderboards) |
| `{quest:<quest>:<objective>}` | an objective's progress (`7/10`) | [quests](../quests/README.md) |
| `{reputation:<faction>}` | a reputation tier name | [NPCs §4.8](../npcs/README.md#48-reputation) |
| `{stat:<stat>}` | the player's current value of a stat | [stats](../stats/README.md) |
| `{online}`, `{time}` | players online on the instance, the time (UTC) | servers, this system |

A game adds its own in its module (`{island_level}` in alpha), registered in `onInitialize` like any
content.

### 4.9 Styled values

A few values carry their own style, decided by content, never by players: a rank's prefix in its
colour, a rarity's name in the rarity's colour.

* A placeholder can return `Value.Styled(Component)` only if it is registered as `styled()`, and only
  for values built from content definitions (ranks, rarities), never from anything a player wrote.
* Reviews of providers check this rule; the type keeps it visible: a `Styled` value from a placeholder
  not registered as styled is shown as plain text and logged (F3).

### 4.10 Threads

* Templates resolve on the subject's tick thread, where the player's data and session live; providers
  read memory only (F4).
* Signals arrive on the thread of the event; watches are marked there and run at the end of that
  tick, on the same thread.
* Registration is in `onInitialize`; the registry freezes with the others.

## 5. Where the code lives

| What | Module | Package |
|---|---|---|
| `Placeholders`, `Placeholder`, `Value`, `Template`, formats, watches | `core:api` | `net.pyrocube.core.api.placeholder` |
| The placeholders of a system | that system | its own package |
| A game's own placeholders | the game's module | its own packages |

## 6. Alternatives considered

| Alternative | Why not |
|---|---|
| **String replacement on the final text** (PlaceholderAPI's `%player_name%`) | Nothing is checked before a player sees it, a value can inject formatting, and the text is searched again on every draw. Templates are parsed and checked once (F2, F3). |
| **MiniMessage tags** (`<placeholder:skill:mining>`) | A new dependency, while content text is JSON text ([items Q2](../items/README.md#30-open-questions)). The `{...}` syntax works inside JSON text. |
| **Placeholders return text or components** | Each provider would format numbers its own way, and components could inject styling from player data. Typed values with formats in one place give F3 and F6. |
| **Consumers poll every few seconds** | Simple, but work and packets for every viewer, mostly for nothing, and values that look stale for seconds. Signals redraw at once and only what changed (F5). |
| **A placeholder set per consumer** (holograms, menus and NPCs each their own) | The same value would be written three times, formatted three ways. |

## 7. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | Are styled values (§4.9) needed beyond ranks and rarities? | no other in this version |
| Q2 | Should chat formats ([social](../social/README.md)) and the tab list header and footer ([HUD §4.4](../hud/README.md#44-tab-list)) be templates? | yes, when they are written; the message a player types never is |
| Q3 | Are placeholders listed for content tools (the web API, an editor's completion)? | not published; the registry can publish them later |

## 8. Testing plan

* **Parsing:** keys, arguments with `:`, chains of formats, context values, `{{` and `}}`; a text
  without placeholders is `constant()`.
* **Validation:** an unknown key, a bad argument, a format of the wrong type, and a context name the
  place does not give each stop the start, with the file, the path and the text.
* **Plain values:** a text value containing `§c`, `<red>`, `{money}`, JSON and 10,000 characters is
  shown as at most 256 plain characters, in the surrounding style.
* **Formats:** each row of §4.4, on its edge values (0, negative, 3999 and 4000 in `roman`); the default
  number format follows the compact numbers setting.
* **Signals:** an event changes one value: only the watches using it run, once at the end of the tick,
  even with ten changes in that tick; a polled placeholder with no watch does not run.
* **Privacy:** a placeholder about another player shows `Empty` when the subject hides its category, and
  without a category is never shown about others.
* **Errors:** a provider that throws shows `?`, logs once a minute, and the rest of the text is drawn.
* **Players' text:** a chat message, a sign and a guild name containing `{name}` are shown literally.
