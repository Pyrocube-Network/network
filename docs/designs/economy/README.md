# Economy

**Status:** Draft, 2026-12-07. **Depends on:** [Storage](../storage/README.md) (sessions, shared
data, transactions), [Registry](../registry/README.md) (currencies),
[Custom items](../items/README.md) (coin items, sacks), [Menus](../menus/README.md),
[Messaging](../messaging/README.md), [Servers](../servers/README.md) (jobs). **Used by:**
[quests](../quests/README.md) (money rewards), [mobs](../mobs/README.md) (money drops),
[NPCs](../npcs/README.md) (shops), [regions](../regions/README.md) (death rules),
[moderation](../moderation/README.md) (ledger, duplicates), [web API](../web-api/README.md)
(markets). **Code:** api in `core:api`, package `net.pyrocube.core.api.economy`; collections and
transactions in `core:internal` (not written yet). Each game declares its currencies and the parts
it opens (§4.19).

## 1. Purpose

Any game of the network can have money, and each wants different money. One game keeps a balance per
save and lets players sell to each other on a market; another has coins that players carry, loot from
monsters, lose when they die and keep safe in a bank; the lobby may want network-wide tokens for
cosmetics; any of them may sell a currency for real money. Written once per game, the hard parts (no
duplication, no loss, delivery to players who are elsewhere, an audit trail) would be written several
times, and wrong at least once.

The economy is therefore **one engine that names no game, no currency and no profile mode**. It
defines what a currency is (virtual or physical, and where it is kept), how every exchange stays atomic
across crashes and servers, the mailbox that delivers to players who are elsewhere, the parts a game
can open (trades, NPC shops, a bank, an auction house, an order-book market, daily rewards), and the
ledger that makes everything traceable. Each game declares its currencies and opens the parts it uses;
each profile mode declares what it forbids.

Its two enemies are **duplication** (value created by a bug or a crash) and **loss** (a player's sale
that never pays).

## 2. Requirements

| # | Requirement |
|---|---|
| E1 | No exchange can duplicate or lose value, whatever crashes when. |
| E2 | The one-writer rule of storage holds: no server writes the session data of a player it does not hold. |
| E3 | Players are paid even when they are offline or on another server. |
| E4 | Every movement of money between players **through the economy** (trades, markets, bank, mail) and every movement of a unique item is recorded, with who, when, why and where. |
| E5 | Duplicated items are found. |
| E6 | Amounts are exact: no floating point. |
| E7 | The economy's health is measurable per currency: total supply, sinks, faucets. |
| E8 | **No game in the engine.** No economy code names a game, a currency or a profile mode. A game declares its currencies and opens the parts it uses; a profile mode declares what it forbids. The lobby and every game use the same code. |
| E9 | **Several currencies per game, virtual or physical.** A virtual currency is a balance. A physical currency is coin items that are carried, dropped, looted, stored and traded like any item. Every price, reward and market names its currency. |
| E10 | **Physical money is exact too.** A payment in coins gives exact change and never creates or destroys value: what the player holds afterwards is what they held before, minus the price. |

## 3. Non-goals

* **Real-money purchases** themselves (the web store). Its results arrive through grants
  ([permissions](../permissions/README.md)), wallets (§4.4) or the mailbox (§4.7).
* **Which currencies and parts a game has, and its prices.** Content and choices of each game, recorded
  in the game's design. This design offers the choices (§4.19).
* **Exchange rates.** Nothing converts one currency into another by itself. A game that wants a money
  changer sells one currency for another in an NPC shop (§4.8).

## 4. Design

### 4.1 Currencies

