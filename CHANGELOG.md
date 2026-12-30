# Changelog

## 1.4.7 (2026-12-30)

Tested on Hytale server 0.8.3; it runs on 0.8.2 and 0.8.1 too.

- **Fixed: players nearby weren't counted,** since 1.2.0. The condition "Creatures nearby" (`near_entity`) never found a player, near another player or near a place, so one asking for a player close by was never met, and one asking for nobody close by always was. Creatures were counted correctly.
- **Fixed: a condition that looks for a kind of block nearby could keep its old answer** after the block was placed or removed, on a server where little else was changing. It now follows within about a second.
- **Fixed: a player standing still wasn't noticed** when something changed around them. Mods such as quests use a watch to learn when a player is near something, and it skipped players who hadn't moved. Within about a second now:
  - a block it looks for that's placed beside them counts, and one that's taken away stops counting;
  - a player who stops meeting the watch's condition (the right game mode, say) no longer counts as there.
- **Fixed: a watch for a kind of block could miss a player walking up to one** that had been just out of reach when it last looked.
- **Fixed: the answer of a command you ran could be missing** from the window and the run's record, when the command answered a moment after it finished. The last command of a run is now listened to for up to half a second longer, if it hasn't answered yet.
- **New setting: `PowerDeclarationsTrusted`** (off). A mod can declare a zone or points for its own items. While this is off, it can't declare an item weaker than the power scale rates it. Turn it on to take what mods declare as written.
  - **Changed:** `LootPowerOptIn` did this too in 1.4.6. Now it only lets strong or unrated items into drops. `PowerDeclarationsTrusted` is turned on for you if you had `LootPowerOptIn` on: once, at the first start, with a line in the server log.
- **The game's own items follow the power scale's newest table.** The game's magic staves have ratings in it, and filled buckets, recipe scrolls and glowing mushrooms count as things you use up, not as materials.
- **For mod authors:**
  - **Witnesses include players:** the `witnesses` helper and the kill deeds' `witnesses` listed only creatures.
  - **A near watch for a selector, with a list of ids in `who`,** tells of the creatures in the list too. It told only of players.
  - **A near watch with `"who": "entities"` tells of players too,** as documented. Two such watches that overlap both tell of the same creature, and a creature that goes from one straight into another leaves the first, and says so before it enters the other.

## 1.4.6 (2026-12-24)

Tested on Hytale server 0.8.3; it runs on 0.8.2 and 0.8.1 too.

- **New conditions: `allied`, `hostile` and `noncombatant`** (in the editor: "An ally", "An enemy" and "A noncombatant"). They ask whether a player or creature is on someone's side, against them, or someone to leave out of a fight, such as a questgiver.
  - Every player is an ally of every other, unless a mod says otherwise. A noncombatant is an ally of every player and hostile to no one.
  - A creature is hostile when the game makes it so: Trorks, skeletons and goblins are hostile to players, and merchants and cows aren't.
  - Two players are hostile only in a world that allows PvP. For two players in different worlds, it can't be told.
  - A noncombatant is a creature the game won't let be hurt, or one a mod marks as essential, such as its questgiver.
  - Other mods can add sides of their own, such as teams, or a summon that fights for its summoner.
- **Armor with penalties is rated.** Bonuses and penalties are weighed against each other in the same way.
  - A piece that leaves a player weaker than wearing nothing is rated at the bottom of the power scale: 0 points, zone 1, flagged `penalty`. So loot rules can hand it out anywhere. Armor that takes more health than a player has, unrated in 1.4.5, is rated this way too.
  - A piece with both a penalty and a bonus (less health but more resistance, say) is rated on what's left when one is set against the other.
  - Armor that blocks all physical damage is unrated now, instead of rated far above the top of the scale.
- **Armor with stats the power scale doesn't count** is rated from its Health and Physical resistance alone, and flagged `partial`. Those stats are stamina, speed, mana, resistances other than Physical, and more Projectile resistance than iron armor has. The server log names mods' armor of this kind once per start: the first five, then how many more.
- **The game's own items are rated from Hytale 0.8.3's figures,** not 0.7.4's.
  - 64 of them, mostly materials and decorations, now count in a later zone: cobalt bars and ore, charcoal, saplings, cacti, goldenwood, greater potions and others.
  - Five that 0.8.3's world doesn't generate, diamonds and dawnstone among them, have no zone.
  - A loot rule that adds one of these where it used to fit may now hold it back. Approve it in `LootApprovedItems`, or turn on `LootPowerOptIn`.
  - For 85 materials, how many count as plenty has changed.
  - The 9 items the game added since are rated.
  - Weapons and armor are unchanged, except the game's debug chestpiece, which is now unrated.
