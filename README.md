# dodosmp plugin

## Runtime warnings and performance (1.2.20)

Build the mod with Java 25. Minecraft 1.21.11 and this mod can run on Java 21;
the build's Java 25 requirement comes from Loom, not the server runtime.

On Java 25, JNA 5.17.0 reports restricted native access and JOML 1.10.8 reports
deprecated `sun.misc.Unsafe` memory access. These are Minecraft library warnings,
not DodoSMP API calls, and do not identify the cause of a slow tick.
For a Java 25 server, put `--enable-native-access=ALL-UNNAMED` before `-jar` in
the existing startup command to authorize JNA's native loading. JOML supports
`-Djoml.nounsafe=true` to select its supported memory-access fallback instead of
using `Unsafe`; this changes its memory-copy implementation and may affect speed.
Neither option is a server performance fix. See the
[Java native-access documentation](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/doc-files/RestrictedMethods.html)
and [JOML's Java 25 issue](https://github.com/JOML-CI/JOML/issues/384).

Version 1.2.20 batches masked palette construction and checks the anti-xray
refresh deadline before each additional chunk publication. A packet already in
progress can finish after the deadline; queued work resumes on later ticks.
Initial chunk delivery remains synchronous. Lithium does not remove this mod's
packet-filtering work. A `Can't keep up` message alone cannot establish the
source of a stall; use a server `/jfr start` / `/jfr stop` recording during the
affected gameplay to measure generation, packet filtering and other tick work.

## Farlands

Anti-xray is bypassed in Farlands chunks: terrain, light, block entities and
entities are sent normally. Ordinary-world chunks retain anti-xray protection.

The `farlands` feature replaces the configured world border with disposable,
solid terrain with repeating bands of cliffs and overhangs. It is enabled by
default. Operators can use `/dodosmpplugin enable farlands` or
`/dodosmpplugin disable farlands`. Set its position and diameter with the normal
`/worldborder center <x> <z>` and `/worldborder set <diameter>` commands.
The default vanilla border is near the world's coordinate limit; set a smaller
diameter to make the Farlands reachable during ordinary play.

Farlands start at the first whole chunk outside the border, up to 15 blocks
farther out for integer border coordinates. Chunks intersecting the ordinary
world stay untouched. Five 256-block-wide square bands repeat as you travel
outward: tall, porous cliffs inspired by the original Farlands; the previous
pillar-and-shelf pattern; long, thin floating strips of terrain with trees and
furnished buildings; the upright pillar pattern made from random Minecraft
blocks; then repeating triangular stepped ridges separated by deep turquoise
channels. After 1,280
blocks the sequence repeats. Band distance
uses the first fully exterior chunk, symmetrically on all four sides and corners.

Generation uses a small interpolated density lattice and column hashes instead
of Minecraft's full noise, carving and structure pipeline. Buildings appear in
roughly one in eight floating-strip chunks and are bounded to their own chunk.
The seven types are houses, watchtowers, ruins, libraries, workshops, chapels and
greenhouses. Interiors include beds, tables, stair seats, carpets, bookshelves,
lanterns, workstations, and empty storage. Houses have stair roofs, chimneys and
larger windows; towers have accessible floors and crenellated roof decks.
Natural furniture resets with the building on unload, and no loot or NPCs spawn.
The third band follows the floating-strip reference: stacked grass/dirt slices
extend along X, with open space between them, occasional dotted block rows and
snow-topped strips. Swamp-colored trees have persistent leaves and hanging vines.
Furnished buildings remain on platforms at varied strip elevations. Only the
lowest bedrock layer spans the chunk; there is no solid ground mass or vertical
cross-wall grid in this band.

The fifth band follows the geometric-grid reference: 64-block repeating cells
contain nested stepped triangular ridges, fine grooves and deep axial/diagonal
channels. Savanna grass and sandstone give the Overworld terraces a warm color;
the turquoise-lined channels contain shallow water. Nether and End versions
keep the same geometry with local stone and dry cyan channel floors.
Terrain and buildings regenerate
deterministically from the seed and coordinates, regardless of load order.
The random band uses a broad palette of solid Minecraft blocks with no fluids,
falling blocks, block entities, random ticks, signal sources, TNT, or light
emitters, keeping the random terrain stable and inexpensive. It preserves the
second band's exact solid/air geometry and bedrock foundation.
Generation runs only when chunks are requested. Farlands chunk terrain and
changes are never written to region files, even if the feature is later disabled.
Existing region data outside the border is left on disk and is ignored while
Farlands are active. Border changes and feature toggles affect terrain on the
next chunk load; already loaded chunks keep their current terrain until unloaded.

Blocks placed there disappear from their original positions when the chunk
unloads. Their block states and block entity contents are collected, shuffled,
and rebuilt above the actual terrain surface in the closest exterior edge chunk. Rebuilding waits until that
edge chunk is naturally loaded, places at most 128 blocks per server tick,
and never forces chunks to load. If a pile is full, remaining blocks wait.
A compact relocation ledger under the world's `dodosmp-farlands/` directory
preserves these blocks across normal saves and restarts; it contains no generated
terrain. Breaking either natural or placed Farlands blocks gives no block loot,
container drops or experience. Normal item drops outside the Farlands are unchanged.

Rejoining from the Farlands returns the player to the Overworld's world spawn,
with this English message:

`Error: Unable to load your spawn location. You have been returned to the world spawn.`

## Chunk pregeneration

Operators (level 2+) can pregenerate complete chunks around block coordinates
X=0, Z=0 in the command's current dimension:

```text
/dodosmpplugin pregen start <radius> [circle|square]
/dodosmpplugin pregen status
/dodosmpplugin pregen pause
/dodosmpplugin pregen resume
/dodosmpplugin pregen cancel
```

The radius is in blocks (1–100,000), and the default shape is a circle. For
example, `/dodosmpplugin pregen start 5000` fills a circle with a 5,000-block
radius. Use `/dodosmpplugin pregen start 5000 square` to cover the square from
X/Z=-5000 to X/Z=5000, suitable for a 10,000-block world border centered at 0,0.
To target the Nether, use
`/execute in minecraft:the_nether run dodosmpplugin pregen start 5000`.
Nether radii use local block coordinates, without an 8:1 conversion. The console
uses the Overworld unless a different dimension is selected with `/execute in`.

Chunks intersecting the interior of the requested area are processed from the
center outward. Because 0,0 lies at a chunk corner, even a one-block radius
includes four chunks. Whole chunks are generated; vanilla generation also needs
neighboring chunks outside the target area. Generation reaches `FULL` status,
including terrain, structures, features and lighting, and reuses existing chunks.
The world border is not changed and does not limit the requested area.

One pregeneration job runs at a time across the server. It submits at most four
requests per tick, with a 2 ms submission budget and at most eight requests in
flight. Generation itself also costs server CPU, memory and disk space; the
submission budget is not a limit on all generation work. Temporary loading
tickets keep requests alive without forcing entity/block ticking, and are
released before completed chunks are counted. The area iterator does not retain
a list of all chunk coordinates. Progress is reported every 30 seconds and on
request. Pausing stops new requests; pending requests may finish. Cancellation
keeps generated chunks and waits for pending requests before another job can
start. A chunk error stops new requests and reports an incomplete result. While
generating or draining pending requests, the job prevents Minecraft's automatic
empty-server pause. A paused job with no pending work allows the normal pause
policy again; no server properties are changed.

Generated chunks are saved through normal unloading and server saves. The tool
does not force a global save; `/save-all flush` can be used after completion.
Pause/resume state lasts only for the current server session. Stopping the
server ends the job; after a restart, rerun the same command to cover the area,
reusing chunks that have already been saved.

## World border structure survey

Operators can run `/dodosmpplugin worldborder calculate <count> [radius] [skip_variants]` to
find a border diameter containing at least `count` complete copies of every
generatable structure ID (including variants) in each loaded dimension.
For example, `/dodosmpplugin worldborder calculate 3 10000` searches a square
extending 10,000 blocks in each direction from each dimension's current border
center. The default radius is 10,000; accepted radii are 16–100,000 blocks and
counts are 1–1,000. Nether coordinates are local blocks, without an 8:1 conversion.

Add the literal flag `skip_variants` to share a quota between variants of the same
vanilla structure family. For example,
`/dodosmpplugin worldborder calculate 3 10000 skip_variants` needs three ruined
portals in total in a dimension, instead of three of every portal variant there.
`/dodosmpplugin worldborder calculate 3 skip_variants` uses the default radius.
Variants are separate when the flag is omitted. Start and status messages show
the selected mode; progress, missing counts and limiting structure use group IDs.

Grouped families are ruined portals (including the Nether variant), villages,
mineshafts, shipwrecks and ocean ruins. Each dimension still has its own quotas.
Other structures, custom IDs and unrelated jigsaw structures such as bastions,
outposts, ancient cities and trial chambers remain separate. Every counted copy
still has its full bounding box checked. Once a family has enough copies, all of
its variant placements can be skipped. Actual structure IDs and start chunks
remain the identity of a copy, so repeated reads cannot inflate a shared count.

The survey visits seed placement cells in rings from each border center outward,
and stronghold candidates from nearer to farther. It reads real structure starts
and confirms the full bounding boxes of selected copies, including the outer edge
of the final block. Once `count` complete copies of a structure ID fit inside the
search area, that ID is ignored. A placement is skipped entirely when all of its
structure IDs have enough copies; shared placements continue for missing variants.
Only the selected copies determine the border: their farthest outer edge sets
the required diameter. It does not generate every candidate throughout the search
square to compute widths. Up to one extra speculative request per placement may
already be in flight when its quota is met; those results cannot increase counts
or enlarge the recommended border. Duplicate saved starts do not count twice.

It reports per-dimension diameters, centers, the limiting structure, and a common
diameter if every dimension succeeds. Missing copies and failed chunk reads
prevent a complete recommendation. A copy crossing the search area's edge does
not fill its quota. The recommendation fits the retained confirmed copies; the
quota-based early stop does not prove the absolute smallest border among every
possible selection of copies. Structures absent from the dimension's
generator/biomes are excluded; dungeons, geodes and other worldgen features that
are not registered structures are not counted. Existing damaged structures are
counted by saved bounding boxes; individual placed blocks are not inspected.

Use `/dodosmpplugin worldborder status` for progress and
`/dodosmpplugin worldborder cancel` to stop. One survey runs at a time; it also
reports progress every 30 seconds. Work is incremental, with at most 16 pending
chunk requests and a 2 ms budget for submitting new requests each tick. Random
spread structures are calculated directly from their seed-based placement cells;
strongholds use their precomputed ring positions. The survey no longer tests
every placement at every chunk coordinate. Frequency reduction, exclusion zones
and negative coordinates are preserved. Custom placement classes use a grid
fallback, also subject to per-type quotas. Progress includes cells skipped after
their quota is met and reports completed types and checked chunks separately.
No world-size list of candidates is retained.
Placement candidates are still verified against actual saved/generated starts
and loaded only to `STRUCTURE_STARTS`, which
can create and save new chunk metadata and still costs CPU/disk time. Cancelling
stops further requests; up to 16 already submitted requests can finish.
No border changes are applied automatically. Use the reported `/worldborder`
commands in the corresponding dimension to apply a result. Rerun after changing
world generation data or when a larger search area is needed.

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
Item swaps also retain this reversed shield direction while the scythe is the
active range item or the equipment snapshot still supplying vanilla attributes.
Hotbar swaps stop main-hand use immediately, so the latter covers attacks before
the next equipment update, including the mace's separate smash damage type.
Disabling scythes disables this shield behavior too.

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

## Shop

`shop` is enabled by default and can be toggled immediately:

```mcfunction
/dodosmpplugin enable shop
/dodosmpplugin disable shop
/shop
/shop balance
/shop pay <player> <amount>
/shop buy shulker_box
/shop buy elytra
```

Players earn **1 coin per 5 active minutes** (6000 server ticks). Balances and partial
intervals are stored by UUID in the world's `data/dodosmp_shop.dat`, survive restarts
and reconnects, and pause while the module is disabled. Dead players and spectators
do not earn coins. After 60 seconds without changed movement input, looking, or a
block/item/entity/inventory interaction, reward time pauses until activity resumes.
Passive travel in water/minecarts and an indefinitely held key alone do not keep a
player active. This is an inactivity heuristic, not protection against activity bots.

The initial products are a permanent **shulker box for 12 coins** and an **elytra for
48 coins**. The purchased elytra is unbreakable and expires **24 real hours after
purchase**, including offline time and server downtime. Its UTC expiry is shown in
the tooltip. The timestamp travels with the item through trading, containers and
restarts; unloaded items disappear on their next server access. Expiry remains in
force when the shop is disabled. Ordinary elytras are unaffected.

Payments require an online recipient and a positive whole-number amount; self
payments and overdrafts are rejected. Purchases require a free inventory slot and
never drop the purchase on the ground because the inventory is full.

## Bot players (1.2.12)

Operators can create a physical, idle server-side player at their command position:

```mcfunction
/dodosmpplugin bot spawn Notch
/dodosmpplugin bot spawn Notch stunslam_practice
/dodosmpplugin bot list
/dodosmpplugin bot remove Notch
/dodosmpplugin bot clear
```

`spawn` accepts a Minecraft name (1–16 letters, numbers or underscores). It looks
up the real account and its signed skin through Minecraft's profile services in
the background, including on offline-mode servers. If the account does not exist,
the service fails, or the lookup takes over 15 seconds, the bot gets a default
skin. The command reports whether a player skin was found. A bot uses a separate
UUID and never loads/saves a real player's inventory, permissions or player data.
Its synthetic UUID is excluded from the username cache.

Bots have vanilla player physics, collisions, gravity, knockback, water movement,
health and damage. They appear in the player list and work with vanilla clients.
The optional AI argument after the name accepts `idle` (default) or
`stunslam_practice`. The practice bot receives an offhand shield, holds it up,
and looks at the nearest living, non-spectator real player in its dimension,
including eye height. It does not walk or attack. Shield activation delay,
durability and stun cooldown remain vanilla; it raises the shield again when
the cooldown ends. Other bots are ignored. `/dodosmpplugin bot list` shows each
bot's selected AI. Up to 64 bots / pending requests are allowed;
removing a pending bot cancels its spawn. Names are unique ignoring case, and a
real player joining with the same name removes the bot. Dead bots are removed;
bots are temporary and do not respawn or survive a restart. Disabling the `bots`
feature removes all bots and cancels pending requests:

```mcfunction
/dodosmpplugin disable bots
/dodosmpplugin enable bots
```

`/execute positioned ... run dodosmpplugin bot spawn <name>` can select a spawn
position; `/execute in ...` selects the dimension. Server-controlled bots bypass
client anti-cheat checks. Existing player attributes and swapping are unchanged.
Future AI can implement `bot/BotController` and install it with
`BotPlayer.setController(...)`; its server-thread tick runs before vanilla player
physics. `BotController.IDLE` is the default.

Bot physics and lifecycle regression test (Java 25):

```bash
./gradlew runGameTest -PgameTestFilter='dodosmp-plugin-tests:bot_tests_*'
```

Version 1.2.10 preserves melee knockback on bots after vanilla sends the motion
packet. Bots keep the server-computed impulse instead of restoring the pre-hit
velocity for a client to apply. Sword knockback, Knockback enchantments and
elevated scythe pulls are covered by real melee attacks in the bot game tests.

Administrators (op level 2+) and the server console can adjust shop coins:

```mcfunction
/dodosmpplugin settings add money <player> <amount>
/dodosmpplugin settings remove money <player> <amount>
```

Use an online player's name or a UUID (also works offline). Amounts must be positive
whole numbers. Removing more than the balance or adding beyond the maximum balance
is rejected without changing the account. These commands work even with `shop`
disabled, preserve unfinished playtime and persist with the world's shop data.

Additional shop products:

| Command | Purchase | Price |
| --- | --- | --- |
| `/shop buy experience_bottle` | 16 bottles o' enchanting | 2 coins |
| `/shop buy sponge` | 1 dry sponge | 6 coins |
| `/shop buy rename <name>` | Rename the main-hand item/stack | 5 coins |

Example: `/shop buy rename &bIce &6Sword` gives the held item a name with aqua and
gold text. Use `&0`–`&9` and `&a`–`&f` for colors (uppercase works too); `&r` resets
the color. Names can contain spaces and 1–50 visible characters; formatting codes
do not count toward that limit. The service replaces only the item's custom name,
preserving its other components, enchantments, quantity and any shop elytra expiry.
Renaming works with a full inventory; XP bottles and sponges require a free slot.
Missing/invalid names, empty hands, insufficient balance and a disabled shop do not
charge coins or change the item. These products also appear in `/shop` and purchase
completion suggestions.

Shop prices can be changed immediately by an operator (level 2+) or the console:

```mcfunction
/dodosmpplugin settings set shop price <item> <price>
/dodosmpplugin settings set shop price sponge 10
/dodosmpplugin settings list shop
/dodosmpplugin settings list shop price sponge
/shop prices
```

Supported IDs: `shulker_box`, `elytra`, `experience_bottle`, `sponge`, `rename`.
Prices are positive integers (1–2147483647 coins). The XP price is for the entire
16-bottle pack; the rename price is for one rename. Admin price commands work even
when the shop is disabled. Prices persist as `shop_price_<item>` entries in
`numeric_settings` in `config/dodosmp.json`; missing entries retain the original
default prices. Every purchase, `/shop` and `/shop prices` reads the current price,
so neither a restart nor `/reload` is needed.
