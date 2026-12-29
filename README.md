# dodosmp plugin

## Server optimization

The `optimization` module is enabled by default and includes:

- **Mob AI empty-flag fast path:** avoid per-flag membership checks when a goal
  has no control flags or the selector has no disabled controls. Running goals,
  priorities, preemption, callback order and AI tick frequency stay vanilla. Live
  flag changes are read on every check; no AI decisions are cached or delayed.
- **Movement BlockPos reuse:** entities reuse one immutable movement/support
  coordinate while its X/Y/Z remain identical. This reduces repeated temporary
  objects for mobs and dropped farm items. Vanilla still evaluates the current
  supporting block, fences/walls, vertical offsets and fresh block properties on
  every query. Crossing a block boundary or changing support recalculates the
  coordinate immediately; no friction, jump, collision or attribute values are
  cached.
- **Health indicator entity index:** load/unload events maintain a per-world list
  of living entities. Health indicators still update every server tick, but no
  longer scan dropped items, XP orbs, projectiles and their own text displays.
  The index follows chunk unloads, removals and dimension changes, and is cleared
  on world unload/server stop. It stays current while disabled for instant toggles.
- **Brewing stand array reuse:** reuse the previous three-bottle occupancy array
  when the live slots still match. Slot contents are checked every tick, including
  in-place stack mutations. Changes use vanilla's fresh-array path; brewing,
  fuel, bottle visuals and live vodka toggles keep their original timing.
- **Hopper pickup geometry cache:** each stationary vanilla block hopper reuses
  its immutable translated pickup AABB. Shape and position are checked before
  reuse. Item/entity query results are never cached: new, moved and removed items
  are visible immediately, with identical query order. Minecarts and custom hopper
  subclasses keep the original geometry path. Transfer cooldowns, sided inventory
  access, output selection and redstone locks are untouched.
- **XP orb consolidation:** nearby orbs merge across vanilla's entity-ID groups,
  as described below.

Nearby XP orbs with the same
per-pickup value can merge across vanilla's 40 entity-ID groups. This reduces
entity ticking and tracking in dense XP farms without extra world scans. It uses
vanilla's existing 0.5-block bounding-box expansion and once-per-20-tick merge
scan, merging up to 1024 orb counts per entity. Different XP values, damaged
versus healthy orbs, and named/tagged or subclassed orbs are kept separate.

Total XP, the two-tick pickup cooldown, individual Mending calculations, and
vanilla Count save/load stay intact. Merging keeps vanilla's younger orb age;
individual orb positions, visuals and XP distribution between nearby players can
change, as with vanilla merging. Spawn-time merging remains vanilla. This module
does not change mob AI, spawning, redstone, random ticks, chunk loading, item
drops, combat, or attribute swapping. Benefits depend on entity counts and the
number of active hoppers/brewing stands; these changes do not fix every TPS
bottleneck.

Toggle immediately with `/dodosmpplugin enable optimization` or
`/dodosmpplugin disable optimization`. Each optimization also has an independent
setting (all default to `false`). Use `/dodosmpplugin settings list optimization`
to list them and `/dodosmpplugin settings set optimization <key> <true|false>`
to change one:

| Setting | When `true` |
| --- | --- |
| `disable_xp_merge` | Restore vanilla XP merge groups |
| `disable_health_index` | Restore scanning all entities for health indicators |
| `disable_brewing_reuse` | Restore vanilla bottle-array allocation |
| `disable_hopper_box_cache` | Restore vanilla pickup-box allocation |
| `disable_goal_flag_checks` | Restore vanilla AI control-flag checks |
| `disable_movement_blockpos_cache` | Restore vanilla movement-coordinate allocation |

For example: `/dodosmpplugin settings set optimization disable_xp_merge true`.
Autocomplete suggests short keys inside the group. Existing flat command aliases
(such as `settings set optimization_disable_xp_merge true`) remain compatible.
The JSON keys are still `optimization_*` booleans inside `settings`, so existing
configs need no migration.
No reload/restart is needed. Already merged orbs keep their XP when disabled and
continue to be collected normally. Vanilla clients need no mod.

