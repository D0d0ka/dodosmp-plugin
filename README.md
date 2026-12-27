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

The surface is sent normally. Underground blocks, cave air and building materials
initially use a cover block chosen for each dimension: **stone** in the Overworld,
**netherrack** in the Nether and **end stone** in the End. The real server world,
collisions and saves are unchanged. Configure each dimension independently:

```text
/dodosmpplugin settings set anti_xray_block minecraft:overworld minecraft:stone
/dodosmpplugin settings set anti_xray_block minecraft:the_nether minecraft:netherrack
/dodosmpplugin settings set anti_xray_block minecraft:the_end minecraft:end_stone
/dodosmpplugin settings list
```

The block must be opaque and have no block entity. Changes refresh loaded chunks
in batches without restarting. Custom dimension IDs are supported and default to
stone. The equivalent top-level field in `config/dodosmp.json` is:

```json
"anti_xray_blocks": {
  "minecraft:overworld": "minecraft:stone",
  "minecraft:the_nether": "minecraft:netherrack",
  "minecraft:the_end": "minecraft:end_stone"
}
```

A shared natural-terrain height cache follows mountains above Y=64. Trees and
wooden roofs are skipped. A cached one-block exterior layer preserves mountain
faces, stepped slopes, shallow overhangs and ice-spike sides in the initial chunk
packet, even with black concrete as the cover block. It requires actual traversable
space in an adjacent exterior column; it never lowers an entire column, crosses
an intervening wall or starts connected-cave discovery. Neighboring chunk changes
invalidate the cached layer. Block and light packets pack the same sparse visible
cells instead of scanning every cell of each partly hidden section.
Floating ice over water is skipped when finding the seabed, so frozen lakes keep
their water. Solid ice terrain still counts as terrain. End islands retain their
undersides and the void below them.

Discovery is computed in **16×16×16 sections**, with exact connected air spaces
inside each section. Only the space reached from the camera and its single-block
wall skin are revealed. Sealed rooms, isolated air pockets and buried ores remain
covered even in the same section as the camera. Openings must match at the exact
block coordinates across a section boundary; touching the same face is insufficient.
Closed doors and solid walls block discovery. Exposed ore faces become real.

Crossing a section boundary also requires a clear straight path from the camera
to an actual matching opening. Connectivity around distant bends or through a tiny
surface skylight no longer floods the entire cave. Opening tests sample at most
ten positions per component/face, with a cap of 16 rays per section and 1,024 block
steps per ray. They read only already-received chunks and never load terrain.
Blocked frontiers wait for camera movement or a wall/door edit before retrying.

There is no 32-block discovery radius: large, directly visible caves can still be
prefetched across the received view. The camera's own connected space is resolved
immediately when its chunk arrives. Open and fully solid sections use palette fast
paths; mixed sections share a bounded cache of connected components. Wall and door
changes invalidate that cache. Inside one 16-cube, a reached connected space is
revealed together; boundary sampling may conservatively delay a very narrow view
until the camera moves.

Reveals use bulk vanilla chunk palettes: a section's visibility changes arrive
together instead of streaming individual layers or thousands of block updates.
The packet retains cover blocks at hidden positions inside the section. Discovered
cells remain real until the chunk leaves the client. Surface entities use normal
tracking; underground entities, block entity data, lighting and locator waypoints
follow the same published cell mask, including in partially discovered sections.

There are no rays per revealed block or periodic whole-view rescans. Discovery has a
server-wide allowance of 2 ms / 64 section steps per tick. Publication is limited
to eight bulk chunk updates per tick across all players, at most four per player's
turn. Initial vanilla chunk sending is not throttled. Light packets preserve
surface data and mask unknown underground cells without starting discovery work.

The optimized packet path reuses immutable masked sections until their source,
visibility, surface profile, material or biome container changes. Section mutation
stamps invalidate snapshots even for direct `LevelChunkSection` writes and packet
reads. Snapshots leave memory when the client forgets the chunk; shared surface
masks and component caches remain bounded. Initial chunk encoding supplies the
finished sections directly, without allocating an unused set of air sections.

Light packets copy visible byte runs with exact nibble boundaries. Implicit sky
light is queried once per horizontal column in sections without stored sky data;
explicit light sections retain vanilla's individual values. Published-cell unions
are reused until visibility changes. Online-player cleanup uses UUID lookups.

