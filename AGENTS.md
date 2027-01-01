# DodoSMP Plugin — Agent Instructions

## Language

- Write all new code comments, documentation, commands, logs, and player-facing messages in English.
- Preserve existing identifiers and behavior when changing older non-English code.

## Farlands

- `farlands` replaces the configured world border with disposable terrain in fully exterior chunks.
- Terrain repeats in five 256-block square bands outward from the first exterior chunk: classic porous cliffs; the original pillars/shelves; long thin floating grass/dirt strips with trees, vines and furnished buildings; the original pillar geometry with deterministic random stable Minecraft blocks; then repeating triangular stepped terraces with deep turquoise channels. The cycle is 1,280 blocks. Keep generation deterministic, bounded, and independent of neighboring chunks.
- The third band must have open gaps between its slices, with no solid base above the lowest bedrock layer or vertical cross-walls. Retain all seven furnished building types on floating platforms and trees with persistent leaves. The fifth band uses a seamless 64-block grid, with water channels only in the Overworld.
- Generate buildings and furniture entirely inside their chunk, initialize block entities, and leave natural containers empty. Same-block state changes to natural furniture must not enter the player-block relocation ledger.
- Never save Farlands terrain to region files, including after toggling the feature off or moving the border.
- Farlands chunk loading runs on generation workers. Construct disposable protochunks directly; never call `ChunkMap.createEmptyChunk` there because it mutates the server-thread-only chunk type cache.
- Preserve the compact player-block relocation ledger, including block entity contents. Rebuild only in already loaded exterior edge chunks, with bounded work per tick.
- Breaking blocks in Farlands gives no block loot, container drops, or experience.
- Farlands chunks bypass anti-xray terrain, lighting, block entity, and entity concealment, including after feature toggles or border changes.
- Rejoining from Farlands returns the player to the world spawn with the English message: `Error: Unable to load your spawn location. You have been returned to the world spawn.`

Server-side Fabric mod for Minecraft 1.21.11. **Mojang official mappings** (not Yarn).

## Build

**Requires Java 25** — Fabric Loom 1.18-SNAPSHOT mandates JVM 25+, even though the compilation target is Java 21.

```bash
# Install Java 25 (Temurin recommended), then:
./gradlew build
# Output: build/libs/dodosmp-plugin-1.0.0.jar
./gradlew compileJava   # compile only, faster feedback
```

If the build fails with `Dependency requires at least JVM runtime version 25`, set `JAVA_HOME` to a Java 25 installation.

## Project Overview

| File | Purpose |
|---|---|
| [gradle.properties](gradle.properties) | Minecraft/Fabric versions |
| [src/main/resources/fabric.mod.json](src/main/resources/fabric.mod.json) | Mod metadata, `"environment": "server"` |
| [src/main/resources/dodosmp-plugin.mixins.json](src/main/resources/dodosmp-plugin.mixins.json) | Mixin list (add new mixins here) |
| [src/main/java/dodo/dodosmpplugin/DodosmpPlugin.java](src/main/java/dodo/dodosmpplugin/DodosmpPlugin.java) | Entry point, FEATURES list |
| [src/main/java/dodo/dodosmpplugin/DodoFeature.java](src/main/java/dodo/dodosmpplugin/DodoFeature.java) | Feature interface |
| [src/main/java/dodo/dodosmpplugin/DodoConfig.java](src/main/java/dodo/dodosmpplugin/DodoConfig.java) | JSON config loader/saver (features + settings) |
| [src/main/java/dodo/dodosmpplugin/command/DodoCommand.java](src/main/java/dodo/dodosmpplugin/command/DodoCommand.java) | Admin command + `KNOWN_SETTINGS` map |

## Adding a New Feature

1. Create `src/main/java/dodo/dodosmpplugin/feature/MyFeature.java` implementing `DodoFeature`
2. If it has a crafting recipe, add `src/main/resources/data/dodosmp-plugin/recipe/my_feature.json`
3. Add to `shouldKeepRecipe()` switch in `RecipeManagerMixin.java` (for config toggle support)
4. Register in `DodosmpPlugin.java` FEATURES list — one line

Recipe toggle takes effect on `/reload` (or immediately with `auto_reload` setting); potion/brewing changes take effect immediately via mixin.

## Adding a New Setting

Add one line to `KNOWN_SETTINGS` in [DodoCommand.java](src/main/java/dodo/dodosmpplugin/command/DodoCommand.java):
```java
KNOWN_SETTINGS.put("my_setting", "Description shown in /dodosmpplugin settings list");
```
Read it anywhere with `DodoConfig.getInstance().getSetting("my_setting", false)`.