- **Changed: while `LootPowerOptIn` is off, a mod can't declare its item weaker than the power scale rates it.** A mod declares a zone or points for its own items in `sidecars/power/`. Where the scale rates the item higher, the scale's rating stands, and the start log names the item. With `LootPowerOptIn` on, declarations count as written. Changing the setting while the server runs rates the items again at once.
- **For mod authors:**
  - **Conditions 1.4** (`hledjolf.conditions.api` 1.3): the three shared types, and `registerRelationSource`, to tell the library who is allied with or hostile to whom, and which creatures are essential.
    - The library answers for oneself and for noncombatants first. Then it asks the sources, in the order they registered.
    - A source can't make a noncombatant hostile.
  - **Power 1.2:** the flags `penalty` and `partial`. A `partial` rating's reason names the stats left out (`partial:Stamina`). A bundle carries every flag its items have.
  - **Loot 1.2:** `rollWithheld` rolls exactly as `roll` does, and also says what the power check held back. For each item it gives how many and why: over the zone's budget, unratable, or the zone unknown. It also names the rule or list that gave the item. So a search the server emptied can be told from one that found nothing.

## 1.4.5 (2026-12-21)

Tested on Hytale server 0.8.3; it runs on 0.8.2 and 0.8.1 too.

- **Fixed: one mod item could leave every mod item without a power rating.** An armor piece that takes more health than a player has (or any item whose stats the power scale can't grade) made the ratings fail as a whole, so loot rules and other mods' drop lists held back every mod item. Now only that item is unrated, and the server log names it (`power: <item> is unrated: the method can't grade it: ...`).
- The warning for items whose use can't be read now names the first five of them.

## 1.4.4 (2026-12-15)

Tested on Hytale server 0.8.2; it runs on 0.8.1 too.

- **For mod authors: declare your own items' power.** A mod's item the power scale can't rate (one that does something when used, or a material) was held back from every loot rule and kit until the server owner approved it. Now `sidecars/power/` can give its zone, and its points if you like: `{ "format": "commanddeck.power", "format_version": "1.1", "items": { "My_Sheet": { "zone": 1 } } }`. A zone the scale doesn't have, or points below 0, are refused and named in `/deck content`. A mod speaks only of its own items: those in its asset pack, and in any second pack it registers and names `<mod id>/<name>`.

## 1.4.3 (2026-12-12)

Tested on Hytale server 0.8.1.

- **Works with Hytale 0.8.1 (Update 8),** and no longer with 0.7.7. CommandDeck 1.4.2 doesn't start on 0.8.1.

## 1.4.2 (2026-12-05)

Tested on Hytale server 0.7.7.

- **Fixed: typing in the window could disconnect you** if another mod's window opened about a third of a second later.
- **Fixed: the line shown as "exactly the line that is sent" could be out of date** when you typed in a field and then quickly in the search box. Run always sent what you had typed.
- The message for a line with a comma right beside a bracket now says so.
- **One loader for every mod's content:** mods can ship kits, quests, effects, loot rules, bonuses and command sidecars as data files, and a mod can be nothing but data.
  - **`/deck content`** (operators) shows what loaded, what didn't and why. `/deck content <format> [<mod>]` lists each entry, and `/deck content reload` reads it all again.
  - **Your own content and changes** go in the new folder `ecosystem/`, beside `mods/`: `default/` for your own, `overrides/` to replace or turn off any mod's. The README says how.
  - Loot and bonus rules can now come from mods' files too, not only from your `loot/` and `bonus/` folders.
- **Loot rules:**
  - **Changed: where an area's zone can't be told** (some portal worlds, for example), what rules add is now held back instead of let through. Approve the item in `LootApprovedItems`, or set `LootPowerOptIn`, to let it drop. What the game drops is untouched.
  - **Changed: a costume or a decoration a rule adds is never held back.** When the game shows that an item has no damage, stats, effects or tool use, and no recipe takes it, it counts as worth nothing.
  - **Changed: a list of drops that another mod made itself** and hands out through CommandDeck is now held to what the area allows, like anything a rule adds.
  - **Fixed: rules now apply when the game's own roll gives nothing.** An item added to a mob or plant that often drops nothing only ever appeared beside its other drops.
  - **Fixed: a misspelt item or drop list** in a rule is now named in the log at start, on `/deck reload` and when a mod registers the rule. The rule does nothing until it's right. Before, a misspelt swap took the drop away.
- **For mod authors:**
  - **The content loader** (`hledjolf.loader.api` 1.0, `Loader.lookup()`): register a format and get its entries from every installed mod, checked, with ids, overrides and references between mods worked out. `ContentId` is a command argument for them.
  - `core.loot_dropped` is raised for every roll, also one that gave nothing. Its `source` now has the block's `route` and `state`.
  - Its `list` is the list the game really rolled: the block's own list for the tool (gravel with a pickaxe), or none for a block a player placed that drops itself.
  - `odds` also covers what a block drops without a drop list (stone, ore).
  - **Loot 1.1:** `revision()` goes up when anything moves `odds` without moving their fingerprint. `roll` of a list your mod registered gives only what the zone's Hard band allows, what the operator approved, and cosmetic items. Give it a place, or only those last two come.
  - **Power 1.1:** `zoneReference(zone)` and `trivializingAmount(itemId)`. A material counts as its zone's reference less one item grade step for one unit, and rises with the amount to one tier up, so one to three copper bars fit a zone 1 errand, and four don't. Before, any amount counted as the zone's reference. For an item needed fewer than 20 times for anything (sticks, an emerald), a stack rises only to its own zone's reference, so ten sticks fit a zone 1 gift and an emerald is more than an errand. A mod can say which of its items aren't for show because their use is in its code (a lockpick): `sidecars/power/`, format `commanddeck.power`, `"for_show": false`. Such an item is never counted as cosmetic, so the operator approves it. Items the game shows have no stats are rated 0 and flagged `cosmetic`.
  - **Events 1.1:** `heard(type)` says whether anything listens, so you can skip building an event nobody gets. Ask at every emit. An event now goes to whoever was subscribed when it was emitted, not when it's delivered at the end of the tick.

## 1.4.1 (2026-12-01)

Tested on Hytale server 0.7.7.

- **Loot rules:** server owners can change what drops with rule files in `loot/`: let an item drop only while a condition holds, scale it, add to it, or swap an item or a whole drop list. Rules apply to blocks broken (mining, harvesting, tool use), mobs killed and chests generated. Drops from collapsing trees and farming harvests stay as the game makes them.
- **Bonuses:** server owners can give players bonuses with rule files in `bonus/`. `/deck bonus <player> <kind>` (operators) shows a player's bonus right now, with every contribution, whether it counted, the sum and the value. `/deck bonus kinds` lists the kinds.
- **New settings:**
  - `LootQuantityCap` (1.0) and `LootExtraRollCap` (1.0): how far drop bonuses can go;
  - `LootPowerOptIn` (off) and `LootApprovedItems`: what happens to an added item that is stronger than the area allows, or that the power scale can't rate;
  - `BonusCaps`: the most each kind of bonus can reach;
  - `DeedsVanilla` (on): tell other mods about kills by players.
- **For mod authors:**
  - **Loot rules** (`hledjolf.loot.api` 1.0, `Loot.lookup()`): gate, scale, add and swap rules on any drop, your own drop lists, `roll` to roll one with every rule applied, `odds` for a player's exact odds with a fingerprint of the rules behind them, and the `core.loot_dropped` event for every final drop.
  - **Bonuses** (`hledjolf.bonus.api` 1.0, `Bonuses.lookup()`): register a kind of bonus your mod reads, or add to any kind with a rule or a provider. Groups keep the same bonus from stacking; one curve and a cap keep the total in bounds.
  - Kills by players are `core.deed` events of kind `hytale:kill`.
  - An event can now be emitted from any thread. It's still delivered on its world's thread, in order.
  - A block asked about off the world thread now says so, instead of reading as unloaded.

## 1.4.0 (2026-11-29)

Tested on Hytale server 0.7.7.

- **`/deck events` (operators):** lists the event types other mods use, their subscriptions (slowest first) and the server's watches. `/deck events watch <pattern>` prints matching events in your chat as they happen, until `/deck events watch off`. `/deck events resume <mod>` brings back a listener that was suspended for being too slow.
- **Background work can't stall anymore.** One mod's long calculation that crashes, runs out of memory or runs for more than a minute fails only its own job; the other mods' jobs carry on. `/deck work` says when a worker thread had to be replaced.
- **New settings:**
  - `WorkComputeLimitSeconds` (default 60);
  - `NearCheckTicks` (5), `NearMaxWatches` (20000) and `NearMaxWatchesPerMod` (10000);
  - `BlockIndexKb` (16384) and `BlockIndexRebuildTicks` (20);
  - `EventQueueMax` (4096) and `EventBudgetMs` (2).
- **Named block selectors from files:** server owners can name their own selectors in `selectors/`. They're read at start and on `/deck reload`.
- **For mod authors:**
  - **Blocks** in the condition library (now 1.2).
    - A block selector names "these blocks" by id, Hytale's own groups, state, rotation, region and conditions.
    - Two new conditions: `near` (a point, a place, or blocks a selector matches) and `block` (the block at a spot is in a given state or turn).
    - Places, which another mod resolves.
    - Near watches and block watches report changes as events.
    - `find` searches a region for blocks.
  - **An event bus** (`hledjolf.events.api` 1.0, `Events.lookup()`). Register event types, emit them and subscribe. Events are delivered at the end of the tick, on the world's thread.
  - **The shared deed record**, `core.deed`: one event for "a character did something meaningful", for every mod to emit and listen to.
  - The work slicer is now at 1.1.

## 1.3.1 (2026-11-19)

Tested on Hytale server 0.7.7.

- **`/deck blank`:** sends you lots of blank lines, to push the chat out of view, for a clean screenshot for example. Hytale has no way to clear chat, so scrolling up still shows it.

## 1.3.0 (2026-11-14)

Tested on Hytale server 0.7.7.

- **More conditions:** the game mode, how you're moving (sprinting, gliding, swimming, crouching, in the air, on the ground, climbing and more), how long since you last fought, whether you're alive, how many players are online, whether you have a permission, and the light where you stand. Zones can be asked by kind: any cave, any dungeon.
- **Hytale's own conditions:** game flags, reputation with a group, the moon's phase, and the memories you've recorded.
- **Conditions about any creature,** not only players. A check that only makes sense for players (game mode, permissions, reputation, memories) is "unknown" for a creature.
- **`/deck work` (operators):** lists other mods' long jobs, with their progress, time used and longest step, and pauses, resumes or stops them.
- **New settings for those jobs:** `WorkBudgetMs` (default 4), `WorkBudgetMinMs` (0.5), `WorkMaxJobs` (64), `WorkMaxJobsPerOwner` (16), `WorkWorkerThreads` (1), `WorkWorkerQueue` (8) and `WorkStrict` (off, for testing).
- **For mod authors:** two more shared libraries ship inside the jar.
  - **The work slicer** (`hledjolf.work.api` 1.0) runs long jobs on the game's thread a slice at a time, inside a shared budget per tick, so the server keeps its tick rate. Pure arithmetic over copied data can run on worker threads instead.
  - **Power ratings** (`hledjolf.power.api` 1.0) rate items, effects and rewards on Game Tactics Analysis's power scale. Every installed item, other mods' included, is rated from the game's own data when the server starts and on `/deck reload`, in well under a tenth of a second.
  - The condition library is now at 1.1.

## 1.2.0 (2026-11-06)

Tested on Hytale server 0.7.6.

- **Loops on a condition (macro format 1.2):** a `while` step repeats while its condition holds, an `until` step until it does, each with its own `max_iterations` (at most `MaxIterations`). The condition is checked before each pass. A condition the game can't answer stops the run with "couldn't be answered", naming the check, instead of guessing.
- **Conditions:** your health or another stat, how many of an item you carry, the item in your hand or what you wear, the time of day and night, the weather, the zone, a distance or an area, whether a player is online, standing in or near water or another fluid, and creatures nearby (hostile, passive or players). Combine them with all of, any of and not. Item, weather and fluid groups come from the game's own tags.
- **Calling another macro (macro format 1.2):** a `call` step runs another macro or preset by its reference, as if its steps were written there. A call that leads back to itself is refused (`cycle`), and a run may hold at most `MaxNodes` steps once calls are filled in.
- **The editor** has + Loop (repeat, while or until) with its checks as forms, and + Call. A check's problems show under it before you save. Here fills a position with where you stand.
- **`heal` preset:** fills the target's health and stamina, after checking they're alive. It needs the new `commanddeck.heal` permission.
- **`/deck alive <player>`:** fails unless that player is online and alive, so a macro stops there.
- **A `/deck run` that can't start now fails as a command**, so a macro or another mod sending it sees the refusal.
- **New settings:** `MaxNodes` (default 10000) and `ConditionBudgetMs` (default 2), the time one condition check may take before it counts as unanswered.
- **Server condition registries:** files in `mods/Hledjolf_CommandDeck/registries/` add item, weather and fluid groups of your own.
- **For mod authors:** the shared condition library (`hledjolf.conditions.api` 1.0) ships inside the jar. Your mod can ask it the same conditions, or register condition types of its own, which the editor then offers. Integration API 1.2 adds the refusal codes `cycle` and `game_setting`.

## 1.1.0 (2026-10-30)

- **Run for another player (integration API 1.1):** another mod can name a target for a run, and `{target}` is filled with that player's name. The commands still run as the player who pressed the button, with their own permissions. Naming someone else needs the new `commanddeck.run_others` permission; a target who isn't online, or who leaves during the run, stops it. The confirmation covers the target, and `runs.log` records it.
- **List what a player can run (integration API 1.1):** `Deck.macros(presser, category)` returns a player's own macros, the server's macros and the presets, in the order `/deck run` looks them up, so other mods can build their own buttons.
- **Preset permissions (command sidecar 1.1):** a preset can name a `permission` node. Players without it don't see the preset in the window or `/deck list`, and running it is refused. A copy saved with "Save as mine" keeps the check, and the editor can't remove it.
- **Scoped macro references (integration API 1.1):** `player:<id>`, `server:<id>` and `preset:<mod id>/<id>` each name exactly one macro, wherever ids collide. `/deck run` takes them too, and `Deck.macros` gives each macro its reference. The window's Run button now runs exactly the macro that's open, even when another shares its id.
- **Permission hint in the preview (integration API 1.1):** each previewed line says whether the presser has the game's permission for its command, so another mod can grey out what a player can't fully run. It's only a hint; the game still decides.
- **`Deck.macros` says what will ask first:** a macro is marked when running it will ask for confirmation (its own setting, a step marked "ask first", or a command a sidecar marks).
- **Categories for your own and the server's macros** (macro format 1.1): a new Category field in the editor.
- **The console has its own run limit:** setting `MaxRunningForConsole` (default 4), so mods acting for the server don't block each other.
- **`{look}`:** the id of the block in your crosshair, within 10 blocks. Nothing in reach: the step isn't sent.
- **Your own macros that need a permission you don't have** are shown, marked with it, and can be deleted, but not run or changed.
- **Sidecars:** a mistake in one command or preset now skips only that entry, with a warning in the server log, instead of the whole sidecar.
- **The list is in blocks, each in alphabetical order.** Commands are grouped under Favorites, No permission, and their description level. Macros and presets are grouped by category, headings in alphabetical order, with "Other" last for those without one. The buttons show just the name, and a name too long for one line wraps onto the next instead of being cut off.
- **Whole numbers beyond ±9,007,199,254,740,992** in a macro or sidecar are refused, naming the field, instead of being read approximately.
- Condition loops and calling other macros are now planned for 1.2; a macro that uses them is refused with "needs CommandDeck 1.2".

## 1.0.0 (2026-10-24) – first release

Tested on Hytale server 0.7.4.

- **Command browser** (`/deck`): every registered command, vanilla or from a mod, with search, categories and filters (favorites, the ones you have permission for, and each description level).
- **Three description levels:** typed (one field per argument, from the game), described (a mod's sidecar adds labels, help, ranges and examples) and raw (the help text and a free-text field with a history).
- **The exact command line is always shown** before you run it. Escaping is done for you; a value that can't be sent is marked, never changed.
- **Placeholders:** `{self}`, `{target}`, `{x} {y} {z}` and `{look}`.
- **Favorites:** star commands and filter the list to them.
- **Macros:** build them in the window from command, sequence, repeat and wait steps; your own macros, the server's shared macros, and presets that mods ship.
- **Runs tab** with a Stop button for every run.
- **Safety:** one step per tick by default; operator limits on repeats, nesting, run time, steps per tick and runs per player; commands always run with the presser's permissions; dangerous commands and marked macros ask first; every run is logged to `runs.log`.
- **Commands:** `/deck run`, `/deck list`, `/deck stop` (and `stop all` for operators), `/deck confirm`, `/deck reload`, `/deck help`.
- **Permissions:** `commanddeck.use`, `commanddeck.macros.edit`, `commanddeck.operator`. In singleplayer everyone may use it by default.
- **Settings** in `config.json`, or in Mod Settings Manager's window if it's installed; every change applies without a restart.
- **For mod authors:** the command sidecar format (`commanddeck/commands.json`) with a JSON schema and an example, and an integration API for running commands and macros from another mod.