Large views can still take multiple ticks to discover and publish. These limits
cover discovery work and packet counts; chunk generation, packet serialization
and other mods still cost CPU. Biomes, maps, sounds and custom packets from other
mods are not concealed. Clients can remember explored terrain.

Run the isolated server tests and build with Java 25:

```bash
./gradlew runGameTest
./gradlew build
```

The separate test mod covers sealed rooms and ores viewed from the surface, hidden
pockets within the camera section, mismatched boundary openings, cliff leaks,
bulk section reveals, visible caves over 100 blocks away, distant tiny skylights,
bent tunnels and movement retries, mountain faces and ice spikes with black
concrete (including initial packets, lighting and neighbor-cache changes), frozen
lakes, End islands, dimension settings and admin commands, player-specific data,
lighting, updates, direct section mutation/replacement, exact packed and implicit
skylight, cache invalidation, toggles, unloading and bounded/idle work.
It is not included in the production JAR.
Results: `build/test-results/gametest.xml`. Optional performance benchmarks:

```bash
./gradlew runGameTest -PantiXrayBenchmark=opt-v8
```

The quick cave timing is `build/reports/antixray/opt-v8.json`. The repeated benchmark
writes `perf-opt-v8.json` (five warmups, thirteen measured samples, median/p95 time
and allocated bytes for stone and black concrete) and `perf-opt-v8.jfr`. It covers
eight initial chunks, discovery, eight resends, 32 light packets and 100 idle turns.
These are local synthetic workloads, not a Raspberry Pi TPS guarantee.

Restart the server after replacing the JAR; the new anti-xray startup message ends
with `(v8)`. Reconnect clients when
testing a fix: previously transmitted terrain can remain in a client's memory.

## Anti-cheat

`anticheat` is enabled by default for survival/adventure players, including
operators. Creative and spectator players are exempt. Vanilla clients need no mod.
The existing `anti-xray` feature remains a separate toggle.

```text
/dodosmpplugin enable anticheat
/dodosmpplugin disable anticheat
/dodosmpplugin settings set anticheat_alerts true
/dodosmpplugin settings set anticheat_log_only true
```

Changes apply immediately. `anticheat_log_only` defaults to `false`; setting it to
`true` logs detections while allowing actions through for observation. Alerts to
admins (op level 2+) default to `false`. Console logs are limited to one message
per player per five seconds, with a count of suppressed flags. There are no
automatic bans or punishments; actions are rejected, early mining waits for
completion, and invalid movement is corrected with vanilla teleports.

The module checks:

- **FastBreak / fast blocks:** mining duration comes from server ticks and the
  server's current tool, enchantments, effects and mining attributes. Early
  completion cannot destroy the block until enough server time has passed.
  Aborting, replacing the block or starting another block discards old progress.
  Normal instant mining, including zero-hardness blocks, remains allowed. A
  separate 30-breaks/sec limit with a 16-block burst bounds instant-block spam.
- **FastPlace:** block-item use is limited to 16 attempts/sec with an eight-action
  burst. This is a server gameplay limit; very high manual click rates can also
  exceed it. Rejected actions correct predicted blocks and inventory.
- **Reach and walls:** block interactions and melee use the server's real range
  and collision shapes, with a small reach tolerance. Solid obstructions block
  interactions. Forged out-of-block hit coordinates are rejected.
- **Combat spam:** melee is limited to 24 attacks/sec with a 12-attack burst.
  Legitimate high attack-speed attributes raise this allowance.
- **Speed, hovering and NoFall ground spoofing:** horizontal movement uses a
  forgiving budget based on the current movement-speed attribute. Unsupported
  hovering/ascent lasting over four seconds is corrected, with extra allowance
  for custom jump strength. Claimed ground contact must have server-side support,
  so airborne ground flags cannot erase falling distance.
- **Packet floods / timer:** movement and client-tick-end packets are limited to
  25/sec with a 40-packet burst each. Common action and inventory packets share
  a 120/sec limit with an 80-packet burst. Monotonic wall time and burst credit
  accommodate packet bunching and server lag. Cancelled predicted actions still
  receive acknowledgements, and outbound corrections are rate limited.
