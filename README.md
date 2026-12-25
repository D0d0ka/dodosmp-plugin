# dodosmp plugin

## Setup

For setup instructions, please see the [Fabric Documentation page](https://docs.fabricmc.net/develop/getting-started/creating-a-project#setting-up) related to the IDE that you are using.

## Rules and join message

Admins (op level 2+) can configure the messages sent privately to each player on every join:

```text
/dodosmpplugin settings add rule "Be respectful"
/dodosmpplugin settings add rule "No griefing"
/dodosmpplugin settings remove rule 1
/dodosmpplugin settings set join_message "Welcome to DodoSMP!"
/dodosmpplugin settings list
```

Rules start at 1. Removing a rule renumbers the remaining rules. Players see
`This server has these rules:` followed by the numbered list, only when rules exist.
Empty rules are rejected. Set `join_message` to `""` to clear the join message.

Changes are saved to `config/dodosmp.json` and apply on the next join without a reload
or restart. Existing configs remain compatible. Rules are stored in the `rules` array
and the join message in the `join_message` string alongside the existing `features`
and boolean `settings` maps.

Both features can also be toggled immediately using `/dodosmpplugin enable rules`,
`/dodosmpplugin disable rules`, `/dodosmpplugin enable join_message`, or
`/dodosmpplugin disable join_message`.

## Scythe

All hoes gain the spear's maximum melee reach (4.5 blocks in survival, 6.5 in
creative), while retaining the ability to hit nearby targets and till soil.
Successful player melee hits pull living targets toward the attacker. Both the
normal hit and the sprint/Knockback bonus keep vanilla strength and knockback
resistance. When the attacker is above the target, the pull is directed upward
toward the attacker as well, including while the target is airborne. Higher
Knockback levels strengthen this upward pull. Vanilla ground lift is retained
as a minimum; level or lower attackers keep the usual reversed horizontal hit.
Knockback can be applied to hoes using an enchanted book at an anvil or through
enchanting. Other tools and projectile hits keep their normal behavior.

Use `/dodosmpplugin disable scythe` or `/dodosmpplugin enable scythe` to toggle
the feature. Held/inventory hoes update on the next server tick; stored hoes
update when brought back into a player's inventory. Disabling restores each
hoe's original range, including custom ranges, across server restarts.

## Anti-xray

`anti-xray` is enabled by default, including for operators, creative players and
spectators. Vanilla clients need no mod. Toggle it with:

```text
/dodosmpplugin enable anti-xray
/dodosmpplugin disable anti-xray
```

Each player receives a private view of the world. Blocks hidden behind opaque
geometry are replaced by height-based cover, including the **air inside caves
and underground bases**, ores, chests and building materials. In the Overworld:

| Y | Hidden block sent to the client |
|---|---|
| -64 through -60 | Bedrock |
| -59 through -1 | Deepslate |
| 0 through 59 | Stone |
| 60 through 62 | Dirt |
| 63 | Grass block |
| 64 and above | Air |

The bottom five bedrock layers follow the dimension's minimum Y; the remaining
height bands are the same in all dimensions. The server's real blocks, collisions,
inventories and saves are unchanged. Looking through windows reveals real blocks;
closed opaque doors and solid walls block sight. Visibility is checked in every
direction from the player's camera, so turning around does not require a refresh.

Initial chunks and later single-block, section and bundled updates are filtered.
Hidden block entity tags, chest animations, breaking particles and server particles
are withheld. Chunk palettes are rebuilt from scratch and heightmaps describe the
masked view. Hidden light sources and light-section presence are masked too.
Occluded entities are removed from vanilla tracking, then paired again when
visible, including their equipment and metadata. Locator bar waypoints follow
entity visibility so they cannot disclose hidden entities' coordinates. The
player's own camera and riding group remain tracked.

Moving, mining or changing walls causes visible blocks and block entities to be
restored and newly occluded blocks to be masked again. Nearby sections have
priority; distant sections and toggled chunks refresh progressively without
`/reload`. Initial batches contain at most **one chunk**, built from cached cover
palettes. A small area around the camera can be restored immediately if work
allowance remains; other cells stay covered until their visibility is checked.

Block visibility has a shared allowance for **all players and initial packets**:
1.5 ms of active work, 24,000 voxel lookups and 1,024 candidate cells per tick.
Background jobs process at most 256 cells per player per turn and resume from the
same cell when interrupted, rather than finishing a whole section after a deadline.
Whole sections behind a proven complete opaque plane and unchanged uniform cover
sections can be skipped. Stable stationary views stop scanning once their queues
drain; movement and relevant world changes schedule new work. Changing one opaque
material into another does not invalidate every visibility result.

**Light packets never trace visibility rays.** They reuse already proven visible
cells and uniform light buffers; unknown cells receive synthetic cover lighting.
This removes the expensive full-chunk light raycasts responsible for the original
watchdog crash. Entity checks run after vanilla's range test, reuse results while
positions and geometry are unchanged, and share a separate 0.75 ms / 8,000-lookup
allowance. Extra stationary-entity tracking checks run in five staggered groups,
so visibility changes can take up to 250 ms, or longer under exhausted work limits.

These are work limits for anti-xray calculations, not a guarantee of total server
tick time: packet serialization, vanilla generation, lighting and other mods still
cost CPU. Under load or after a teleport, terrain can appear progressively and
lighting can temporarily use cover values. Exhaustion keeps unknown data hidden.
Block visibility uses center and face samples; narrow openings can cause
conservative hiding at edges.

This filters world and entity data sent by this mod's vanilla packet paths.
Already visited terrain can still be remembered by a client. Biomes, maps, normal
audible sounds, and custom data sent by other mods are not concealed. Test server
load and client rendering with your intended player count and view distance.

Server-side packet and tracking regression tests run as part of `build`:

```bash
./gradlew runGameTest  # isolated test world under build/run/gameTest
./gradlew build       # includes tests; output: build/libs/dodosmp-plugin-1.0.0.jar
```

The test mod is separate from the production JAR. Tests cover two-player packet
isolation, hidden cave air, clean palettes, block entity data, chunk and block
updates, mining/re-hiding, doors and glass, entity tracking, lighting, locator
waypoints, toggles, chunk unloading, height bands and negative-coordinate rays.
Results are written to `build/test-results/gametest.xml`.

The optional open-sky benchmark reproduces the former light-ray hotspot:

```bash
./gradlew runGameTest -PantiXrayBenchmark=current
```

JSON timings are written to `build/reports/antixray/current.json`. In a local Mac
comparison, four initial chunk filters took 182–357 ms each before the change and
approximately 0.3–0.6 ms afterwards. The new path defers visibility work, so these
numbers measure initial packet latency, not time to fully reveal a whole view.
This is an isolated test, not a Raspberry Pi benchmark.

For a small Raspberry Pi server, a conservative starting point in
`server.properties` is `view-distance=6` and `simulation-distance=4`; increase them
only after measuring your actual world and player load. Restart after replacing
the JAR. The updated implementation logs `cached lighting (v2)` on startup.

## License

This template is available under the CC0 license. Feel free to learn from it and incorporate it in your own projects.