Regression tests compare enabled/disabled paths for every brewing/transfer tick,
all eight bottle occupancy patterns, live item movement, moving hopper minecarts,
entity unload/reload and dimension changes. Mob tests compare exact goal callback
traces, priorities, flag mutations and live toggles; exercise every flag/disabled
combination; and compare movement coordinates/jump properties across support
shapes, offsets and negative coordinate boundaries. Grouped command tests cover
completion, persistence, invalid keys, permissions and legacy aliases.
A warmed allocation check measures
20,000 unchanged brewing ticks and hopper queries when JVM allocation counters
are available; it checks memory allocation rather than asserting machine-specific
TPS or timing gains. Additional allocation checks cover repeated movement queries
and a busy goal selector. JVM escape analysis can already eliminate goal iterator
allocations; the AI fast path reduces unnecessary membership checks rather than
promising further allocation savings there.

## Fishing stasis

The `fishing_stasis` module is enabled by default. Each cast binds its fishing rod
to that specific bobber using item custom data. Changing dimension or traversing
an End Gateway leaves a persistent free bobber behind. Simply moving more than
32 blocks away, including ordinary same-dimension teleports, removes the bobber
as usual. Bobbers hooked onto entities are removed when changing dimension or
traversing a gateway; they never become persistent stasis hooks. Short travel
keeps normal fishing behavior: putting the rod away can still remove a nearby bobber.

Use a different rod for each additional stasis chamber. Right-clicking a bound
rod removes only its own bobber, releasing its pressure plate. You can hand that
rod to another player so they can activate your chamber; the ender pearl still
belongs to its original owner. A released rod can cast again on its next use.

Persistent bobbers survive chunk unload/reload and normal server restarts, with
no permanent chunk-loading ticket. Reeling an unloaded bobber temporarily loads
its chunk so pressure plates, redstone and pearls can tick. On the owner's next
join, ordinary bobbers are released the same way, allowing their stasis circuits
to bring the player back. Bobbers on **gold (light weighted) pressure plates**
stay in place on rejoin; their bound rods can still release them explicitly.
The plate exception is checked against the actual block when the chunk loads.

Toggle with `/dodosmpplugin enable fishing_stasis` or
`/dodosmpplugin disable fishing_stasis`. Disabling removes persistent bobbers as
their chunks tick. Existing attribute swapping and normal pearl landing rules
remain in effect. Vanilla clients need no mod. Detaching immediately hides the
bobber and its fishing line from its owner and nearby observers, replacing the
visual with a small red-and-white marker at the bobber's position. The original
bobber stays hidden after chunk reloads and for new arrivals, while its server
physics and pressure-plate behavior continue normally. The marker follows the
bobber, never triggers pressure plates, and disappears when the bobber is removed
or its chunk unloads; it is recreated after loading. It needs no resource pack.
Ordinary active casts retain their normal visible bobber and line.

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
For shield blocking, scythe melee hits count as coming from the opposite direction:
the defender must face away from the attacker with their shield raised to block them.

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
operators. FastPlace protection also applies in creative; other checks exempt
creative, and spectators are exempt. Vanilla clients need no mod.
The existing `anti-xray` feature remains a separate toggle.

```text
/dodosmpplugin enable anticheat
/dodosmpplugin disable anticheat
/dodosmpplugin settings set anticheat anticheat_alerts true
/dodosmpplugin settings set anticheat anticheat_log_only true
/dodosmpplugin settings list anticheat
```

To activate actual prevention with one admin command:

```text
/dodosmpplugin anticheat enforce
```

This enables the feature, turns monitor mode off, reenables all disabled checks
and kicks, and raises a relaxed placement refill interval to at least 200 ms. Configured
warning weights, kick threshold/window and ignored-player entries are preserved.
It also preserves the explicit FastPlace punishment opt-in, which defaults off.
The change is saved immediately. Ignored players remain exempt as requested by
the admin; use `anticheat ignore list` to inspect those entries. Startup logs warn
explicitly when monitor mode would allow flagged actions.

