# Economy

**Status:** Draft, 2026-12-07. **Depends on:** [Storage](../storage/README.md) (sessions, shared
data, transactions), [Custom items](../items/README.md), [Menus](../menus/README.md),
[Messaging](../messaging/README.md), [Servers](../servers/README.md) (jobs). **Used by:**
[quests](../quests/README.md) (coin rewards), [mobs](../mobs/README.md) (coin drops),
[NPCs](../npcs/README.md) (shops), [moderation](../moderation/README.md) (ledger, duplicates),
[web API](../web-api/README.md) (auctions later). **Code:** api in `core:api`, package
`net.pyrocube.core.api.economy`; collections and transactions in `core:internal` (not written yet).

## 1. Purpose

A SkyBlock-style game lives by its economy: coins earned from mobs and sales, a bank shared by a
co-op, trades between players, NPC shops, an auction house where players sell to the whole game. Its
two enemies are **duplication** (items or coins created by a bug or a crash) and **loss** (a player's
sale that never pays). This design defines currencies and where each lives, how every exchange stays
atomic across crashes and servers, the mailbox that delivers to players who are elsewhere, the shops
and the auction house, and the ledger that makes everything traceable.

## 2. Requirements

| # | Requirement |
|---|---|
| E1 | No exchange can duplicate or lose value, whatever crashes when. |
| E2 | The one-writer rule of storage holds: no server writes the session data of a player it does not hold. |
| E3 | Players are paid even when they are offline or on another server. |
| E4 | Every movement of coins between players and every movement of a unique item is recorded, with who, when, why and where. |
| E5 | Duplicated items are found. |
| E6 | Amounts are exact: no floating point. |
| E7 | The economy's health is measurable: total coins, sinks, faucets. |

## 3. Non-goals

* **Real-money purchases** themselves (the web store). Its results arrive through grants
  ([permissions](../permissions/README.md)) or the mailbox (§4.7).
* **Prices and balancing.** Content.

## 4. Design

### 4.1 Currencies

Currencies are entries of the `currencies` registry, and differ by **where they live**:

