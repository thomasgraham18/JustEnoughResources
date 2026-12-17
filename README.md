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

- Server sync of loot tables and villager trades (port7)
- Vanilla mob drops and villager trades

Tested offline only, not yet checked in game:

- The treasure-map chest fix (port8)
- Ore sync, and ores read from the integrated server in singleplayer (port9)
- Running a server with JER but without JEI
- Modded mobs and chests
- Refreshing players who are already connected after `/reload`. Players get the new data when they next join.

## Credits and licence

- **[way2muchnoise](https://github.com/way2muchnoise)** made JustEnoughResources. This fork keeps their licence and credit.
- JER is a rewrite of [NotEnoughResources](https://github.com/hilburn/NotEnoughResources) by hilburn.
- Fork changes by Thomas Graham, with help from Claude.

Licensed under the ["Don't Be a Jerk" non-commercial care-free license](LICENSE.md), the same as upstream.