Currencies are entries of the `currencies` registry ([registry §4.3](../registry/README.md#43-the-registries-of-the-network)),
declared as content (`content/currencies/*.json`) or in code by the servers that use them. A currency
has a **form** and a **store**:

| Form | Store | Lives in | Changed by | Example |
|---|---|---|---|---|
| virtual | `member` | member section `pyrocube:purse`: one balance per profile | the player's session only (§4.2) | the coins of one game's saves |
| virtual | `account` | account section `pyrocube:account_purse`: one balance in every game | the player's session only (§4.2) | network tokens earned in any game |
| virtual | `wallet` | `wallets` collection | atomic operations; the web store credits it (§4.4) | a currency bought with real money |
| physical | `items` | coin items, wherever items go: the player's containers, chests, the ground, mail and markets as amounts | whoever holds the items (§4.20) | copper, silver and gold coins carried in the inventory |

The **bank** is not a store: it holds amounts of the currencies a game makes bankable, for a profile
(§4.3).

```json
{ "id": "pyrocube:coins", "form": "virtual", "store": "member",
  "name": "Coins", "symbol": "⏣", "max": 100000000000, "tradeable": true }
```

```json
{ "id": "pyrocube:crowns", "form": "physical", "name": "Crowns",
  "denominations": [
    { "item": "pyrocube:copper_crown", "value": 1,     "symbol": "c" },
    { "item": "pyrocube:silver_crown", "value": 100,   "symbol": "s" },
    { "item": "pyrocube:gold_crown",   "value": 10000, "symbol": "g" } ],
  "counted": ["inventory", "sacks"] }
```

* Amounts are `long`, whole units of the currency (for a physical currency, of its smallest coin)
  (E6). A virtual amount is shown with grouping (`1,250,000`) and short forms in tight places
  (`1.25M`); a physical one by coins (`12g 34s 5c`).
* `max` caps a purse, to keep overflow and absurd values out.
* `tradeable` says whether players can give the currency to each other (trades, markets, mail between
  players). A bought currency usually is not. A physical currency always is: its coins are items.
* **Unknown currencies are kept.** A purse holds the balances of every currency it was ever given; a
  server saves back unchanged the ones it has not registered
  ([principle 3](../README.md#principles-every-design-follows)). A game reads the account purse without
  touching another game's account currencies.
* A currency used by several games (network tokens) is declared once, in shared content, and
  registered by every server that uses it. **Every currency of the `account` store is network-wide**
  ([registry §4.4](../registry/README.md#44-ids)): the account purse is read by every game, so its ids are
  unique across the network and defined in shared content. A `member` currency's id is unique only
  within its game.

### 4.2 Purses

* Virtual currencies of the `member` and `account` stores live in two sections: `pyrocube:purse`
  (member, `{ "pyrocube:coins": 1250000 }`) and `pyrocube:account_purse` (account, the same shape).
* They are earned and spent many times a minute (money from mobs, NPC purchases), so they live in the
  session, in memory, saved with everything else. `Money.give` and `Money.pay` (§4.21) change them on
  the tick thread.
* Losing a few minutes of purse on a crash is acceptable: the same crash loses the items and progress
  of the same minutes, so the player's state stays consistent.
* A server without profiles (the lobby) has no member data, so it can use `account` and `wallet`
  currencies only (§4.19).

### 4.3 The bank

* A profile's bank is shared by its members, who can be on different servers. It holds an amount of
  each currency the game makes **bankable**, in the profile's shared data
  ([storage §5.7](../storage/README.md#57-shared-profile-data)):
  `profiles.shared.pyrocube:bank = { balances: { "pyrocube:coins": 1250000 }, tier, access }`.
* Each deposit and withdrawal is **one transaction** with the member's session save: the purse or coin
  change (saved immediately) and the `$inc` on `balances.<currency>`, filtered on
  `balances.<currency> >= amount` for withdrawals (E1).
* **Physical money** is deposited by taking coins from the counted containers and adding their value
  (§4.20); it is withdrawn as coins, in the fewest pieces, refused before anything changes if they do
  not fit. A bank is where carried money is safe from death and theft.
* Wallet currencies are never bankable: they are already outside every session.
* The bank menu reads the balances when opened; other members' changes appear on the next read, and a
  `bank.changed` message refreshes open bank menus.
* Only games with profiles can open a bank (§4.19). Tiers and interest are in §4.13.

### 4.4 External currencies

* `wallets { _id: player uuid, balances: { "pyrocube:gems": 1200 } }`, changed only with atomic
  operations, credited by the web store, spent in game with `$inc` filtered on the balance. Never part
  of a session. A wallet currency is the same in every game that registers it.
* The server keeps the last known balance of each wallet currency for display, read at join and after
  each change, and refreshed by a `wallet.changed` message. Spending always checks in the database.
* Every change is in the ledger, with the purchase reference for credits.

### 4.5 The ledger

Every movement that matters is recorded in the `ledger` collection (E4):

```
{
  at: ISODate(…), server: "<server id>", game: "<game id>",
  type: "trade",                       // earn, spend, trade, auction_list, auction_buy, auction_claim,
                                       // shop_buy, shop_sell, bank, mailbox, create, destroy, staff
  player: "069a…", profile: "e6c1…",   // profile: null on servers without profiles
  currency: "pyrocube:coins", amount: -250000,
  item: { id: "pyrocube:flame_sword", uuid: "9b1e…", count: 1 },
  counterpart: "853c…",                // the other player of a trade, a buyer
  ref: "trade:65f1…",                  // trade, auction or purchase id
  version: 418                         // the player's data version when it happened
}
```

| Logged | Not logged |
|---|---|
| every movement of money between players through the economy (trades, auctions, the order-book market, bank, mail), in any currency; physical coins by their value, as their currency | money from mob kills and NPC sales one by one: summed per player, currency and source per minute ("earned 1,234 coins from mob drops") |
| creation, transfer between players and destruction of **unique** items | movements of stackable items inside one player's containers |
| every staff action on items or currencies | physical coins that change hands as items outside the economy (dropped, left in a chest): they are items, and only unique items are traced (§4.20) |

* The ledger is written in batches by each server, every few seconds and at every save.
* It is an **audit trail, not the truth**: if a session is lost to a crash, its ledger lines can
  describe what was rolled back. `version` tells investigators which save each line belongs to.
* Kept 180 days.

### 4.6 Trades

* Both players must be on the same instance; `/trade <player>` sends a request, accepting opens a
  trade menu on both sides ([menus §4.3](../menus/README.md#43-input-slots)).
* Each side offers items and amounts of the game's tradeable virtual currencies. Physical coins are
  offered as items, in the item slots, and are logged by their value (§4.5).
* **Any change resets both confirmations**, and confirming starts a 3-second countdown, so nobody can
  swap an item at the last moment.
* On completion, in one tick: both offers are checked again (still present), swapped, and both players
  are saved together in one transaction (`Players.saveTogether`,
  [storage §5.6](../storage/README.md#56-saving-several-players-at-once)) before the menus close (E1).
  Then the ledger.
* Items flagged `soulbound` or `untradeable` cannot be offered ([items §6.2](../items/README.md#62-standarditem-what-almost-every-item-is)).
  Profiles whose mode forbids trading cannot trade (§4.17).
* Trades between servers are not supported: players visit each other or move as a party first.

### 4.7 Mailbox

The mailbox delivers things to a player without writing their session (E2, E3): market earnings,
refunds, rewards that did not fit, staff compensation, store items. It is always on, in every game.

```
mail { _id, player, game (or null: any server), profile (or null: any profile of the game),
       kind: "money" | "item", currency?, amount?, item: BinData (NBT)?,
       from (a player uuid, or null for the system), reason, ref, created, claimed: null | ISODate }
```

* Anyone may **insert** mail. Only the recipient's own session **claims** it.
* Mail is claimed only on a server of its `game`: a reward in one game's currency, or one game's item,
  never arrives in another game. Mail with no game (an `account` or `wallet` currency) is claimed
  anywhere.
* Claiming is a transaction: mark the mail claimed (filtered on `claimed: null`, so twice is
  impossible) and save the player's session with the money or item added. A crash in between leaves
  either both done or neither (E1).
* Money is an amount whatever its form. Physical money is claimed as coins (§4.20), only if they fit,
  like items; otherwise it waits.
* Players are told at join and when mail arrives (messaging). Mail is claimed from a menu, or
  automatically at join for virtual money.
* Profile modes can refuse mail from players (§4.17); mail from the system is always accepted.
* This **pull** model is why the economy never needs to write an offline player's session.

### 4.8 NPC shops

* Shops are content: `content/shops/*.json`, `{ id, name, entries: [{ gives, cost, limit: { per:
  "day", amount: 640 } }], buys: [{ item, pays }] }`, opened by NPCs or commands. `gives`, `cost` and
  `pays` are bundles of money and items (§4.21), in any of the game's currencies.
* Buying takes the cost and gives the entry in the same tick; selling the reverse. Money paid out in a
  physical currency that does not fit is refused before the item is taken (§4.20). Limits are counted
  in the member section `pyrocube:shop_limits` (the account section on servers without profiles),
  reset lazily like daily quests.
* An entry can give money (a money changer: a silver crown for 100 copper crowns, gems for coins).
  This is the only way one currency becomes another.
* A **buyback** list keeps the last 10 items a player sold to NPCs during their session, so a mistake
  can be undone.
* Shops are the main **sink** and **faucet** of a game's currencies; their totals go to the economy
  metrics (§4.12).

### 4.9 Auction house

An auction house is a part a game opens (§4.19). Each game that opens one has its own, shared by all
its instances and settled in one **market currency** the game chooses, in the `auctions` collection:

```
{
  _id, game: "<game id>", currency: "pyrocube:coins",
  seller: "069a…", sellerProfile: "e6c1…",
  item: BinData (NBT), itemId: "pyrocube:flame_sword", uuid: "9b1e…" | null, count: 1,
  rarity: "legendary", category: "sword",                 // for search
  kind: "bin" | "auction",
  price: 2500000,                                          // BIN price or starting bid, in `currency`
  bids: [ { bidder, amount, at } ],
  status: "active" | "sold" | "expired",
  ends: ISODate(…), created: ISODate(…),
  buyer: null, sellerClaimed: false, buyerClaimed: false
}
```

**Listing:** the item leaves the seller's inventory and the auction is inserted **in one transaction**
with the seller's session save (storage lets the economy, in `core:internal`, add its operations to a
session save's transaction). A listing fee in the market currency is taken in the same transaction (a
sink): from the purse, or as coins (§4.20). Coins of a physical currency cannot be listed: they are
money, not goods.

**Buying a BIN:** in one transaction with the buyer's session save: `findOneAndUpdate` the auction
from `active` to `sold` (filtered on `status: active`, so two buyers cannot both win), take the price
from the buyer, and give the item (to the inventory, or to the buyer's mail if full).

**Bidding:** the bid is taken from the bidder in the same transaction as adding the bid (escrow). An
outbid bidder gets a refund in the mailbox. When an auction ends, the highest bidder claims the item;
others have their refunds.

**Getting paid:** the seller's earnings are **mail** (§4.7), created when the auction is sold, minus a
tax (a sink). The seller claims it when they next play, from any instance of the game. The seller's
session is never written by the buyer's server (E2).

**Expired** auctions return the item to the seller as mail.

**Search** menus filter by item id, rarity, category, price, ending time, with indexes on
`game + status + itemId`, `game + status + ends`. Results are read in the background and the menu
refreshes when they arrive.

Profiles whose mode forbids buying from players cannot buy or bid (§4.17).

### 4.10 Bazaar

The **bazaar** is an order-book market for stackable, non-unique items (materials, consumables): players
place buy orders and sell offers at prices, and the bazaar matches them. Unlike the auction house,
items are interchangeable, so a seller never waits for one buyer who wants their exact copy. It is a
part a game opens (§4.19), with its own market currency.

**Products** are entries of a `bazaar_products` list in the game's content: the item id, its category,
and a minimum price step. Only these items can be traded; coins of a physical currency never can.

**Orders** are documents in `bazaar_orders`:

```
{ _id, game: "<game id>", currency: "pyrocube:coins", product: "pyrocube:enchanted_cobblestone",
  side: "buy" | "sell", price: 1250, amount: 640, filled: 128,
  owner: "069a…", ownerProfile: "e6c1…", created: ISODate(…), status: "open" | "filled" | "cancelled" }
```

**Escrow:** placing an order takes what it may need **in the same transaction as the owner's session
save** (like an auction listing, §4.9): a buy order takes `price × amount` of the market currency (from
the purse, or as coins), a sell offer takes the items from the inventory or sacks
([items §23](../items/README.md#23-sacks)). The bazaar always holds what it has promised.

**Matching** happens when an order is placed and is done on the server of the player placing it:

1. An **instant buy** (or a buy order at or above the best sell price) takes the best sell offers in
   price order, oldest first at the same price. Each fill is one `findOneAndUpdate` on the sell offer,
   filtered on `status: open` and `filled ≤ amount − n`, incrementing `filled`. Two buyers cannot take
   the same units, because the filter fails for the second.
2. The buyer receives the items in the same transaction as their payment; the **seller** is paid
   through **mail** ([§4.7](#47-mailbox)), minus a tax (a setting of the market), because
   their session may be elsewhere.
3. Instant sells mirror this against buy orders: the seller receives money, the **buyer** receives
   items through mail.
4. What remains of a placed order stays open in the book.

* Matching never crosses the price of the order: a buy order at 1250 never pays more.
* Each fill is a ledger line with both parties and the order ids (`type: "bazaar"`).
* **Claiming:** filled amounts of a player's orders are mail, claimed from the bazaar menu ("Claim
  all"), like auction earnings.
* **Cancelling** an order returns the unfilled escrow as mail.
* **Limits** (settings of the market): open orders per member (a numeric limit,
  [permissions §4.9](../permissions/README.md#49-numeric-limits)), an expiry after which escrow is
  returned, and prices within a factor of the last day's median, to stop fat-finger orders and price
  manipulation.
* **The book shown in menus** (top 30 prices per side, aggregated) is computed every 2 seconds per
  product from an index on `game + product + side + status + price`, cached in memory, and published
  for the web API ([web API: bazaar](../web-api/README.md#bazaar)).
* Profiles whose mode forbids buying from players can sell but not buy (§4.17).

### 4.11 Duplicate detection

* A job ([servers §4.6](../servers/README.md#46-background-jobs)) runs every hour: it finds unique item
  uuids held by more than one member (`members.index.uniques`,
  [storage §4.3](../storage/README.md#43-indexes)) or by a member and an active auction at once.
* Each finding is written to `dupe_reports` with the holders and the ledger history of the uuid, for
  staff ([moderation](../moderation/README.md)). Nothing is removed automatically: some findings are
  legitimate (an item listed and returned between two saves).
* Coins of a physical currency are stackable and have no uuid, so this job cannot see them. Their
  supply is watched instead (§4.12, §4.20).

### 4.12 Economy health

A daily job per game writes to `economy_stats`, **per currency**: the supply (in purses, banks,
wallets, mail and market escrow, and for physical currencies the coins held by members, from
`members.index.money`, [storage §4.5](../storage/README.md#45-encoding)), money created (faucets, by source:
mobs, shops buying from players, rewards, interest) and destroyed (sinks: fees, taxes, shop purchases),
from the ledger; market volumes and median prices of common items. Balancing decisions use these
numbers (E7).

### 4.13 Bank tiers and interest

* A game that opens a bank lists its **tiers** in content (`content/bank_tiers.json`): a capacity per
  bankable currency, the cost of the upgrade (a bundle, §4.21) and the interest rules. The profile's
  tier is in `profiles.shared.pyrocube:bank.tier`; deposits above its capacity are refused.
* **Interest**, if the tiers define it, is paid every 24 hours by a job
  ([servers §4.6](../servers/README.md#46-background-jobs)) with one atomic `$inc` per profile and currency: a
  rate by balance bands, capped per tier. It is a faucet, measured in the statistics (§4.12).
* **Co-op permissions:** in a profile with several members, the owner chooses, per member,
  `deposit only` or `deposit and withdraw`, stored in the shared data. A withdrawal filters on that
  permission in the same atomic update.
* Every deposit, withdrawal and interest payment is in the ledger and visible in a bank history page
  (last 50 movements).

### 4.14 Auction rules

Rules that keep an auction house fair. The values are settings of the market, with these defaults:

* **Bid steps:** a new bid must be at least 15 % above the current one (5 % above a threshold), so
  bidding wars end.
* **Snipe protection:** a bid in the last minute extends the auction by one minute, at most 10 times.
* **Durations and fees:** sellers choose 1 hour to 14 days; the listing fee grows with duration and
  starting price (§4.9).
* **Categories and filters** for search ([menus §4.10](../menus/README.md#410-searching-sorting-and-filtering)):
  the item categories of the game, rarity, BIN only, and filters for item modifiers, using the indexed
  `itemId`, `rarity` and a small list of searchable modifier keys stored with the auction.
* **Claim all:** one button claims every ended auction's mail.

### 4.15 Price history

* A daily job aggregates the ledger's auction and bazaar lines into `price_history { _id:
  "<game>/<itemId>/<day>", currency, median, low, high, volume }`, kept 2 years, in the market
  currency.
* The auction house shows an item's 7-day median and the lowest active BIN when listing ("Recommended
  price"), and the bazaar shows 30-day charts as text sparklines in the product lore.
* The economy statistics (§4.12) and trade warnings (§4.16) use the same numbers, and the web API can
  serve them later.

### 4.16 Trade safety

Each rule is a setting of the game's trades, on by default:

* **Value warning:** when one side of a trade is worth much less than the other (from price history,
  §4.15, and money at face value), the losing side sees a warning in the trade menu and must confirm
  again. Most scams are a valuable item traded for nothing by mistake or pressure.
* **Receipts:** `/trades` lists the player's last 50 trades with both offers, from the ledger.
* **New accounts:** accounts with less than a minimum play time (2 hours by default) cannot trade or
  bid, which stops throwaway accounts used to move duplicated items.
* **Cooldown:** a player can complete at most 20 trades per hour.

### 4.17 Profile mode restrictions

The economy knows no profile mode. A mode ([storage §4.8](../storage/README.md#48-profile-modes)) lists the
**restrictions** it imposes, as keys, and the economy checks the keys at the entry point of each
feature:

| Restriction | Refuses |
|---|---|
| `pyrocube:no_trade` | trades, in both directions (the trade request is refused with a message) |
| `pyrocube:no_buy_from_players` | buying and bidding on the auction house, buying on the bazaar; selling is allowed, since it only removes items |
| `pyrocube:no_player_mail` | mail sent by other players (gifts); mail from the system (refunds, rewards, staff) is allowed |

```json
{ "id": "pyrocube:ironman", "restrictions": ["pyrocube:no_trade", "pyrocube:no_buy_from_players",
                                             "pyrocube:no_player_mail", "pyrocube:coop_same_mode"] }
```

* A game defines its modes and what each restricts; an "ironman" mode is one possible combination.
* Restrictions are keys, so a game can add its own and check them in its own code. The economy checks
  only these three.
* A server without profiles has no modes, so nothing is restricted.
* Each check is documented next to the feature it guards, and tested.

### 4.18 Daily rewards

* A part a game opens (§4.19). Logging in to the game on consecutive days builds a **streak**; each
  day's reward (a bundle, §4.21) is delivered as mail with the reason `daily_reward`.
* The streak is in the account section `pyrocube:daily`, per game:
  `{ "<game id>": { streak, lastClaim } }`, so each game has its own streak. Days are computed at the
  network's daily reset ([quests §8.4](../quests/README.md#84-repeating-quests)). Missing a day
  resets it, unless the player has a streak-protection buff.
* Rewards are content of the game (`content/daily_rewards.json`) and can be changed by events.

### 4.19 Games and the economy

Every game runs the same economy code. What differs is declared by the game in `onInitialize`, before
the registries freeze ([principle 5](../README.md#principles-every-design-follows)):

| A game chooses | Options | When it chooses nothing |
|---|---|---|
| its **currencies** | any number, of any form and store (§4.1) | none |
| its **main currency** | the one shown on the sidebar ([HUD](../hud/README.md)), lost by the `lose_money` death rule ([regions §4.12](../regions/README.md#412-death-rules)), and used by content that names an amount without a currency (a mob's money drop, a quest reward, the `{money}` placeholder) | the first currency it declares |
| the **parts** it opens | trades, NPC shops, a bank (its bankable currencies and tiers), an auction house and a bazaar (each with its market currency), daily rewards | none: only the mailbox and the ledger are always on |
| the **settings** of each part | fees, taxes, limits, durations, safety rules | the defaults of this design |
| its **profile modes** and their restrictions | §4.17, in storage's `profile_modes` | no restrictions |

```java
@Override
protected void onInitialize() {
    profiles("gamma");
    Currencies.loadContent("content/currencies");    // a physical and a virtual currency
    Economy.setup(economy -> economy
            .main(CROWNS)
            .trades()
            .shops("content/shops")
            .bank(Bank.settings().bankable(CROWNS).tiers("content/bank_tiers.json"))
            .auctionHouse(AuctionHouse.settings().currency(CROWNS).listingFee(0.01).tax(0.01)));
}
```

* **Startup checks.** The server refuses to start if a part names a currency it has not registered,
  if a `member` or physical currency is registered on a server without profiles, if a market currency
  is not tradeable, if a wallet currency is made bankable, or if denominations break the rules of
  §4.20. A wrong economy fails before any player joins.
* **What belongs to one game.** `member` purses and physical coins live in the game's profiles; the
  auction house, the bazaar, price history, shop limits and statistics are keyed by the game id; mail
  names its game (§4.7). Nothing of one game's economy reaches another, except the `account` and
  `wallet` currencies, which belong to the network.
* **Parts that are not opened** have no menus, commands or jobs on the game's servers, and their
  collections are not touched. The jobs of an opened part (auction expiry, interest, price history)
  run on one server of the game ([servers §4.6](../servers/README.md#46-background-jobs)).
* Each game's design records its choices: Lobby, Project Alpha, Project Beta.

### 4.20 Physical currencies

A physical currency is money that exists as items: coins carried in the inventory. A game chooses it
when money should be found, carried, lost and stolen: coins drop from monsters onto the ground, a death
rule can drop them, a chest can hide them. A virtual purse can do none of this.

**Coins**

* Each denomination is a custom item ([Custom items](../items/README.md)): stackable, non-unique, never soulbound. An item
  is a coin of at most one currency.
* The **value comes from the currency**, never from the stack's data
  ([principle 1](../README.md#principles-every-design-follows)): 37 silver crowns are worth 3,700 because
  the currency says a silver crown is 100. The lore shows the value, drawn from the definition like
  all lore.
* **Denominations:** the smallest is worth 1, and each one is a multiple of the next smaller (1, 100,
  10,000). With these rules every amount has exactly one shortest set of coins, found greedily from the
  largest, and change is always exact (E10). Checked at startup. A currency can have a single
  denomination (tickets, tokens).

**The balance**

* The spendable balance is the value of the currency's coins in the player's **counted containers**:
  the inventory, and the sacks that accept the coins ([items §23](../items/README.md#23-sacks); a coin
  pouch is such a sack). The ender chest, chests in the world and the bank do not count: coins must
  be carried to be spent.
* It is computed when needed, on the player's tick thread, from the counted containers. That is a few
  dozen slots and a sack count, and nothing is cached, so the balance can never disagree with the
  items.

**Paying.** Everything happens on the player's tick thread, so a save sees all of it or none of it
([storage §5.4](../storage/README.md#54-saving)):

```
pay(player, currency, price):
  if value of the coins in the counted containers < price: refuse
  plan, on a copy of the containers:
    take coins, smallest denomination first, from sacks then the inventory, until taken ≥ price
    change = taken − price
    put the change back in the fewest coins, largest first: sacks, then free inventory space
  if the change does not fit: refuse ("Make room for your change"); nothing has changed
  apply the plan to the real containers
```

* Small coins are spent first, before a large one is broken, as a person would. Only the last coin
  taken can be worth more than what was missing, so the change is always less than that one coin.
* A payment never moves coins it does not take: the rest of the money stays where the player put it.
* Coins are never exchanged automatically. 100 copper crowns stay 100 copper crowns until they are
  spent; a money changer (§4.8) exchanges them.

**Receiving.** Money given in a physical currency becomes the fewest coins, put in sacks first, then
in the inventory. What does not fit depends on where it comes from:

| Source | What does not fit |
|---|---|
| rewards (quests, skills, daily rewards) and mail claims | goes to, or stays in, the mailbox, like reward items |
| exchanges the player starts (selling to a shop, a bank withdrawal, a market claim) | refused before anything changes |
| money dropped by a mob ([Mobs, spawning and loot](../mobs/README.md)) | nothing: it is dropped as coin items where the mob died, protected for the killer like loot |
| death with `lose_money` ([regions §4.12](../regions/README.md#412-death-rules)) | nothing: the lost coins are dropped where the player died, and anyone may pick them up once the protection ends |

**Inside the economy, money is an amount.** Mail, the bank, auctions, bazaar orders, the ledger and the
statistics store physical money as an amount of its currency, never as coin stacks. Coins become an
amount when they leave the player's containers (a deposit, a bid, a fee) and become coins again when
they come back (a withdrawal, a claim). So every part of the economy serves both forms with the same
code, and no document carries NBT for money.

**Safety**

* Coins can be offered in trades as items (§4.6), but not listed on the auction house or the bazaar.
* Coins that change hands as items outside the economy (dropped, left in a chest, taken from a dead
  player) are not in the ledger (§4.5). A game that wants every movement traced uses a virtual
  currency.
* Coins have no uuid, so uuid-based duplicate detection (§4.11) does not see them. Instead, the value
  of the physical money in a member's containers is written with the containers to
  `members.index.money` ([storage §4.5](../storage/README.md#45-encoding)). The statistics sum the supply
  (§4.12), and staff can list the largest holders and compare a holder's money between snapshots
  ([moderation §4.6](../moderation/README.md#46-snapshots-and-restoring)).
* Forged coins (creative mode, a modified client) are handled like any forged item
  ([items §19](../items/README.md#19-security)).

### 4.21 Costs and payments

Every price, reward and gift is a **bundle**: amounts of currencies and counts of items.

```json
"cost": { "money": { "pyrocube:crowns": 250 }, "items": { "pyrocube:wolf_pelt": 2 } }
```

```java
package net.pyrocube.core.api.economy;

/** Money and items: a price, a reward or a gift. Immutable. */
public record Bundle(Map<Currency, Long> money, Map<Key, Integer> items) {
    public static Bundle of(Currency currency, long amount);
    public Bundle and(Currency currency, long amount);
    public Bundle and(Key item, int count);
}

public final class Money {
    /** The spendable balance: the purse, the coins carried, or the last known wallet balance. Tick thread. */
    public static long balance(Player player, Currency currency);

    /**
     * Takes every part of the cost, or nothing. Tick thread. Completes in the same tick when every
     * part is held by the session (purses, coins, items); after one transaction with the session
     * save when a part is in a wallet.
     */
    public static CompletableFuture<Payment> pay(Player player, Bundle cost, Reason reason);

    /** Gives a bundle. What does not fit follows the rules of §4.20 for the reason's source. */
    public static CompletableFuture<Void> give(Player player, Bundle gift, Reason reason);
}
```

* **Callers never ask how a currency is kept.** A shop entry priced in coins, crowns or gems is the
  same call; the currency's form and store decide whether `pay` changes a purse, takes coins and gives
  change (§4.20), or runs a wallet transaction (§4.4).
* A **reason** names the source (`pyrocube:shop`, `pyrocube:quest_reward`, ...) and a reference. It is
  what the ledger records, and what decides where money that does not fit goes.
* Items in a cost are taken from the inventory and sacks, as recipes do
  ([recipes §4.9](../recipes/README.md#49-quick-crafting)).
* `Payment` says whether it succeeded and why not ("Not enough crowns", "Make room for your change"),
  for menus to show.
* Content that names an amount without a currency (`"money": 12` on a mob, a quest reward without
  `currency`) means the game's main currency (§4.19).

## 5. Where the code lives

| What | Module | Package |
|---|---|---|
| `Currency`, `Bundle`, `Money`, `Economy` (setup), `Bank`, `Wallet`, `Mail`, shops, trade menu, market menus | `core:api` | `net.pyrocube.core.api.economy` |
| Transactions, coin payments, `ledger`, `mail`, `auctions`, `bazaar_orders`, `wallets`, jobs | `core:internal` | `net.pyrocube.core.internal.economy` |
| A game's currencies, shops, bank tiers, bazaar products, daily rewards, and its `Economy.setup` | the game's module | `content/currencies/`, `content/shops/`, `content/bank_tiers.json`, `content/daily_rewards.json` |

## 6. Alternatives considered

| Alternative | Why not |
|---|---|
| **Each game writes its own economy** | The hard parts (atomic exchanges, the mailbox, the ledger, duplicate detection) would be written once per game. E1 to E5 would hold only as well as the weakest copy. |
| **Writing the seller's purse directly when an auction sells** | Breaks the one-writer rule: the seller's session, if online elsewhere, would overwrite it at its next save (E2). Mail is pulled by the owner. |
| **One store for every currency** | Purses change constantly and belong in the session; banks are shared; bought currencies must be credited from outside; coins are items. The store is chosen per currency instead. |
| **Physical money as a virtual balance, with a coin item only for show** | It loses what a game chooses physical money for: dropping, looting, hiding and stealing it. |
| **Coins that carry their value in their data** (a bank note worth 5,000) | A value in the stack would be trusted from the item, which can be forged ([principle 1](../README.md#principles-every-design-follows)), and notes of different values would not stack. A unique, uuid-tracked note could come later if a game needs one. |
| **Paying the change to the mailbox when it does not fit** | Turns a common purchase into a database transaction. Refusing before anything changes keeps payments in memory, and the player can make room. |
| **Automatic exchange of coins** (100 copper become a silver as they are picked up) | Moves coins the player did not touch, and is game design: a money changer shop does it when the game wants it. |
| **A seller chooses the currency of their listing** | Splits the order book, the price history and the value warnings by currency. One currency per market. |
| **Checking profile modes by name** (`if mode == ironman`) | Every new mode would change economy code (E8). Modes list restrictions; the economy checks restrictions. |
| **Doubles for amounts** | Rounding errors accumulate (E6). |
| **Trades across servers** | Requires holding items in escrow between two sessions on two servers, for a rare need. |
| **Deleting duplicates automatically** | False positives would delete legitimate items. Staff review the reports. |

## 7. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | Default fees and taxes of a market | 1 % listing fee, 1 % tax on sales |
| Q2 | Maximum auction duration and number of active listings per player | 14 days, 14 listings |
| Q3 | Is there an external (bought) currency? | not at launch |
| Q4 | Which currencies and parts each game opens | recorded in each game's design; until then a game opens nothing |
| Q5 | Should coins outside players (chests in worlds, the ground) count in the money supply? | no: the supply counts players, banks, wallets, mail and markets (§4.12) |
| Q6 | Does the lobby get a currency (network tokens for cosmetics)? | no; the `account` store supports it when wanted |

## 8. Testing plan

* Trades: killing the server at every step of a completion leaves either both sides swapped and saved
  or neither.
* Auctions: two buyers at once, exactly one wins; the seller is paid exactly once through mail; an
  expired auction returns the item once.
* Bids: outbid refunds arrive once; the winning bid is not refunded.
* Mailbox: claiming twice at once (two sessions are impossible, but two clicks) gives once; a full
  inventory keeps item and coin mail waiting; mail of one game is never claimed on another game's
  server.
* Bank: concurrent withdrawals from two servers never take a balance below zero; depositing and
  withdrawing physical money gives back the same value in the fewest coins.
* **Physical payments**, over many random inventories and prices: the value held afterwards is the
  value before minus the price, exactly; a payment whose change does not fit leaves the containers
  byte for byte unchanged; coins not taken stay in their slots.
* **Denominations:** a currency whose smallest coin is not 1, or whose values are not multiples, stops
  the server at startup.
* **Game independence:** a server without profiles refuses to start with a `member` or physical
  currency; a part naming an unregistered currency refuses to start; an account purse holding a
  currency the server does not know saves it back unchanged.
* **Restrictions:** a mode with `pyrocube:no_trade` cannot trade, and a mode without it can, whatever
  the mode is called.
* Ledger: every trade, auction and unique item creation has its lines with the right references.
* Duplicates: a uuid in two members is reported with its history.