| Kind | Example | Lives in | Changed by |
|---|---|---|---|
| **Purse** | `pyrocube:coins` (per member) | member section `pyrocube:purse` | the player's session only |
| **Shared** | `pyrocube:bank` (per profile) | `profiles.shared` ([storage §5.7](../storage/README.md#57-shared-profile-data)) | atomic operations from any server |
| **External** | `pyrocube:gems` (bought with real money, per account) | `wallets` collection | atomic operations; the web store credits it |

* Amounts are `long`, whole units (E6). Displayed with grouping (`1,250,000`) and short forms in tight
  places (`1.25M`).
* A purse has a maximum (configurable per currency) to keep overflow and absurd values out.

### 4.2 The purse

* Earned and spent many times a minute (mob coins, NPC purchases), so it lives in the session, in
  memory, saved with everything else. `Purse.add(player, amount, reason)` and
  `Purse.take(player, amount, reason)` run on the tick thread.
* Losing a few minutes of purse on a crash is acceptable: the same crash loses the items and progress
  of the same minutes, so the player's state stays consistent.

### 4.3 The bank

* Shared by the members of a profile, who can be on different servers. Each deposit and withdrawal is
  **one transaction** with the member's session save: the purse change (saved immediately) and the
  `$inc` on `profiles.shared.pyrocube:bank`, filtered on `coins >= amount` for withdrawals (E1).
* The bank menu reads the balance when opened; other members' changes appear on the next read, and a
  `bank.changed` message refreshes open bank menus.
* Interest, if a game wants it, is a job ([servers §4.6](../servers/README.md#46-background-jobs))
  that adds it with atomic operations.

### 4.4 External currencies

* `wallets { _id: player uuid, gems: 1200 }`, changed only with atomic operations, credited by the
  web store, spent in game with `$inc` filtered on the balance. Never part of a session.
* Every change is in the ledger, with the purchase reference for credits.

### 4.5 The ledger

Every movement that matters is recorded in the `ledger` collection (E4):

```
{
  at: ISODate(…), server: "skyblock-2",
  type: "trade",                       // earn, spend, trade, auction_list, auction_buy, auction_claim,
                                       // shop_buy, shop_sell, bank, mailbox, create, destroy, staff
  player: "069a…", profile: "e6c1…",
  currency: "pyrocube:coins", amount: -250000,
  item: { id: "pyrocube:flame_sword", uuid: "9b1e…", count: 1 },
  counterpart: "853c…",                // the other player of a trade, a buyer
  ref: "trade:65f1…",                  // trade, auction or purchase id
  version: 418                         // the player's data version when it happened
}
```

| Logged | Not logged |
|---|---|
| every coin movement between players (trades, auctions, bank) | coins from mob kills and NPC sales one by one: summed per player and source per minute ("earned 1,234 coins from mob drops") |
| creation, transfer between players and destruction of **unique** items | movements of stackable items inside one player's containers |
| every staff action on items or currencies | |

* The ledger is written in batches by each server, every few seconds and at every save.
* It is an **audit trail, not the truth**: if a session is lost to a crash, its ledger lines can
  describe what was rolled back. `version` tells investigators which save each line belongs to.
* Kept 180 days.

### 4.6 Trades

* Both players must be on the same instance; `/trade <player>` sends a request, accepting opens a
  trade menu on both sides ([menus §4.3](../menus/README.md#43-input-slots)).
* Each side offers items and coins. **Any change resets both confirmations**, and confirming starts a
  3-second countdown, so nobody can swap an item at the last moment.
* On completion, in one tick: both offers are checked again (still present), swapped, and both players
  are saved together in one transaction (`Players.saveTogether`,
  [storage §5.6](../storage/README.md#56-saving-several-players-at-once)) before the menus close (E1).
  Then the ledger.
* Items flagged `soulbound` or `untradeable` cannot be offered ([items §6.2](../items/README.md#62-standarditem-what-almost-every-item-is)).
* Trades between servers are not supported: players visit each other or warp as a party first.

### 4.7 Mailbox

The mailbox delivers things to a player without writing their session (E2, E3): auction earnings,
refunds, quest rewards that did not fit, staff compensation, store items.

```
mail { _id, player, profile (or null: any profile), kind: "coins" | "item" | "currency",
       currency?, amount?, item: BinData (NBT)?, reason, ref, created, claimed: null | ISODate }
```

* Anyone may **insert** mail. Only the recipient's own session **claims** it.
* Claiming is a transaction: mark the mail claimed (filtered on `claimed: null`, so twice is
  impossible) and save the player's session with the coins or item added. A crash in between leaves
  either both done or neither (E1).
* Players are told at join and when mail arrives (messaging). Mail is claimed from a menu, or
  automatically at join for coins.
* Items are claimed only if there is room; otherwise they wait.
* This **pull** model is why the economy never needs to write an offline player's session.

### 4.8 NPC shops

* Shops are content: `content/shops/*.json`, `{ id, name, entries: [{ item, count, price, currency,
  limit: { per: "day", amount: 640 } }], buys: [{ item, price }] }`, opened by NPCs or commands.
* Buying takes coins and gives the item in the same tick; selling the reverse. Limits are counted in
  the member section `pyrocube:shop_limits`, reset lazily like daily quests.
* A **buyback** list keeps the last 10 items a player sold to NPCs during their session, so a mistake
  can be undone.
* Shops are the main **coin sink** and **faucet**; their totals go to the economy metrics (§4.12).

### 4.9 Auction house

One auction house per game, shared by all its instances, in the `auctions` collection:

```
{
  _id, game: "skyblock",
  seller: "069a…", sellerProfile: "e6c1…",
  item: BinData (NBT), itemId: "pyrocube:flame_sword", uuid: "9b1e…" | null, count: 1,
  rarity: "legendary", category: "sword",                 // for search
  kind: "bin" | "auction",
  price: 2500000,                                          // BIN price or starting bid
  bids: [ { bidder, amount, at } ],
  status: "active" | "sold" | "expired",
  ends: ISODate(…), created: ISODate(…),
  buyer: null, sellerClaimed: false, buyerClaimed: false
}
```

**Listing:** the item leaves the seller's inventory and the auction is inserted **in one transaction**
with the seller's session save (storage lets the economy, in `core:internal`, add its operations to a
session save's transaction). A listing fee is taken from the purse in the same transaction (a sink).

**Buying a BIN:** in one transaction with the buyer's session save: `findOneAndUpdate` the auction
from `active` to `sold` (filtered on `status: active`, so two buyers cannot both win), take the price
from the buyer's purse, and give the item (to the inventory, or to the buyer's mail if full).

**Bidding:** the bid amount is taken from the bidder's purse in the same transaction as adding the bid
(escrow). An outbid bidder gets a refund in the mailbox. When an auction ends, the highest bidder
claims the item; others have their refunds.

**Getting paid:** the seller's earnings are **mail** (§4.7), created when the auction is sold, minus a
tax (a sink). The seller claims it when they next play, from any instance. The seller's session is
never written by the buyer's server (E2).

**Expired** auctions return the item to the seller as mail.

**Search** menus filter by item id, rarity, category, price, ending time, with indexes on
`game + status + itemId`, `game + status + ends`. Results are read in the background and the menu
refreshes when they arrive.

### 4.10 Bazaar

The **bazaar** is an order book for stackable, non-unique items (materials, enchanted materials,
consumables): players place buy orders and sell offers at prices, and the bazaar matches them. Unlike
the auction house, items are interchangeable, so a seller never waits for one buyer who wants their
exact copy.

**Products** are entries of a `bazaar_products` list in content: the item id, its category, and a
minimum price step. Only these items can be traded.

**Orders** are documents in `bazaar_orders`:

```
{ _id, game: "skyblock", product: "pyrocube:enchanted_cobblestone",
  side: "buy" | "sell", price: 1250, amount: 640, filled: 128,
  owner: "069a…", ownerProfile: "e6c1…", created: ISODate(…), status: "open" | "filled" | "cancelled" }
```

**Escrow:** placing an order takes what it may need **in the same transaction as the owner's session
save** (like an auction listing, §4.9): a buy order takes `price × amount` coins from the purse, a sell
offer takes the items from the inventory or sacks ([items §23](../items/README.md#23-sacks)). The
bazaar always holds what it has promised.

**Matching** happens when an order is placed and is done on the server of the player placing it:

1. An **instant buy** (or a buy order at or above the best sell price) takes the best sell offers in
   price order, oldest first at the same price. Each fill is one `findOneAndUpdate` on the sell offer,
   filtered on `status: open` and `filled ≤ amount − n`, incrementing `filled`. Two buyers cannot take
   the same units, because the filter fails for the second.
2. The buyer receives the items in the same transaction as their purse change; the **seller** is paid
   through **mail** ([§4.7](#47-mailbox)), minus a 1.25 % tax, because their session may be elsewhere.
3. Instant sells mirror this against buy orders: the seller receives coins, the **buyer** receives
   items through mail.
4. What remains of a placed order stays open in the book.

* Matching never crosses the price of the order: a buy order at 1250 never pays more.
* Each fill is a ledger line with both parties and the order ids (`type: "bazaar"`).
* **Claiming:** filled amounts of a player's orders are mail, claimed from the bazaar menu ("Claim
  all"), like auction earnings.
* **Cancelling** an order returns the unfilled escrow as mail.
* **Limits:** at most 14 open orders per member (numeric limit, [permissions §4.9](../permissions/README.md#49-numeric-limits)),
  orders expire after 7 days (escrow returned), and prices must be within 10× of the last day's
  median, to stop fat-finger orders and price manipulation.
* **The book shown in menus** (top 30 prices per side, aggregated) is computed every 2 seconds per
  product from an index on `game + product + side + status + price`, cached in memory, and published
  for the web API ([web API: bazaar](../web-api/README.md#bazaar)).
* Ironman profiles can sell but not buy ([§4.17](#417-ironman-profiles)).

### 4.11 Duplicate detection

* A job ([servers §4.6](../servers/README.md#46-background-jobs)) runs every hour: it finds unique item
  uuids held by more than one member (`members.index.uniques`,
  [storage §4.3](../storage/README.md#43-indexes)) or by a member and an active auction at once.
* Each finding is written to `dupe_reports` with the holders and the ledger history of the uuid, for
  staff ([moderation](../moderation/README.md)). Nothing is removed automatically: some findings are
  legitimate (an item listed and returned between two saves).

### 4.12 Economy health

A daily job writes to `economy_stats`: total coins in purses and banks, coins created (faucets: mobs,
shops selling to players... by source) and destroyed (sinks: fees, taxes, NPC purchases) from the
ledger, auction volume, median prices of common items. Balancing decisions use these numbers (E7).

### 4.13 Bank tiers and interest

* A profile's bank has a **tier** (`starter` 50M, `gold` 100M, `deluxe` 500M, ...), upgraded from the
  bank menu with coins and items; the tier is in `profiles.shared.pyrocube:bank.tier`, and deposits
  above the tier's capacity are refused.
* **Interest** is paid every 24 hours by a job ([servers §4.6](../servers/README.md#46-background-jobs))
  with one atomic `$inc` per profile: a rate per tier, by balance bands (2 % of the first 10M, 1 % of
  the next 10M...), capped per tier. It is a faucet, measured in the economy statistics (§4.12).
* **Co-op permissions:** the profile owner chooses, per member, `deposit only` or `deposit and
  withdraw`, stored in the shared data. A withdrawal filters on that permission in the same atomic
  update.
* Every deposit, withdrawal and interest payment is in the ledger and visible in a bank history
  page (last 50 movements).

### 4.14 Auction rules

Details that keep the auction house fair:

* **Bid steps:** a new bid must be at least 15 % above the current one (5 % above 10M), so bidding wars
  end.
* **Snipe protection:** a bid in the last minute extends the auction by one minute, at most 10 times.
* **Durations and fees:** sellers choose 1 hour to 14 days; the listing fee grows with duration and
  starting price (§4.9).
* **Categories and filters** for search ([menus §4.10](../menus/README.md#410-searching-sorting-and-filtering)):
  weapons, armour, accessories, consumables, blocks, tools, miscellaneous; rarity; BIN only; and
  filters for item modifiers (a prefix, an enchantment level), using the indexed `itemId`, `rarity`
  and a small list of searchable modifier keys stored with the auction.
* **Claim all:** one button claims every ended auction's mail.

### 4.15 Price history

* A daily job aggregates the ledger's auction and bazaar lines into `price_history { _id:
  "<game>/<itemId>/<day>", median, low, high, volume }`, kept 2 years.
* The auction house shows an item's 7-day median and the lowest active BIN when listing ("Recommended
  price"), and the bazaar shows 30-day charts as text sparklines in the product lore.
* The economy statistics (§4.12) and trade warnings (§4.16) use the same numbers, and the web API can
  serve them later.

### 4.16 Trade safety

* **Value warning:** when one side of a trade is worth much less than the other (from price history,
  §4.15), the losing side sees a warning in the trade menu and must confirm again. Most scams are a
  rare item traded for nothing by mistake or pressure.
* **Receipts:** `/trades` lists the player's last 50 trades with both offers, from the ledger.
* **New accounts:** accounts younger than 2 hours of play cannot trade or bid, which stops throwaway
  accounts used to move duplicated items.
* **Cooldown:** a player can complete at most 20 trades per hour.

### 4.17 Ironman profiles

For profiles in `ironman` mode ([storage §4.8](../storage/README.md#48-profile-modes)), the economy
refuses:

* trades, in both directions (the trade request is refused with a message);
* buying from the auction house and the bazaar (selling is allowed: it only removes items);
* receiving mail from other players (gifts); mail from the system (refunds, quest rewards, staff) is
  allowed.

Each refusal is a check of `profile.mode()` at the entry point of the feature, documented next to it,
and tested.

### 4.18 Daily rewards

* Logging in on consecutive days builds a **streak**; each day's reward (coins, materials, a rare item
  on day 7) is delivered as mail with the reason `daily_reward`.
* The streak is in the account section `pyrocube:daily`: `{ streak, lastClaim }`, with days computed
  at the network's daily reset ([quests §8.4](../quests/README.md#84-repeating-quests)). Missing a day
  resets it, unless the player has a streak-protection buff.
* Rewards are content (`content/daily_rewards.json`) and can be changed by events.

## 5. Where the code lives

| What | Module | Package |
|---|---|---|
| `Currency`, `Purse`, `Bank`, `Wallet`, `Mail`, shops, trade menu, auction menus | `core:api` | `net.pyrocube.core.api.economy` |
| Transactions, `ledger`, `mail`, `auctions`, `wallets`, jobs | `core:internal` | `net.pyrocube.core.internal.economy` |
| Shops and currencies of a game | the game's module | `content/shops/`, `content/currencies.json` |

## 6. Alternatives considered

| Alternative | Why not |
|---|---|
| **Writing the seller's purse directly when an auction sells** | Breaks the one-writer rule: the seller's session, if online elsewhere, would overwrite it at its next save (E2). Mail is pulled by the owner. |
| **One currency storage for all** | Purses change constantly and belong in the session; banks are shared; bought currencies must be credited from outside. One model cannot serve the three. |
| **Doubles for amounts** | Rounding errors accumulate (E6). |
| **Trades across servers** | Requires holding items in escrow between two sessions on two servers, for a rare need. |
| **Deleting duplicates automatically** | False positives would delete legitimate items. Staff review the reports. |

## 7. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | Fees and taxes of the auction house | 1 % listing fee, 1 % tax on sales |
| Q2 | Maximum auction duration and number of active listings per player | 14 days, 14 listings |
| Q3 | Is there an external (bought) currency? | not at launch |
| Q4 | Bazaar at launch? | yes, with the materials of the first content (§4.10) |

## 8. Testing plan

* Trades: killing the server at every step of a completion leaves either both sides swapped and saved
  or neither.
* Auctions: two buyers at once, exactly one wins; the seller is paid exactly once through mail; an
  expired auction returns the item once.
* Bids: outbid refunds arrive once; the winning bid is not refunded.
* Mailbox: claiming twice at once (two sessions are impossible, but two clicks) gives once; a full
  inventory keeps item mail waiting.
* Bank: concurrent withdrawals from two servers never take the balance below zero.
* Ledger: every trade, auction and unique item creation has its lines with the right references.
* Duplicates: a uuid in two members is reported with its history.