Changes apply immediately. `anticheat_log_only` defaults to `false`; setting it to
`true` permits flagged actions and prevents automatic kicks. Alerts to admins
(op level 2+) default to `false`; explicitly selected alert receivers receive
warnings independently of that switch. Console warning logs are limited to one
message per player per five seconds. Counted warnings and kick notices reach
selected receivers immediately. Actions are rejected, early mining waits for
completion, invalid movement is corrected, and repeated weighted warnings can
kick the connection. There are no automatic bans.

The module checks:

- **FastBreak:** mining duration comes from server ticks and the
  server's current tool, enchantments, effects and mining attributes. Early
  completion cannot destroy the block until enough server time has passed.
  Aborting, replacing the block or starting another block discards old progress.
  Normal instant mining, including zero-hardness blocks, remains allowed. A
  separate 30-breaks/sec limit with a 16-block burst bounds instant-block spam.
- **FastPlace / FastBlocks:** a monotonic token budget allows up to **six quick
  placements** (`anticheat_place_burst`) and refills one block of credit every
  `anticheat_place_interval_ms` (default **200 ms**, or five blocks/sec sustained).
  Short manual-click bursts and lag-bunched packets can therefore succeed without
  a rigid minimum delay between clicks. Idle credit is capped at the burst size;
  player ticks and client-tick packets cannot refill it.
  The check also applies to operators and creative
  players, is shared across hands/items, and checks immediately before world
  mutation. Failed placements, chest interactions and other item uses do not
  spend the interval. Rejected placements correct blocks and inventory and retain
  vanilla prediction acknowledgements. This is a server placement rule and also
  caps sustained rapid placement; the server cannot identify the installed mod
  from otherwise valid placement packets. An isolated rejected burst is silently
  corrected. A warning needs at least six rejected placements within two seconds
  spanning at least 500 ms. **FastPlace warnings add no kick points by default**,
  even if an older config still has a nonzero FastPlace weight.
- **Reach and walls:** block interactions and melee use the server's real range
  and collision shapes, with a small reach tolerance. Solid obstructions block
  interactions. Forged out-of-block hit coordinates are rejected.
- **Combat spam:** melee is limited to 24 attacks/sec with a 12-attack burst.
  Legitimate high attack-speed attributes raise this allowance.
- **Speed, hovering and NoFall ground spoofing:** horizontal movement uses a
  forgiving budget based on the current movement-speed attribute. Unsupported
  hovering/ascent lasting over four seconds is corrected, with extra allowance
  for custom jump strength. Downward progress is measured over a window, so tiny
  alternating up/down movements cannot reset the flight timer. Claimed ground
  contact must have server-side support, so airborne ground flags cannot erase
  falling distance or prevent vanilla landing damage. Anticheat corrections do
  not grant new teleport immunity: repeated illegal packets remain blocked after
  each acknowledged correction. Legitimate server teleports, server impulses and
  approved movement attributes keep their allowances.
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

The provided `fastblocks-1.0.0.jar` was inspected without executing it. Its
`FastPlaceMixin` clamps the client's right-click delay to a configurable 0–4 ticks;
it does not accelerate mining. The former 16-attempts/sec limit admitted many of
these speeds and exempted creative players. Regression tests now replay every
delay setting and exercise real placement packets in survival and creative.
Regression tests cover quick manual bursts, delayed vanilla packets, exhausted
budgets, sustained high-rate clients and token recovery using real time.
Clients may still attempt fast placement; the limiter controls actual server
blocks. Rapid legitimate manual clicks are subject to the same sustained-rate rule.

