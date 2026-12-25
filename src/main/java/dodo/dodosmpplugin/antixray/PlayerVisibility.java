package dodo.dodosmpplugin.antixray;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Short-lived world lookup cache. Never loads or generates a chunk for a visibility query. */
public final class PlayerVisibility implements VisibilityRay.Occlusion {
    public enum Result { VISIBLE, HIDDEN, DEFERRED }
    private final ServerLevel level;
    private final Vec3 eye;
    private final VisibilityBudget budget;
    private final Long2ObjectOpenHashMap<LevelChunk> chunks = new Long2ObjectOpenHashMap<>();
    private double rayX, rayY, rayZ;
    private int lastChunkX = Integer.MIN_VALUE, lastChunkZ;
    private LevelChunk lastChunk;

    public PlayerVisibility(ServerPlayer player) {
        this(player, null);
    }

    public PlayerVisibility(ServerPlayer player, VisibilityBudget budget) {
        level = player.level();
        eye = player.getCamera().getEyePosition();
        this.budget = budget;
    }

    public BlockState state(int x, int y, int z) {
        if (budget != null) budget.visit();
        if (level.isOutsideBuildHeight(y)) return Blocks.AIR.defaultBlockState();
        int cx = x >> 4, cz = z >> 4;
        if (cx != lastChunkX || cz != lastChunkZ) {
            long key = ChunkPos.asLong(cx, cz);
            if (!chunks.containsKey(key)) chunks.put(key, level.getChunkSource().getChunkNow(cx, cz));
            lastChunk = chunks.get(key);
            lastChunkX = cx;
            lastChunkZ = cz;
        }
        return lastChunk == null ? Blocks.BEDROCK.defaultBlockState()
                : lastChunk.getSection(level.getSectionIndex(y)).getBlockState(x & 15, y & 15, z & 15);
    }

    @Override
    public boolean blocks(int x, int y, int z) {
        // Full opaque cubes block sight; glass, water, leaves and partial blocks
        // remain transparent so windows and stairs don't turn into opaque walls.
        return state(x, y, z).isSolidRender();
    }

    public boolean block(int x, int y, int z) {
        return queryBlock(x, y, z) == Result.VISIBLE;
    }

    public Result queryBlock(int x, int y, int z) {
        try {
            return blockUnchecked(x, y, z) ? Result.VISIBLE : Result.HIDDEN;
        } catch (VisibilityBudget.Exhausted exhausted) {
            return Result.DEFERRED;
        }
    }

    private boolean blockUnchecked(int x, int y, int z) {
        if (x == (int) Math.floor(eye.x) && y == (int) Math.floor(eye.y)
                && z == (int) Math.floor(eye.z)) return true;
        if (blocks(x - 1, y, z) && blocks(x + 1, y, z)
                && blocks(x, y - 1, z) && blocks(x, y + 1, z)
                && blocks(x, y, z - 1) && blocks(x, y, z + 1)) return false;
        if (point(x + .5, y + .5, z + .5)) return true;
        // Sample the observer-facing faces as well, including partially visible
        // blocks at doorways and corners. All samples stay inside this block.
        return point(x + (eye.x < x + .5 ? .001 : .999), y + .5, z + .5)
                || point(x + .5, y + (eye.y < y + .5 ? .001 : .999), z + .5)
                || point(x + .5, y + .5, z + (eye.z < z + .5 ? .001 : .999));
    }

    public boolean entity(Entity entity) {
        return queryEntity(entity) == Result.VISIBLE;
    }

    public Result queryEntity(Entity entity) {
        try {
            return entityUnchecked(entity) ? Result.VISIBLE : Result.HIDDEN;
        } catch (VisibilityBudget.Exhausted exhausted) {
            return Result.DEFERRED;
        }
    }

    private boolean entityUnchecked(Entity entity) {
        AABB box = entity.getBoundingBox().deflate(.001);
        double centerY = (box.minY + box.maxY) * .5;
        if (!blocks((int) Math.floor(entity.getX()), (int) Math.floor(centerY), (int) Math.floor(entity.getZ()))
                && point(entity.getX(), centerY, entity.getZ())) return true;
        for (int corner = 0; corner < 8; corner++) {
            double x = (corner & 1) == 0 ? box.minX : box.maxX;
            double y = (corner & 2) == 0 ? box.minY : box.maxY;
            double z = (corner & 4) == 0 ? box.minZ : box.maxZ;
            // Entities embedded in an opaque block aren't visible surfaces.
            if (!blocks((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z))
                    && point(x, y, z)) return true;
        }
        return false;
    }