- **Step / HighJump:** implausible single-packet upward displacement is checked
  against current step height and jump strength. Delayed packets receive extra
  time allowance; server impulses and existing movement exemptions still apply.
- **Entity interaction exploits:** right-click and `interactAt` packets must be
  within the current entity-interaction range, have a finite hit point near the
  entity's actual bounding box, and reach a visible part of the entity. Several
  visibility samples allow interactions over low walls. Melee retains its own
  attribute-aware checks.
- **Inventory input and automation:** invalid slots, mouse/hotbar buttons,
  drag-crafting phases and predicted slot indices are rejected before menu
  mutation. Inventory clicks, crafting requests and menu buttons share a
  60-actions/sec budget with a 64-action burst, allowing normal full-chest drags.
  Offhand/hotbar swaps remain supported. Old menu IDs and state IDs remain under
  vanilla's handling so delayed packets are not treated as cheating.
- **Vehicle timer and malformed packets:** vehicle movement has a separate
  25-packets/sec budget with a 40-packet burst. Non-finite vehicle coordinates and
  rotations are rejected, and riders receive the server's vehicle position.
  Vanilla still validates vehicle ownership, speed and collisions.
- **Flight ability spoofing and invalid rotations:** a client cannot request
  flight unless the server grants it. Rejection resends authorized abilities.
  Non-finite player rotations and pitch outside the normal camera range are
  rejected; accumulated yaw beyond 360 degrees is allowed.

**Attribute swapping is preserved.** Checks use current server-approved attributes
and item components, including late mining-tool swaps, scythe/spear/custom attack
ranges, attack speed, movement speed and gravity. The module does not rewrite
damage, knockback, attributes or equipment. This requirement is also recorded in
`AGENTS.md`.

Movement exceptions cover server-granted flight, creative/spectator, elytra,
vehicles, riptide, climbing, liquids, levitation, slow falling and low gravity.
Teleporting, damage/knockback, ice and unusual surfaces receive grace periods.
Player state is discarded on disconnect/server shutdown. New anti-cheat checks
must continue to respect server-approved abilities and attribute swaps.

Each group can be switched off independently using
`/dodosmpplugin settings set <key> true`:

```text
anticheat_disable_fastbreak
anticheat_disable_fastplace
anticheat_disable_reach
anticheat_disable_combat
anticheat_disable_movement
anticheat_disable_packets
anticheat_disable_vertical
anticheat_disable_interactions
anticheat_disable_inventory
anticheat_disable_vehicle
anticheat_disable_abilities
anticheat_disable_rotation
```

These settings all default to `false`. No server-side module can reliably identify
every cheat: aim assistance, low-rate autoclicking, subtle movement changes and
client-only visual modifications can look like legitimate play. Vanilla still
validates collisions, permissions, item use and inventory transactions. The
checks above enforce observable server rules; they do not prove which client
software a player uses.

Run `./gradlew runGameTest` or `./gradlew build` with Java 25. Anti-cheat regression
tests run alongside anti-xray tests and cover fast mining/placement, block
corrections, packet acknowledgements, NoFall, hover setbacks, toggles, monitor
mode, creative exemptions and attribute/tool/component swapping.

Run only the anti-cheat regression tests with:

```bash
./gradlew runGameTest -PgameTestFilter='dodosmp-plugin-tests:anti_cheat_tests_*'
```

The Step/HighJump subgroup also follows `anticheat_disable_movement`. Other new
subgroups have independent switches. These are server input limits, not reliable
identification of specific auto-inventory or combat clients.

## Health indicators

The `health_indicator` feature displays a color-coded health value above every
living mob and player (`♥ current / maximum`). It uses vanilla server-created text
display entities, so clients do not need this mod installed. Names, equipment,
combat and other entity behavior are not changed. Indicators follow their entities,
update within one tick, are never saved, and disappear when the owner dies or is
unloaded.

Health indicators follow anti-xray visibility: an indicator cannot reveal a mob
whose entity is hidden from that player. Toggle the module at runtime with:

```text
/dodosmpplugin enable health_indicator
/dodosmpplugin disable health_indicator
```

## License

This template is available under the CC0 license. Feel free to learn from it and incorporate it in your own projects.