Automatic kicks default to **30 weighted points in a rolling 30-second window**.
Every check has a configurable weight. FastBreak contributes 3,
reach/through-wall checks 5, speed/fly 4, and inventory 3 points.
FastPlace's configured weight is 2 but is applied only when
`anticheat_fastplace_punish true` is explicitly enabled. Default-off punishment
keeps manual placement mistakes from causing kicks while retaining prevention.
The opt-in punishes exceeding this server input rule; it cannot establish that
the player installed FastBlocks.
Weights are listed by `settings list anticheat`; all `anticheat_weight_<check>`
settings accept 0–100. Weight 0 keeps the warning and prevention but adds no score.

The same check contributes at most one counted warning per 1,000 ms by default
(`anticheat_warning_interval_ms`, range 250–10,000). This coalesces repeated packet
checks, including multiple ground checks within one packet. Different checks
have independent intervals. Every counted warning is delivered with its weight,
current points, threshold, window, dimension and position. Expired points are
removed from the rolling window; console log throttling does not suppress score
accounting. Scores reset on disconnect/server shutdown and when switching into
or out of monitor mode. Kick decisions are made on new counted warnings.

```text
/dodosmpplugin settings set anticheat anticheat_disable_kick false
/dodosmpplugin settings set anticheat anticheat_kick_threshold 30
/dodosmpplugin settings set anticheat anticheat_warning_window_seconds 30
/dodosmpplugin settings set anticheat anticheat_weight_fastplace 2
/dodosmpplugin settings set anticheat anticheat_fastplace_punish false
/dodosmpplugin settings set anticheat anticheat_place_interval_ms 200
/dodosmpplugin settings set anticheat anticheat_place_burst 6
/dodosmpplugin settings set anticheat anticheat_warning_interval_ms 1000
```

Set `anticheat_disable_kick true` to keep alerts/prevention while disabling kicks.
The window accepts 1–300 seconds, threshold 1–10,000 points and placement interval
50–2,000 ms. The placement burst accepts 1–20 blocks. Numeric settings use `numeric_settings` in `config/dodosmp.json`;
existing boolean keys remain in `settings`. Missing numeric keys use the defaults
listed by the command. No config migration is required.

Admins can select additional receivers, including players who are not operators:

```text
/dodosmpplugin settings add anticheat alerts PlayerName
/dodosmpplugin settings remove anticheat alerts PlayerName
/dodosmpplugin settings list anticheat
```

Names and UUIDs are accepted. Online players are stored by UUID immediately;
offline names are saved as pending subscriptions and bind to the UUID when that
name next joins. UUID-bound subscriptions survive name changes. The persistent
`anticheat_alert_receivers` map stores identities and display names. Selected
players receive every counted warning and kick notice while online, even with
`anticheat_alerts false`; only admins can change the receiver list. This does not
grant receivers command permissions.

Admins (op level 2+) can inspect current weighted points and clear them:

```text
/dodosmpplugin anticheat points PlayerName
/dodosmpplugin anticheat reset PlayerName
```

Both names and UUIDs are accepted. The points view shows the unexpired rolling
total, kick threshold, window, per-check point breakdown, monitor mode and ignore
status. Inspecting points does not add warnings. Offline players have no active
connection-local points because scores clear on disconnect. Resetting clears
points and repeat-warning suppression, so the next warning can count normally;
it leaves placement/movement/mining checks and ignore/settings state unchanged.
A reset cannot reverse a disconnect packet that has already been sent.

To exempt selected players from this anti-cheat module:

```text
/dodosmpplugin anticheat ignore add PlayerName
/dodosmpplugin anticheat ignore remove PlayerName
/dodosmpplugin anticheat ignore list
```

Names and UUIDs are accepted, including offline names. Online players bind to
their UUID immediately; pending offline names bind on their next join. The
`anticheat_ignored_players` map persists in `config/dodosmp.json`, and
`settings list anticheat` includes the ignore list. Adding an online exemption
immediately clears that player's anti-cheat runtime state and bypasses checks,
including FastPlace in creative, scoring, alerts about their actions and kicks.
Removing it restores checks with fresh state. These actions require admin
permissions; ignored players gain no command permissions. Alert subscriptions
remain independent, so an ignored moderator can still receive other players'
warnings. Vanilla validation and the separate anti-xray feature keep their own
behavior.

