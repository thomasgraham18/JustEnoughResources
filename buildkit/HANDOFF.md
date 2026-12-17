# JER 26.4 fork: handoff notes

## Villager trades fix (done in port5, needs an in-game check)
JER's villager tab was missing on dedicated servers: in 26.4 the `trade_set` and `villager_trade` registries
are not synced to clients (`Missing registry: minecraft:trade_set`). `VillagersHelper` now picks a
`TradeSource`:
1. the integrated server's registries in singleplayer, or the client's if it ever has `trade_set`;
2. otherwise the data files from `getDataRoots()` (game jar + every mod jar): `data/*/villager_trade`,
   `data/*/trade_set` and `data/*/tags/villager_trade` (tags merged across jars, `replace` honoured).
   Trades are decoded with `VillagerTrade.CODEC` through `RegistryOps` on the client's registryAccess; the
   trade set's `trades` field (tag, id or list) is resolved by hand, so no villager_trade registry is needed.
   `amount` is not needed by JER.
Wandering trader = every trade in trade sets named `*:wandering_trader/...` (the old `wandering_trader_` prefix
never matched 26.4's ids). `TradeList` now skips a single trade whose offer can't be built instead of dropping
the rest of the level. Failures log one line. `buildkit/TradeTest.java` checks it offline: 68 trade sets, all
393 vanilla trades. Offers can't be built offline (item components aren't bound), so check the tab in game.
Limit: trades added only by a server-side datapack are not seen on a dedicated server.

## Loot tables from the jars (port6, needs an in-game check)
On a dedicated server JER used to get `LootTable.EMPTY` for every table (upstream commented out the loader in
1.20.6), so mob drops and chest loot were blank. `LootTableHelper.getLootTableFetcher()` now picks: the integrated
server in singleplayer, else `LootTableScanner` over `getDataRoots()`, else empty. The scanner reads
`data/*/loot_table`, `data/*/predicate` and `data/*/item_modifier` and decodes them against `MappedRegistry`
registration lookups, so tables that refer to other tables or named predicates resolve (the game's own loader works
the same way). It runs once per client registryAccess. A broken file is skipped on its own and counted.
`getAllChestLootTablesResourceKeys()` now lists every `chests/...` table (58 vanilla, plus modded) and keeps the
hand-typed list only if nothing can be listed. Modded chests are named `ns:chests/...`; chests without a JER
translation (trial chambers etc.) show their raw id. `buildkit/LootTest.java`: all 1473 vanilla tables decode, and
broken JSON, codec errors and unknown items are skipped one by one.

## Server sync for loot and trades (port7, needs an in-game check)
Plan doc: "JER 26.4: server sync for loot and trades". With JER on the server too, the server sends its own loot
tables, predicates, item modifiers, villager trades and trade sets (ids already resolved) to JER clients during
login configuration, so server-only datapacks and KubeJS changes show up.
- `jeresources.sync.SyncSnapshot`: the data as gzipped JSON. `fromBytes` treats it as untrusted: 32 MiB compressed,
  256 MiB unpacked, 500k entries, every section checked; anything wrong rejects the whole bundle.
  `PROTOCOL` (1) is independent of the mod version.
- `SyncPayload`: protocol, generation, bytes. Registered with Fabric's `registerLarge` on
  `clientboundConfiguration`, so Fabric splits and joins big payloads (no chunk format of our own).
- `ServerSnapshots`: built once per data generation (keyed on `reloadableRegistries()`, so /reload makes a new
  one), the same bytes go to every player. Logs counts, KiB and ms. Entries that can't be encoded are left out and
  counted.
- `ClientSnapshot`: keeps the newest valid bundle; invalid, wrong-protocol or older ones never replace it.
  Cleared on disconnect (configuration and play), together with `LootTableHelper`'s cache.
- `jeresources.fabric.JEResourcesServer` (new `main` entrypoint) has no client or JEI classes. It skips the
  singleplayer owner (who reads the integrated server directly) but sends to LAN guests.
