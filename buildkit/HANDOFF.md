# JER 26.4 fork: handoff notes

## Current task: full villager trades fix (decided)
Make JER's villager trades tab work on a **dedicated server**, not only in singleplayer, including trades that
mods add. Do it like WorldGenScanner does for ores: read the trade data from the game and mod jars on the
client instead of relying on server registries that never reach the client.

Why: `VillagersHelper.initRegistry` calls
`Minecraft.getInstance().level.registryAccess().lookupOrThrow(Registries.TRADE_SET)`, and in 26.4 the
`trade_set` and `villager_trade` registries are not synced to clients. On Thomas's server the log shows
`IllegalStateException: Missing registry: minecraft:trade_set` and the tab is missing. This is an upstream
bug too (there's a TODO in the code).

Suggested approach (check each against the real 26.4 classes; `javap -p` on the MC jar works, and the
jar has LocalVariableTable names):
1. Prefer real registries when they exist: if `Minecraft.getInstance().getSingleplayerServer() != null`,
   use its `registryAccess()`. If the client's registryAccess has TRADE_SET, use that.
2. Otherwise build the trade data from the data roots (`Services.PLATFORM.getDataRoots()`, the same as
   WorldGenScanner):
   - load `data/*/villager_trade/**.json`, `data/*/trade_set/**.json` and the tags
     `data/*/tags/villager_trade/**.json`, merging tags across jars and honouring `replace`
   - decode with the game's codecs (`VillagerTrade.CODEC`, `TradeSet.CODEC`) through
     `RegistryOps.create(JsonOps.INSTANCE, lookupProvider)`. Base the provider on the client's
     registryAccess (items, enchantments and the like are synced) plus a lookup for VILLAGER_TRADE built
     from the decoded trades and their tags, so `TradeSet.trades()` (a HolderSet, often a tag such as
     `#minecraft:armorer/level_1`) resolves
   - `TradeSet.amount()` is a `Holder<ContextIntProvider>`; check whether it needs a registry or is
     inline
   - map professions to trade sets with the existing `profession.tradeSetsByLevel()`
     (`Int2Object<ResourceKey<TradeSet>>`); wandering trader trades are `villager_trade` entries whose
     path starts with `wandering_trader_` (existing logic)
3. If anything fails, log one line and skip the tab. No stack-trace spam.
4. Test offline with a harness like `buildkit/ScanTest.java` (Bootstrap.bootStrap(), then
   `VanillaRegistries.createLookup()` or similar as the base provider). Print trades per profession and level
   for a few villagers and compare with the vanilla JSON. Then build portN and have Thomas check the tab
   on his server.
5. Make this its own commit, with the same author and co-author convention, and push to the fork.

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
- Stage both into the workspace, extract the deps into a folder and the JDK somewhere, then run:
  `bash buildkit/build.sh <deps-dir> <repo-dir> <jdk>/bin <version>`
- `Widen.java` applies JER's access widener and the dependencies' transitive class tweakers to the MC jar
  so plain javac compiles. `jb-annotations-stub-src` holds compile-only stubs for `@NotNull` and `@Nullable`.
- `ScanTest.java` and `Plot.java` run `WorldGenScanner.collect()` outside the game (after
  `Bootstrap.bootStrap()`) to check the ore output. ItemStacks can't be created outside the game, which is
  why `collect()` returns `FoundOre` records.
- Deliver jars to `Downloads\jeir-por` and name them `...-portN.jar`. The latest is
  `JustEnoughResources-Fabric-26.4-1.11.0-port4.jar`, which matches commit 4.
- The Gradle build (`gradlew build`) has never been run. Architectury Loom 1.17 may need bumping for 26.4.

## Open items
- Villager trades tab missing on servers: in progress, see "Current task" above (full fix chosen).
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