Anti-cheat boolean settings use `/dodosmpplugin settings set anticheat <key> <true|false>`
and `/dodosmpplugin settings list anticheat`. Keep their existing `anticheat_*` JSON keys;
boolean values stay in `settings`. Numeric anticheat definitions live in
`anticheat/AntiCheatSettings.java` and persist in `numeric_settings`; their defaults
and ranges come from that definition map. Flat boolean command aliases remain compatible.
Alert subscriptions use `settings add|remove anticheat alerts <player|UUID>` and the
persistent `anticheat_alert_receivers` map; offline names bind to UUIDs on join.
Operational commands are `/dodosmpplugin anticheat points|reset <player|UUID>` and
`/dodosmpplugin anticheat ignore add|remove|list`. Exemptions persist in
`anticheat_ignored_players`; all anti-cheat paths, including creative placement
and direct warning scoring, must honor them. Warning reset must preserve other check state.
`/dodosmpplugin anticheat enforce` enables prevention and disabled checks while
preserving explicit ignored-player entries and warning weights. Anticheat setbacks
must never grant fresh movement grace; legitimate server teleports keep their allowance.
FastPlace uses a bounded burst budget (default six blocks, one token per 200 ms),
not a strict minimum interval per click. It adds kick points only when
`anticheat_fastplace_punish` is explicitly true; preserve this false-positive protection.

## Key API Facts (Mojang Mappings, 1.21.11)

These differ significantly from older Fabric tutorials (Yarn-mapped):

| What | Mojang 1.21.11 name |
|---|---|
| Identifier | `net.minecraft.resources.Identifier` (was `ResourceLocation`) |
| ResourceKey method | `resourceKey.identifier()` returns the `Identifier` — NOT `.location()` (doesn't exist in 1.21.11) |
| Effect fields | `MobEffects.NAUSEA` (not `CONFUSION`) → `Holder<MobEffect>` |
| Potion constructor | `new Potion(String name, MobEffectInstance...)` |
| Brewing API | `FabricBrewingRecipeRegistryBuilder` in `net.fabricmc.fabric.api.registry` (module `fabric-content-registries-v0`; `fabric-brewing-recipe-registry-v1` was removed); `registerRecipes(Ingredient, Holder<Potion>)` — wraps `Item` with `Ingredient.of(item)` |
| **hasMix vs mix param order** | `hasMix(potionSlotItem, ingredientSlotItem)` — potion is arg[0]; `mix(ingredientSlotItem, potionSlotItem)` — ingredient is arg[0]. These are swapped — a Minecraft API inconsistency verified via bytecode. |
| Command source | `CommandSourceStack` (not `ServerCommandSource`) |
| Permission check | `new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)` — no `hasPermission(int)` |
| Recipe reload | `RecipeManager.apply(RecipeMap, ...)` — `RecipeMap` (not `Map<ResourceLocation, JsonElement>`) |
| Recipe folder | `data/<modid>/recipe/` (not `recipes/`); ingredient format is a plain string `"minecraft:item_id"` (not `{"item":"..."}`) |
| Pack reload | `ReloadCommand.reloadPacks(server.getPackRepository().getSelectedPacks().stream().map(p -> p.getId()).toList(), source)` |
| Potion color | Set via `PotionContents(Optional.empty(), Optional.of(0xRRGGBB), effects, Optional.empty())` |

## Config

Runtime config at `config/dodosmp.json`:
```json
{
  "features": { "vodka": true, "cheaper_golden_apple": true, "craftable_god_apple": true },
  "settings": { "auto_reload": false }
}
```
Missing feature keys default to `true`. Missing setting keys default to `false`. Admin command: `/dodosmpplugin list|enable|disable <id>` and `/dodosmpplugin settings list|set <key> <true|false>` (op level 2+).

## Architecture Notes

- **`"environment": "server"`** in `fabric.mod.json` — vanilla clients can join without the mod.
- Crafting recipes are JSON files loaded by the data pack system; `RecipeManagerMixin` removes disabled ones after each `apply()` (supports `/reload`).
- Brewing/potion registration happens via `PotionBrewingMixin` (injected into `PotionBrewing.mix/hasMix/isIngredient`) — **no custom Potion registry entry**, so vanilla clients can connect. `BuiltInRegistries.POTION` entries are synced to clients and will block vanilla connections.

## Attribute Swapping — Preserve Existing Behavior

- **Never remove, disable, or nerf any existing attribute-swapping behavior.** This is an explicit user requirement.
- Preserve weapon/tool swaps and all existing attribute/component changes, including scythe range, attack damage, attack speed, mining speed, movement speed, and knockback.
- Anti-cheat checks must honor the server's current legitimate attributes, item components, effects, and vanilla swapping semantics. Attribute swapping itself must not be flagged as cheating.
- Mining checks must allow vanilla's current-tool/current-attribute calculation after a swap; do not replace it with accumulated historical tool speeds that remove the benefit of swapping.

# updating
- after each change make a new version of the mod. Change the version in gradle.properties