- Order of sources, loot and trades alike: integrated server, then the server's bundle (authoritative even when
  empty or partly undecodable, never topped up from the jars), then the jar scan, then nothing.
- JEI starts on the recipe sync in the play phase, after configuration, so the bundle is always in before JER reads
  it. The bundle is unpacked on the thread Fabric hands it to; it takes milliseconds for vanilla.
- `buildkit/SyncTest.java`: vanilla round trip (1473 tables, 68 trade sets, 393 trades, 47 KiB) matches the jar
  scan, plus the failure cases (empty, partial failures, malformed gzip/JSON, nesting, oversized, bomb, too many
  entries, wrong protocol, older generation, disconnect). Offline the trade_set registry can't bind its tags, so the
  test feeds trade sets resolved from the files; reading them from a live registry is an in-game check.
- Not yet: refreshing a connected client after /reload (step 4 of the plan).

## Ore spawns through the same sources (port9, needs an in-game check)
Protocol 2 adds world-gen to the bundle: placed features and features (game codecs), each biome as
`{"features": [[placed feature ids]...]}` (only what the scanner reads, not whole biomes), and the members of
`minecraft:is_overworld/is_nether/is_end` and `c:ores`. `WorldGenScanner` now takes an `Inputs` record
(`readDataRoots` for the jars, `fromServerData` for a server), so one scanner serves every source. Ore drops for
modded ores come from the bundle's `blocks/` loot tables.
`MinecraftCompat.registerOres()` order: integrated server in singleplayer (new: its registries, so datapacks count),
then the server's bundle (authoritative, no hard-coded top-up), then the jar files, then the hand-typed values.
`SyncTest`: 41 of 41 vanilla ores from the bundle match the jar scan exactly (blocks, every Y value, dimension,
biomes); the vanilla bundle is now 75 KiB. ScanTest output is unchanged. Offline, biome tags can't be bound
either, so the test feeds them from the files.

## Bigger picture
Thomas runs a modded **Fabric 26.4** server for friends (`C:\Games\mc`, Prism on the client side) and
ports mods that haven't been updated to 26.4 yet. JER was missing for 26.4, so we forked it, ported it
and improved it. Other work from the same sessions: a small Paxels mod (separate project, already done).

## What this is
A fork of Just Enough Resources (way2muchnoise) ported to **Minecraft 26.4, Fabric only**, for Thomas's
modded server with friends. The fork is `github.com/thomasgraham18/JustEnoughResources`, branch **`26.4`**,
cloned locally at `X:\Repos\JustEnoughResources`. Never open pull requests to way2muchnoise.

Licence: "Don't Be a Jerk" non-commercial. Keep LICENSE.md, credit way2muchnoise, no monetisation.

## Commits on `26.4` (on top of upstream 26.3 `28890c0`)
1. **[26.4] Port Fabric to Minecraft 26.4.** Five API fixes:
   - `EntityPortraitWidget.extractEntityInInventoryFollowsMouse` replaces the old InventoryScreen helper
   - `GuiPipeline.TEXTURED` replaces `RenderPipelines.GUI_TEXTURED`
   - `MouseHandler.getScaledXPos`
   - `Math.clamp` replaces the removed `Mth.clamp(float)`
   - `ClientLevel` constructor lost `isDebug`/`seed`

   Also bumped deps (Fabric API 0.169.3+26.4, JEI 32.5.0.10, Cloth 26.4.173, ModMenu 22.0.0-rc.1) and dropped
   NeoForge from the build (the folder still exists).
2. **Read ore distributions from world-gen data.** `Common/.../compatibility/minecraft/WorldGenScanner.java`
   reads placed/configured features, biomes and the biome tags `is_overworld`/`is_nether`/`is_end` from the
   game jar and every mod jar (Fabric `getDataRoots()` in the platform helper). It builds the ore graphs from
   that data and falls back to the old hand-typed values (`registerHardcodedOres`) if nothing is found.
   It picks up 26.4's Ice Caves ores (`sequence` features). Vanilla drops come from a map in
   MinecraftCompat; modded drops come from the block loot-table JSON.
