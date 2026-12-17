# JustEnoughResources [![Downloads](http://cf.way2muchnoise.eu/short_240630_downloads.svg)](https://minecraft.curseforge.com/projects/240630) [![Build Status](https://app.travis-ci.com/way2muchnoise/JustEnoughResources.svg?branch=master)](https://app.travis-ci.com/github/way2muchnoise/JustEnoughResources)

A rewrite of [NotEnoughResources](https://github.com/hilburn/NotEnoughResources) using [JustEnoughItems](https://github.com/mezz/JustEnoughItems)

If you want to generate custom ore graphs, I advise [RegionScanner](https://github.com/RundownRhino/RegionScanner).

---

## About this fork

This is an unofficial fork that ports Just Enough Resources (JER) to **Minecraft 26.4 on Fabric**. It also fixes the tabs that were blank on dedicated servers. JER is made by [way2muchnoise](https://github.com/way2muchnoise/JustEnoughResources), and all credit for the mod goes to them. This fork only adds to their work. Please report problems with this fork here, not upstream.

| | |
| --- | --- |
| Minecraft | 26.4 |
| Loader | Fabric (Loader 0.20.1 or newer, Fabric API) |
| Needs | [JEI](https://github.com/mezz/JustEnoughItems) for 26.4 on the client |
| Branch | [`26.4`](../../tree/26.4) |
| Version | `1.11.0+26.4portN` |

NeoForge isn't ported in this fork.

## What's changed

| Area | Before | In this fork |
| --- | --- | --- |
| Minecraft 26.4 | No 26.4 build | Fabric port to 26.4 |
| Ore graphs | Hand-typed vanilla numbers | Read from the world-gen data, so modded ores show too. Uniform and trapezoid heights are computed exactly. |
| Spawn tooltips | Dimension only | Biome names as well |
| Villager trades | Blank on dedicated servers | Read from the game's trade data, including the wandering trader |
| Mob drops and chest loot | Blank on dedicated servers | Read from the loot tables. Every `chests/` table becomes a dungeon entry, including modded chests and trial chambers. |
| Server sync | None | A server running this JER sends its loot tables, villager trades and ore world-gen to players at login, so datapack and KubeJS changes show up |

### More accurate ore graphs

Upstream JER drew the vanilla ore graphs from values typed into the code. That was a sensible approach for older world generation, but it meant the graphs had to be updated by hand whenever Minecraft changed its ore placement, and ores from other mods didn't appear unless those mods registered them.

This fork reads the ore placement from the game's own world-gen data instead:

- **Real placement numbers.** For every placed feature that generates ore, JER reads the number of veins per chunk, the rarity, the vein size and the height range from the data files, as the game does.
- **Exact height curves.** Uniform and trapezoid heights, which vanilla uses for its ores, are calculated exactly, using the same maths as the game's height providers. Any other height type is sampled a million times.
- **Where it spawns.** The dimension and biomes come from the biome data and the `is_overworld`, `is_nether` and `is_end` tags. An ore that only generates in some biomes shows those biome names in its tooltip.
- **Modded ores and drops.** Ores from mods and datapacks show up automatically. Their drops are read from each block's loot table.
- **The server's own data.** With JER on the server, the graphs come from the server's live world-gen, including datapack changes. A 173-mod server produced 63 ore entries this way.

The hand-typed values are still there as the last fallback.

### Where the data comes from

For loot, trades and ores, JER uses the first source that works:

1. **Singleplayer:** the integrated server's own data.
2. **Server sync:** the data a server running this JER sent at login. It is used as sent, even when empty, and never topped up from the jars.
3. **Jar scan:** the data files in the game jar and the mod jars on the client. Changes made only on the server, such as datapacks or KubeJS, aren't seen.
4. **Built-in fallback:** JER's original hand-typed values, or nothing.

The server doesn't need JER for players to join. JER only has to be on the server for step 2.

### Server sync details

- The data is sent once per player during login, as gzipped JSON. It is built once per data load and rebuilt after `/reload`.
- A vanilla server's bundle is about 75 KiB. A 173-mod server sent 57 KiB before ore data was added.
- The client treats received data as untrusted. Size and entry limits apply, and a malformed, oversized, older or wrong-version bundle is rejected as a whole and ignored.
- Disconnecting clears everything, so nothing carries over to the next server.
- The wire format has its own protocol version. Use the same JER build on the server and the client. If they differ, the client ignores the server's data and falls back to the jar scan.

## Installing

**Client:** put the JER jar in your `mods` folder, with Fabric API and JEI.

**Server (optional, for server sync):** put the same JER jar in the server's `mods` folder, with Fabric API. JEI isn't needed for server sync. The server only has to run JER, not show anything.

## Building

The standard Gradle build hasn't been updated for 26.4 yet. This fork is built by hand with [`buildkit/build.sh`](buildkit/build.sh), which needs JDK 25 and runs on Linux or Git Bash on Windows:

```sh
bash buildkit/build.sh <deps-dir> <repo-dir> <jdk>/bin <version>
```

`buildkit/` also has offline tests that run outside the game:

| Test | What it checks |
| --- | --- |
| `ScanTest` | Ore graphs read from the world-gen data |
| `TradeTest` | Villager trades read from the data files |
| `LootTest` | Loot tables read from the jars, with broken files skipped one by one |
| `SyncTest` | The server sync bundle round trip, plus malformed, oversized and stale bundles |

See [`buildkit/HANDOFF.md`](buildkit/HANDOFF.md) for the full notes.

## Status

Checked in game on a 173-mod Fabric server:

- Server sync of loot tables, villager trades and ore world-gen (ports 7 and 9)
- Vanilla mob drops and villager trades

Tested offline only, not yet checked in game:

- The treasure-map chest fix (port8)
- Ores read from the integrated server in singleplayer (port9)
- Running a server with JER but without JEI
- Modded mobs and chests
- Refreshing players who are already connected after `/reload`. Players get the new data when they next join.

Known limits: the cartographer's explorer-map trades don't appear, since previewing a map needs a real world. A loot table that uses a mod installed only on the server can't be shown on the client.

## Credits and licence

- **[way2muchnoise](https://github.com/way2muchnoise)** made JustEnoughResources. This fork keeps their licence and credit.
- JER is a rewrite of [NotEnoughResources](https://github.com/hilburn/NotEnoughResources) by hilburn.
- Fork changes by Thomas Graham, with help from Claude.

Licensed under the ["Don't Be a Jerk" non-commercial care-free license](LICENSE.md), the same as upstream.