After installing version 1.1.9, the console must show **`Anticheat tolerant-place-v4`**
with the active placement refill interval, burst size, FastPlace punishment flag,
threshold, kick toggle and monitor mode.
`settings list anticheat` also shows FastPlace/kick/monitor status. Replace older
DodoSMP JARs and restart the server; leaving a monitor/bypass setting on still
permits flagged placement by design.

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
`/dodosmpplugin settings set anticheat <key> true`:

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
anticheat_disable_kick
```

These settings all default to `false`. No server-side module can reliably identify
every cheat: aim assistance, low-rate autoclicking, subtle movement changes and
client-only visual modifications can look like legitimate play. Vanilla still
validates collisions, permissions, item use and inventory transactions. The
checks above enforce observable server rules; they do not prove which client
software a player uses.

Anticheat keys are suggested under `settings set anticheat`, and
`settings list anticheat` lists that group, numeric values and alert receivers.
Existing flat boolean anticheat commands continue to work as compatibility
aliases; other modules keep their existing command syntax.

Run `./gradlew runGameTest` or `./gradlew build` with Java 25. Anti-cheat regression
tests run alongside anti-xray tests and cover fast mining/placement, block
corrections, packet acknowledgements, NoFall, hover setbacks, toggles, monitor
mode, creative exemptions and attribute/tool/component swapping.
Prevention regressions also assert real server positions after repeated illegal
movement packets, actual damage rejection through walls/outside reach, and real
landing damage after NoFall spoofing. They do not just check warning messages.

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

While Absorption is active (including after eating a golden apple), the health
indicator is yellow. Remaining absorption health is shown separately, for example
`♥ 20 / 20 + 4 ♥`. Invisible entities and spectators do not have indicators.

Health indicators follow anti-xray visibility: an indicator cannot reveal a mob
whose entity is hidden from that player. Toggle the module at runtime with:

```text
/dodosmpplugin enable health_indicator
/dodosmpplugin disable health_indicator
```

## License

This template is available under the CC0 license. Feel free to learn from it and incorporate it in your own projects.

## Combat logging

`combat_log` (enabled by default) tags both survival/adventure players after a damaging
PvP hit, including player-fired projectiles. Each hit refreshes that opponent's timer;
multiple opponents are tracked independently. Throwing an ender pearl while tagged
refreshes the thrower's active timers to the full configured duration. Pearls thrown
outside combat do not start combat. Disconnecting while tagged kills the
player and drops their inventory, armor, offhand and cursor items at the logout
location, even with `keepInventory` enabled. Normal server shutdown does not punish
players. Death, expired tags and disabling the feature clear combat state.
An English action bar shows the longest remaining active combat timer and all active
opponent names, updating immediately after hits, opponent changes or ender pearl throws. When combat expires,
the action bar confirms that logging out is safe.

```mcfunction
/dodosmpplugin enable combat_log
/dodosmpplugin disable combat_log
/dodosmpplugin settings set combat_tag_duration_seconds 30
/dodosmpplugin settings set combat_max_distance_blocks 50
/dodosmpplugin settings set combat_max_distance_blocks 0
/dodosmpplugin settings list
```

`combat_tag_duration_seconds` accepts 1–3600 seconds (default 30; applied on the next
hit). `combat_max_distance_blocks` accepts 0–1000000 blocks (default 0, unrestricted;
changes apply immediately). Distance uses only X and Z; Y (height) is ignored.
With a positive limit, movement or teleportation that increases horizontal separation
beyond the limit is rolled back, including dimension changes.
Long-range hits start with their existing horizontal separation as the limit and tighten as the
players approach. Settings persist in `numeric_settings` in `config/dodosmp.json`.

During combat, an ender pearl landing outside the horizontal combat area in the
same dimension teleports the player to the boundary along the route to the intended
landing point, preserving the intended landing height. All active opponents' limits
are respected. A pearl landing in another dimension leaves the player at their
current position in their current dimension. Normal pearl damage still applies.