3. **Compute uniform/trapezoid heights exactly.** Matches `TrapezoidHeight.sample`: min + U[0,l] + U[0,k].
   Other height types are still sampled (1M samples).
4. **Show biome names in spawn tooltips.** `BiomeRestriction` keeps biome IDs, `BiomeHelper` caches its
   lookup, and there's a new plain-list `BiomeRestriction(Collection<ResourceKey<Biome>>)` constructor
   (the varargs one intersects).

Commit convention: author Thomas Graham `<90620889+thomasgraham18@users.noreply.github.com>` (already set
in this repo's git config) plus trailer `Co-authored-by: Claude <noreply@anthropic.com>`. Separate commits
per change.

## Building (no Gradle)
The Claude workspace can't reach maven.fabricmc.net or Mojang, so the jar is built by hand with
`buildkit/build.sh`. Minecraft 26.x is unobfuscated, so no remapping is needed.
- Dependencies are in `C:\Users\thomas\Downloads\jeir-por`:
  - `jer-deps-for-claude.tgz` (Prism `libraries/` plus the Fabric API, JEI, Cloth Config and Mod Menu jars)
  - `OpenJDK25U-jdk_x64_linux_hotspot_25.0.5.1_2.tar.gz`
- build.sh also runs on Windows in Git Bash with the installed Temurin 25 (it switches to `;` and C:\\ paths).
  Extract `jer-deps-for-claude.tgz` to a scratch folder and pass that as `<deps-dir>`.
- Stage both into the workspace, extract the deps into a folder and the JDK somewhere, then run:
  `bash buildkit/build.sh <deps-dir> <repo-dir> <jdk>/bin <version>`
- `Widen.java` applies JER's access widener and the dependencies' transitive class tweakers to the MC jar
  so plain javac compiles. `jb-annotations-stub-src` holds compile-only stubs for `@NotNull` and `@Nullable`.
- `ScanTest.java` and `Plot.java` run `WorldGenScanner.collect()` outside the game (after
  `Bootstrap.bootStrap()`) to check the ore output. ItemStacks can't be created outside the game, which is
  why `collect()` returns `FoundOre` records.
- Deliver jars to `Downloads\jeir-por` and name them `...-portN.jar`. The latest is
  `JustEnoughResources-Fabric-26.4-1.11.0-port9.jar` (version `1.11.0+26.4port.9`; from port8 on the version
  is SemVer with build metadata, since Fabric Loader warned about `.local-`).
- The Gradle build (`gradlew build`) has never been run. Architectury Loom 1.17 may need bumping for 26.4.

## Open items
- Villager trades tab: fixed in port5, Thomas to check it on his server.
- Mob drops and chest loot on servers: port6 reads them from the jars; Thomas to check.
- Server sync (port7): works on Thomas's server (1946 tables, 73 trade sets, 57 KiB, built in 167 ms; client decoded
  1941). port8 fixes the 5 that failed: exploration-map chests (shipwreck_map, underwater_ruin_*,
  abandoned_camp_*) name structures, and worldgen/structure never reaches the client. Not checked yet: a modded
  mob and chest, and a server without JEI.
- Ore spawn sync (port9): Thomas to check the ore tab on his server and in singleplayer.
- The GitHub release has to be made by hand (the API refuses it here). Use tag `v1.11.0-26.4-fork.1`, target
  `26.4`, the notes in `Downloads\jeir-por\release-notes.md`, and the port4 jar.
- Not yet checked in game: Ice Caves ore graphs and the biome-name tooltips in port4.
- Possible later work: server-side companion for ores added in code or by datapacks; GitHub Actions/Gradle.

## Environment notes
- Thomas plays on Windows with Prism, and the Fabric 26.4 server runs from `C:\Games\mc`. Players need JER
  plus JEI and Cloth Config; the server doesn't need JER.
- GitHub: the Claude app is installed on thomasgraham18, so pushing to the fork works. Forking, releases
  and tags are refused through the API.
- Git in `X:\Repos` through the device bridge needs delete permission (for lock files).
