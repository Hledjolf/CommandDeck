# CommandDeck

**An in-game command browser and macro builder for Hytale.** Type `/deck`, pick any command (vanilla or from a mod), fill in its form, and press Run. Save favorites, and chain commands into macros with repeats and waits.

Every button shows the exact command line it runs, so the window teaches the commands instead of hiding them.

Status: **1.4.7**. Tested on Hytale server **0.8.3** (Update 8); it runs on 0.8.2 and 0.8.1 too.

## What it does

- **Command browser.** Every registered command is listed, with search and categories. Each command has one of three description levels:
  - **typed:** the game lists its arguments and their types, so the form has one field per argument;
  - **described:** a mod's sidecar file adds labels, help text, ranges and examples;
  - **raw:** the game gives only a name and help text, so the form shows the help and one free-text field, with a history.
- **A preview of the exact line**, always visible. Escaping is done for you. If a value can't be sent through the game's command parser at all, the form marks the characters and says so; it never changes your value to fit.
- **Placeholders:** `{self}`, `{target}`, `{x} {y} {z}` and `{look}`, filled in when the command runs.
- **Favorites.** Star a command, and filter the list to your favorites.
- **Macros.** Build them in the Macros tab from four kinds of steps: a command, a sequence, a repeat (N times) and a wait (ticks or seconds). Each player has their own macros; the server can have shared ones, and mods can ship ready-made presets.
- **Runs tab.** Every run going now, with a Stop button.
- **Loot rules and bonuses** (from 1.4.1). Server owners can change what drops with rule files in `loot/` (let an item drop only while a condition holds, scale it, add to it or swap it), and give players bonuses with files in `bonus/`. Other mods do the same through CommandDeck, so their drop changes and bonuses add up in one place instead of overwriting each other.
- **One loader for every mod's content** (from 1.4.2). Mods can ship kits, quests, effects, loot rules and bonuses as data files, and a data-only mod needs no code at all. `/deck content` shows what loaded, what didn't and why. You can replace or turn off any entry of any mod, or add your own, in one folder (see [Content](#content)).

## Safety

- **A run never freezes the game.** One step per tick by default, on the server's scheduler.
- **Limits.** The server owner sets the most repeats, the deepest nesting, the longest run time, the steps per tick and the runs per player. A macro that breaks a limit is refused or stopped, with the reason.
- **Stop always works:** the Stop button, `/deck stop`, and `/deck stop all` for operators. Commands already sent are not undone.
- **Your permissions, never the author's.** Every command runs as the player who pressed the button, and the game checks it as usual. If the game refuses a step, the run stops there.
- **Dangerous commands ask first.** A command marked "confirm" or "can damage your save", or a macro marked "Ask before running", shows a confirmation every time, inside macros too.
- **Everything is logged** to `runs.log` in CommandDeck's data folder: who ran what, and when.

## Install

1. Put `CommandDeck-1.4.7.jar` in your server's `mods` folder (singleplayer: `%APPDATA%\Hytale\UserData\Mods\`).
2. Nothing else is needed.
3. Type `/deck`.

## Commands and permissions

| Command | What it does |
| --- | --- |
| `/deck` | Opens the window |
| `/deck run <id>` | Runs one of your macros, a server macro or a preset; `player:`, `server:` or `preset:<mod id>/` picks one when ids collide |
| `/deck confirm` | Runs what's waiting for your confirmation (within 60 seconds) |
| `/deck stop` | Stops your runs |
| `/deck stop all` | Stops everyone's runs (operators) |
| `/deck list` | Lists what you can run, and your runs |
| `/deck reload` | Reads the sidecars, macros and settings again (operators) |
| `/deck blank` | Sends you lots of blank lines, to push the chat out of view (Hytale can't clear it; scroll up to see it again) |
| `/deck alive <player>` | Fails unless that player is online and alive, so a macro stops there |
| `/deck work` | Lists other mods' long jobs; `pause`, `resume` or `stop <id>`, or `stop all <mod>` (operators) |
| `/deck events` | Lists event types, subscriptions and watches; `watch <pattern>` or `watch off` prints events in your chat; `resume <mod>` restores a suspended listener (operators) |
| `/deck bonus <player> <kind> [key=value ...]` | A player's bonus of that kind right now: every contribution, whether it counted, the sum and the value (operators). `/deck bonus kinds` lists the kinds |
| `/deck content` | What every mod's content came to, per format and mod, and what's wrong with it; `<format> [<mod>]` lists each entry; `reload` reads it all again (operators) |
| `/deck help` | Shows this list |

`/deck` works from the server console too, apart from opening the window.

**Permissions:**

- `commanddeck.use`: use CommandDeck on a server. In singleplayer everyone may use it by default (see the settings).
- `commanddeck.macros.edit`: save your own macros. Operators may always.
- `commanddeck.operator`: `/deck stop all`, `/deck reload`, `/deck work`, `/deck events`, `/deck bonus` and `/deck content`. The singleplayer world's owner and the console have it.
- `commanddeck.run_others` (from 1.1.0): lets another mod run a macro *for* another player, filling `{target}` with their name (Generous Operator's gifts). The commands still run with your own permissions.
- `commanddeck.heal` (from 1.2.0): the `heal` preset, which fills the target's health and stamina after checking they're alive.

CommandDeck never grants a command: the game still checks every command as the player who runs it.

## Settings

The settings are in `mods/Hledjolf_CommandDeck/config.json`. With [Mod Settings Manager](https://github.com/Hledjolf/ModSettingsManager) installed (optional), operators can change them from `/modsettings`, with labels and ranges, and every change applies without a restart.

| Setting | Default | What it does |
| --- | --- | --- |
| `Enabled` | true | Off: no new run starts. Runs already going keep going. |
| `EveryoneInSingleplayer` | true | In singleplayer, every player may use CommandDeck and save macros. |
| `MaxIterations` | 100 | The highest count a repeat may have (1 to 100000). |
| `MaxDepth` | 8 | How many repeats and groups may sit inside each other (1 to 64). |
| `MaxRuntimeSeconds` | 300 | A run that takes longer stops before its next step. |
| `StepsPerTick` | 1 | How many commands one run may send in a tick. |
| `MaxRunningPerPlayer` | 1 | How many runs one player may have going at once. |
| `MaxRunningForConsole` | 4 | How many runs the server console may have going at once. Other mods use the console to act for the server. |
| `PlainSender` | false | Send through the server's own handler. Refusals and replies can't be seen then, so every step is marked uncertain. Only for a mod whose commands misbehave. |
| `CommandTimeoutSeconds` | 10 | A command that hasn't finished after this long counts as sent (uncertain), and the run moves on. |
| `MaxNodes` | 10000 | How many steps a run may hold once the macros it calls are filled in (100 to 1000000). |
| `ConditionBudgetMs` | 2 | How long one condition check may take (1 to 50 ms). A slower one counts as unanswered, and the run stops. |
| `WorkBudgetMs` | 4 | The most time other mods' long jobs may take together in one tick of one world (a tick is 33 ms). |
| `WorkBudgetMinMs` | 0.5 | When the server falls behind, the jobs' time is halved each late tick, down to this. |
| `WorkMaxJobs` | 64 | How many jobs may wait or run at once, from every mod together. |
| `WorkMaxJobsPerOwner` | 16 | The same, per mod. |
| `WorkWorkerThreads` | 1 | Threads that do jobs' arithmetic away from the game, at low priority (0 to 4). Each can take a CPU core. |
| `WorkWorkerQueue` | 8 | How many pieces of that arithmetic may wait at once. |
| `WorkStrict` | false | For mod authors' test servers: a job whose steps keep running past their time fails. Leave it off. |
| `WorkComputeLimitSeconds` | 60 | The longest one piece of a job's arithmetic may run on a worker thread before the job fails (5 to 600). |
| `NearCheckTicks` | 5 | How often other mods' "near" and block watches are checked, in ticks (1 to 30). |
| `NearMaxWatches` | 20000 | How many watches every mod together may have. |
| `NearMaxWatchesPerMod` | 10000 | The same, per mod. |
| `BlockIndexKb` | 16384 | Memory for the index of blocks that watches and `near` look for, in KB. |
| `BlockIndexRebuildTicks` | 20 | A part of the world that keeps changing (flowing water, fire) is re-indexed at most this often. |
| `EventQueueMax` | 4096 | How many events may wait for delivery in one world. |
| `EventBudgetMs` | 2 | The most time events may take to deliver in one tick of one world; the rest wait for the next. |
| `LootQuantityCap` | 1.0 | Bonuses to how many items drop add up, then level off toward this: 1.0 is at most twice as many. 0 turns them off. |
| `LootExtraRollCap` | 1.0 | Bonuses that roll a drop again add up, then level off toward this many extra rolls on average. 0 turns them off. |
| `LootPowerOptIn` | false | Off: an item a rule adds that is stronger than the area allows, or that the power scale can't rate, is held back, and so is any added item where the area's zone can't be told (some portal worlds). What another mod's own drop list gives is checked the same way. Costumes and decorations, which do nothing, are never held back. On: everything drops. |
| `LootApprovedItems` | (none) | Item ids, separated by commas, that a rule may add whatever the power check says: for other mods' items the scale can't rate yet. |
| `PowerDeclarationsTrusted` | false | Off: a mod can't declare its own item weaker than the power scale rates it. On: what mods declare about their items counts as written. (From 1.4.7. `LootPowerOptIn` did this in 1.4.6, so a server that has it on gets this one turned on too, once, at the first start of 1.4.7.) |
| `BonusCaps` | (none) | The most a kind of bonus can reach, as `kind=cap` pairs separated by commas. 0 turns that bonus off. Drop bonuses use the two loot caps above. |
| `DeedsVanilla` | true | Tells other mods (skills, factions, chronicles) when a player kills a creature or another player. |

Saved data lives next to it: `macros/server/` (the server's macros), `macros/players/<uuid>/` (each player's), `prefs/` (favorites and history), `sidecars/` (the owner's sidecar overrides), `registries/` (your own item, weather, fluid and block groups for conditions), `selectors/` (your own named block selectors, `server:<name>`), `loot/` (your own loot rules, from 1.4.1), `bonus/` (your own bonus rules, from 1.4.1) and `runs.log`.

## Compatibility

- Hytale server **0.8.3**, **0.8.2** and **0.8.1** (Update 8). For 0.7.7, use CommandDeck 1.4.2.
- Dedicated servers and singleplayer.
- One jar, no dependencies.
- Macro steps: command, sequence, repeat, wait, while, until and call (macro format 1.2).

## Content

From 1.4.2, mods that use CommandDeck's content loader ship their content as JSON files under `sidecars/<format>/`, and CommandDeck finds them, checks them and hands them to the mod that reads them. Content has an id, `<mod>/<name>`: `Hledjolf:CalendarSeasons/easter_kit`. `/deck content` lists the formats your mods read.

The folder `ecosystem/`, beside your server's `mods/`, is yours:

- **`ecosystem/default/sidecars/<format>/`** holds your own content, in the same form as a mod's. Its ids are `default/<name>`.
- **`ecosystem/overrides/<mod>/`** changes a mod's content without touching the mod. The folder is the mod's id with `_` for `:`, and the file can have any name:

```json
{ "format": "hledjolf.loader.overrides", "format_version": "1.0",
  "overrides": [
    { "of": "generousoperator.catalog", "id": "Hledjolf:CalendarSeasons/easter_kit", "based_on": "1.2.0", "disabled": true },
    { "of": "hledjolf.loot.rules", "id": "SomeMod:Pack/gift", "based_on": "1.0.0",
      "content": { "kind": "add", "sources": { "lists": ["hytale:Drop_Chicken"] }, "item": "hytale:Ingredient_Fibre" } } ] }
```

`content` is the whole entry, as you want it. `based_on` is the mod's version you changed it from: when the mod is updated, your override still applies, and the log says it may be out of date. Changes are read at start and on `/deck content reload`.

## For mod authors

Your mod's commands show up in CommandDeck as they are. To make them better, ship a **command sidecar**: `commanddeck/commands.json` inside your jar. It adds labels, descriptions, argument types and ranges, examples, categories, a danger flag (`confirm` or `save_risk`), and preset macros that appear as buttons. When CommandDeck isn't installed, nothing reads it, so it costs your mod nothing.

From 1.1.0, a preset can carry a `permission` node: players without it don't see the preset and can't run it, and a copy they save keeps the check. A mistake in one command or preset of a sidecar skips only that entry, with a warning in the server log, instead of the whole file.

The format, its JSON schema and a complete example are in [`template/`](template/README.md). Server owners can override a mod's sidecar with their own file in `mods/Hledjolf_CommandDeck/sidecars/`.

Other mods can also run command lines and macros through CommandDeck's integration API (`commanddeck.api.Deck`), with the same rules as a button press. API 1.1 (CommandDeck 1.1.0) adds a run's target (`{target}`) and `macros(presser, category)`, which lists what a player can run so your mod can build its own buttons. Check `apiVersion()` before using them. API 1.2 (CommandDeck 1.2.0) adds the refusal codes `cycle` (a `call` that leads back to itself) and `game_setting`.

CommandDeck 1.2.0 also carries the shared **condition library** (`hledjolf.conditions.api` 1.0). Your mod can ask it the same conditions macros use (`Conditions.lookup()`), or register condition types of its own; the macro editor then offers them, under your mod's name. Use it only when CommandDeck is installed: `lookup()` is null until CommandDeck has started.

CommandDeck 1.3.0 brings the condition library to 1.1: conditions about any creature, more shared conditions (game mode, movement, combat, light and others) and Hytale's own (`hytale.game_flag`, `hytale.reputation`, `hytale.moon_phase`, `hytale.memory`). It also carries two more shared libraries:
- **The work slicer** (`hledjolf.work.api` 1.0, `Work.lookup()`): submit a long job that touches the game, and it runs on its world's thread a slice at a time, inside a time budget per tick that every mod's jobs share. A step can hand pure arithmetic over data it has copied to a worker thread (`Step.compute`, after `slice.workerRoom()`). Operators see your jobs in `/deck work`.
- **Power ratings** (`hledjolf.power.api` 1.0, `Power.lookup()`): Game Tactics Analysis's power scale at run time. Rate items, effects and bundles, and check a reward against a budget.

CommandDeck 1.4.0 brings the condition library to 1.2 and the work slicer to 1.1.
- **Blocks.** A block selector names blocks by id, Hytale's own groups (`block_tag`), state, rotation, region and conditions. Use it in the new conditions `near` and `block`, or ask about one block with `matchesBlock`. Places are named spots another mod resolves (`registerPlaceSource`). Near watches and block watches (`watchNear`, `watchBlocks`) report enter, leave and change as events, and `find` searches a region.
- **The event bus** (`hledjolf.events.api` 1.0, `Events.lookup()`): register a type with a schema, emit, and subscribe to a type or a whole namespace. It includes `core.deed`, the shared record of a meaningful act.
- **Workers that fail:** a computation that throws or runs too long fails its own job, and the worker carries on.

CommandDeck 1.4.1 adds two shared libraries, and the events can now be emitted from any thread.
- **Loot rules** (`hledjolf.loot.api` 1.0, `Loot.lookup()`): change what drops without editing a drop table. A rule is a `gate` (an item drops only while a condition holds), a `scale` (more of it, or extra rolls, summed and capped), an `add` (an item or a roll of a list) or a `swap` (an item, or the list a source rolls). Rules apply to blocks broken, mobs killed and chests generated, in one fixed order, and what they add is checked against the power scale. Register your own drop lists (`registerList`) and roll them with every rule applied (`roll`). `odds(source, actor)` gives a player's exact odds with every rule applied, with a fingerprint of the rules behind them, and `core.loot_dropped` announces every final drop. Kills by players are `core.deed` events of kind `hytale:kill`.
- **Bonuses** (`hledjolf.bonus.api` 1.0, `Bonuses.lookup()`): one way for any mod to give a player a bonus. The mod that reads a bonus registers its kind; any mod adds to it with a rule (data) or a provider (code). Bonuses in one group don't stack: only the largest counts. The sum goes through one curve and a cap, and every answer says who gave what. Drop quantity and extra rolls are two such kinds, `core:loot_quantity` and `core:loot_extra_roll`, so a skill or a buff raises drops without a loot rule.

CommandDeck 1.4.2 adds a third, and brings loot, power and events to 1.1: `roll` of your own list is held to the area, the power scale has zone references and keeps small amounts within their own zone, and `heard(type)` says whether an event has listeners.
- **The content loader** (`hledjolf.loader.api` 1.0, `Loader.lookup()`): register your format in your `setup`, and get its entries from every installed mod, data-only ones too, with full ids, the server's overrides applied, references between mods checked (a missing mod's are dormant, a typo is refused), your own check run and, if you want, what they grant held to the power ratings. Nothing a file contains stops another's. A format that makes assets can have its content before the game loads them (`beforeAssets()`). `ContentId` is a command argument that takes an entry's short id and completes full ones. `write` puts an editor's change in the right place. Loot and bonus rules can ship this way: `sidecars/loot/` and `sidecars/bonus/` in your mod. So can your items that aren't for show: an item whose definition shows nothing counts as cosmetic, unless `sidecars/power/` says `"for_show": false` for it (format `commanddeck.power` 1.0), because its use is in your code. From 1.1 the same file can declare the zone of your own items the scale can't rate, and their points if you like (`"zone": 1`), so loot rules and kits hand them out without the server owner approving each one. Your own items are those in your mod's asset pack, and in any second pack your mod registers and names `<mod id>/<name>` (`Me:MyMod/Extras`).

CommandDeck 1.4.6 brings the condition library to 1.4 (API 1.3), and power and loot to 1.2.
- **Allies, enemies and noncombatants:** the shared conditions `allied`, `hostile` and `noncombatant` mean the same for every mod. Your mod can add what it knows with a relation source (`registerRelationSource`): who is allied with or hostile to whom, and which creatures are essential, such as your questgivers. A source can't make a noncombatant hostile.
- **Armor with penalties** is rated: armor that leaves a player weaker than bare gets 0 points in zone 1, flagged `penalty`. Armor with stats the scale doesn't count is rated from Health and Physical, flagged `partial`, and its reason names the rest (`partial:Stamina`).
- **`rollWithheld`** rolls like `roll`, and also says what the power check held back from the roll, and why.
- While `PowerDeclarationsTrusted` is off (in 1.4.6: `LootPowerOptIn`), a zone or points your mod declares can't rate your item lower than the scale does.

## License

MIT, copyright (c) 2026 Hledjolf. See [LICENSE](LICENSE). The sidecar format and its schema are MIT too.