    /** A fully opaque rectangle between eye and box proves the WHOLE box hidden.
     * Unlike sampling a few rays, this cannot miss a doorway through the plane. */
    public Result sectionHidden(int minX, int minY, int minZ) {
        try {
            for (int axis = 0; axis < 3; axis++) {
                double observer = coordinate(eye.x, eye.y, eye.z, axis);
                int min = axis == 0 ? minX : axis == 1 ? minY : minZ;
                int sign = observer < min ? 1 : observer >= min + 16 ? -1 : 0;
                if (sign == 0) continue;
                int start = (int) Math.floor(observer);
                for (int distance = 1; distance <= 3; distance++) {
                    int planeCell = start + sign * distance;
                    double plane = planeCell + .5;
                    if (sign > 0 ? plane >= min : plane <= min + 16) break;
                    double lowA = Double.POSITIVE_INFINITY, highA = Double.NEGATIVE_INFINITY;
                    double lowB = Double.POSITIVE_INFINITY, highB = Double.NEGATIVE_INFINITY;
                    for (int corner = 0; corner < 8; corner++) {
                        double x = minX + ((corner & 1) == 0 ? 0 : 16);
                        double y = minY + ((corner & 2) == 0 ? 0 : 16);
                        double z = minZ + ((corner & 4) == 0 ? 0 : 16);
                        double t = (plane - observer) / (coordinate(x, y, z, axis) - observer);
                        double a = axis == 0 ? eye.y + (y - eye.y) * t : eye.x + (x - eye.x) * t;
                        double b = axis == 2 ? eye.y + (y - eye.y) * t : eye.z + (z - eye.z) * t;
                        lowA = Math.min(lowA, a); highA = Math.max(highA, a);
                        lowB = Math.min(lowB, b); highB = Math.max(highB, b);
                    }
                    int a0 = (int) Math.floor(lowA - 1e-7), a1 = (int) Math.floor(highA + 1e-7);
                    int b0 = (int) Math.floor(lowB - 1e-7), b1 = (int) Math.floor(highB + 1e-7);
                    if ((long) (a1 - a0 + 1) * (b1 - b0 + 1) > 256) continue;
                    boolean solid = true;
                    for (int a = a0; a <= a1 && solid; a++) for (int b = b0; b <= b1; b++) {
                        int x = axis == 0 ? planeCell : a;
                        int y = axis == 0 ? a : axis == 1 ? planeCell : b;
                        int z = axis == 2 ? planeCell : b;
                        if (!blocks(x, y, z)) { solid = false; break; }
                    }
                    if (solid) return Result.HIDDEN;
                }
            }
            return Result.VISIBLE; // Potentially visible: individual cells still require rays.
        } catch (VisibilityBudget.Exhausted exhausted) {
            return Result.DEFERRED;
        }
    }

    private static double coordinate(double x, double y, double z, int axis) {
        return axis == 0 ? x : axis == 1 ? y : z;
    }

    private boolean point(double x, double y, double z) {
        rayX = x;
        rayY = y;
        rayZ = z;
        // Traverse from the eye: a nearby wall rejects whole distant rooms
        // quickly, instead of walking through their hidden air first.
        // Teleports/spectator cameras can be far above build height. The part
        // of a ray outside the world's vertical bounds is always empty.
        double dy = y - eye.y;
        double start = 0, end = 1;
        if (dy != 0) {
            double a = (level.getMinY() - .001 - eye.y) / dy;
            double b = (level.getMaxY() + .001 - eye.y) / dy;
            start = Math.max(0, Math.min(a, b));
            end = Math.min(1, Math.max(a, b));
            if (start >= end) return true;
        } else if (eye.y < level.getMinY() || eye.y >= level.getMaxY()) return true;
        return VisibilityRay.clear(eye.x + (x - eye.x) * start, eye.y + dy * start, eye.z + (z - eye.z) * start,
                eye.x + (x - eye.x) * end, eye.y + dy * end, eye.z + (z - eye.z) * end, this::occludes);
    }

    private boolean occludes(int x, int y, int z) {
        BlockState state = state(x, y, z);
        if (state.isSolidRender()) return true;
        if (partialOccluder(state)) {
            BlockPos pos = new BlockPos(x, y, z);
            return state.getShape(level, pos).clip(new Vec3(rayX, rayY, rayZ), eye, pos) != null;
        }
        return false;
    }

    private static boolean partialOccluder(BlockState state) {
        return state.canOcclude() || state.getBlock() instanceof DoorBlock || state.getBlock() instanceof TrapDoorBlock;
    }

    public static boolean sameOcclusion(BlockState before, BlockState after) {
        if (before == after || before.isSolidRender() && after.isSolidRender()) return true;
        return !before.isSolidRender() && !after.isSolidRender() && !partialOccluder(before) && !partialOccluder(after);
    }

    public static BlockState cover(int y, int minY) {
        if (y < minY + 5) return Blocks.BEDROCK.defaultBlockState();
        if (y < 0) return Blocks.DEEPSLATE.defaultBlockState();
        if (y < 60) return Blocks.STONE.defaultBlockState();
        if (y < 63) return Blocks.DIRT.defaultBlockState();
        if (y == 63) return Blocks.GRASS_BLOCK.defaultBlockState();
        return Blocks.AIR.defaultBlockState();
    }
}
