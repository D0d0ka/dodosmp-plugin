package dodo.dodosmpplugin.farlands;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.EnumSet;
import java.util.Comparator;

/** Chunk-local disposable terrain: no neighboring chunks, structure registries or mutable caches. */
public final class FarlandsTerrain {
    public static final int BAND_WIDTH = 256;
    public enum Layer { CLASSIC, PILLARS, SIDEWAYS, RANDOM, TERRACES }
    public enum Structure { NONE, HOUSE, TOWER, RUIN, LIBRARY, WORKSHOP, CHAPEL, GREENHOUSE }
    // Broad vanilla palette, excluding blocks that fall, tick, emit light/signals or
    // require block entities. Random terrain stays inert and inexpensive.
    private static final BlockState[] RANDOM_BLOCKS = BuiltInRegistries.BLOCK.stream()
            .filter(block -> BuiltInRegistries.BLOCK.getKey(block).getNamespace().equals("minecraft"))
            .filter(block -> !(block instanceof FallingBlock) && block != Blocks.TNT)
            .map(block -> block.defaultBlockState())
            .filter(state -> state.isSolidRender() && !state.hasBlockEntity() && !state.isRandomlyTicking()
                    && !state.isSignalSource() && state.getLightEmission() == 0)
            .sorted(Comparator.comparing(state -> BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString()))
            .toArray(BlockState[]::new);
    private FarlandsTerrain() {}

    /** Square rings follow the first fully exterior chunks on all four sides. */
    public static Layer layer(WorldBorder border, ChunkPos pos) {
        int minX = (int) Math.floor(border.getMinX() / 16.0);
        int maxX = (int) Math.ceil(border.getMaxX() / 16.0) - 1;
        int minZ = (int) Math.floor(border.getMinZ() / 16.0);
        int maxZ = (int) Math.ceil(border.getMaxZ() / 16.0) - 1;
        int depth = Math.max(Math.max(minX - pos.x, pos.x - maxX), Math.max(minZ - pos.z, pos.z - maxZ)) - 1;
        return Layer.values()[Math.floorMod(Math.max(0, depth) / (BAND_WIDTH / 16), Layer.values().length)];
    }

    private static long hash(long value) {
        value = (value ^ value >>> 33) * 0xff51afd7ed558ccdL;
        value = (value ^ value >>> 33) * 0xc4ceb9fe1a85ec53L;
        return value ^ value >>> 33;
    }

    private static double noise(long seed, int x, int y, int z) {
        long value = hash(seed ^ (long) x * 341873128712L ^ (long) z * 132897987541L ^ (long) y * 42317861L);
        return (value >>> 11) * 0x1.0p-52 - 1.0;
    }

    private static double smooth(double value) { return value * value * (3 - 2 * value); }
    private static double lerp(double a, double b, double amount) { return a + (b - a) * amount; }
    private static double ridge(long seed, int x, int z) {
        int gx = Math.floorDiv(x, 32), gz = Math.floorDiv(z, 32);
        double tx = smooth(Math.floorMod(x, 32) / 32.0), tz = smooth(Math.floorMod(z, 32) / 32.0);
        return lerp(lerp(noise(seed, gx, 0, gz), noise(seed, gx + 1, 0, gz), tx),
                lerp(noise(seed, gx, 0, gz + 1), noise(seed, gx + 1, 0, gz + 1), tx), tz);
    }

    /** Preserve the previous pillar band's exact height formula. */
    public static int pillarTop(long seed, int x, int z, int minY, int height) {
        long h = seed ^ (long) Math.floorDiv(x, 4) * 341873128712L ^ (long) Math.floorDiv(z, 4) * 132897987541L;
        h = (h ^ h >>> 33) * 0xff51afd7ed558ccdL;
        return Math.min(minY + height - 33, Math.max(minY + 40, 100 + (int) (h & 127)));
    }

    public static Structure structure(long seed, ChunkPos pos) {
        long choice = hash(seed ^ (long) pos.x * 341873128712L ^ (long) pos.z * 132897987541L ^ 0x5deece66dL);
        if ((choice & 7) != 0) return Structure.NONE;
        return Structure.values()[1 + (int) ((choice >>> 8) % (Structure.values().length - 1))];
    }

    private static BlockState randomBlock(long seed, int x, int y, int z) {
        long value = hash(seed ^ (long) x * 341873128712L ^ (long) z * 132897987541L ^ (long) y * 42317861L);
        return RANDOM_BLOCKS[(int) ((value & Long.MAX_VALUE) % RANDOM_BLOCKS.length)];
    }

    public static void generate(ServerLevel level, ChunkAccess chunk) {
        Layer layer = layer(level.getWorldBorder(), chunk.getPos());
        if (layer == Layer.SIDEWAYS || layer == Layer.TERRACES) {
            if (layer == Layer.SIDEWAYS) FarlandsPatterns.slices(level, chunk);
            else FarlandsPatterns.terraces(level, chunk);
            Heightmap.primeHeightmaps(chunk, EnumSet.allOf(Heightmap.Types.class));
            return;
        }
        int bottom = chunk.getMinY(), height = chunk.getHeight(), ceiling = bottom + height;
        int floor = Math.min(ceiling - 1, Math.max(bottom + 8, 63));
        long seed = level.getSeed();
        boolean overworld = level.dimension().equals(Level.OVERWORLD);
        BlockState material = level.dimension().equals(Level.NETHER) ? Blocks.NETHERRACK.defaultBlockState()
                : level.dimension().equals(Level.END) ? Blocks.END_STONE.defaultBlockState() : Blocks.STONE.defaultBlockState();
        Density density = layer == Layer.CLASSIC ? new Density(seed, chunk) : null;
        var pos = new BlockPos.MutableBlockPos();
        for (int lx = 0; lx < 16; lx++) for (int lz = 0; lz < 16; lz++) {
            int x = chunk.getPos().getMinBlockX() + lx, z = chunk.getPos().getMinBlockZ() + lz;
            int pillarsTop = pillarTop(seed, x, z, bottom, height);
            double ridge = density == null ? 0 : ridge(seed, x, z);
            int classicTop = Math.min(ceiling - 25, floor + 190 + (int) (ridge * 28));
            int top = layer == Layer.CLASSIC ? classicTop : pillarsTop;
            boolean pillar = Math.floorMod(x, 8) < 3 || Math.floorMod(z, 8) < 3;
            int actualTop = bottom;
            // Reuse a coarse 4x8x4 lattice; no hashing or trigonometry per voxel.
            for (int slab = bottom; slab <= top; slab += 8) {
                double lower = density == null ? 0 : density.column(lx, slab - bottom, lz);
                double upper = density == null ? 0 : density.column(lx, slab - bottom + 8, lz);
                for (int y = slab; y < slab + 8 && y <= top; y++) {
                    boolean shelves = y <= pillarsTop && (pillar || Math.floorMod(y - floor, 24) <= 4);
                    boolean classic = density != null && y <= classicTop
                            && ridge * .7 + lerp(lower, upper, smooth((y - slab) / 8.0)) * 1.1 + density.waves[y - bottom] > -.12;
                    boolean solid = y <= floor || switch (layer) {
                        case CLASSIC -> classic;
                        case PILLARS, RANDOM -> shelves;
                        case SIDEWAYS, TERRACES -> false; // Generated by the dedicated patterns above.
                    };
                    if (!solid) continue;
                    chunk.setBlockState(pos.set(x, y, z), y == bottom ? Blocks.BEDROCK.defaultBlockState()
                            : layer == Layer.RANDOM ? randomBlock(seed, x, y, z) : material);
                    actualTop = y;
                }
            }
            if (overworld && layer == Layer.CLASSIC) {
                chunk.setBlockState(pos.set(x, actualTop, z), Blocks.GRASS_BLOCK.defaultBlockState());
                for (int depth = 1; depth <= 2 && actualTop - depth > bottom; depth++) {
                    pos.set(x, actualTop - depth, z);
                    if (!chunk.getBlockState(pos).isAir()) chunk.setBlockState(pos, Blocks.DIRT.defaultBlockState());
                }
            }
        }
        Heightmap.primeHeightmaps(chunk, EnumSet.allOf(Heightmap.Types.class));
    }

    /** At most 25*(height/8+2) lattice values, private to this generation call. */
    private static final class Density {
        final double[] grid;
        final double[] waves;
        final int rows;
        Density(long seed, ChunkAccess chunk) {
            rows = (chunk.getHeight() + 7) / 8 + 2;
            grid = new double[25 * rows];
            waves = new double[chunk.getHeight()];
            int ox = Math.floorDiv(chunk.getPos().getMinBlockX(), 4), oz = Math.floorDiv(chunk.getPos().getMinBlockZ(), 4);
            int oy = Math.floorDiv(chunk.getMinY(), 8);
            for (int y = 0; y < rows; y++) for (int z = 0; z < 5; z++) for (int x = 0; x < 5; x++)
                grid[y * 25 + z * 5 + x] = noise(seed ^ 0x9e3779b97f4a7c15L, ox + x, oy + y, oz + z);
            for (int y = 0; y < waves.length; y++) {
                int worldY = y + chunk.getMinY();
                waves[y] = Math.sin(worldY * .13) * .35 + Math.sin(worldY * .047) * .2;
            }
        }
        double column(int x, int y, int z) {
            int offset = (y / 8) * 25 + (z / 4) * 5 + x / 4;
            double tx = smooth((x & 3) / 4.0), tz = smooth((z & 3) / 4.0);
            return lerp(lerp(grid[offset], grid[offset + 1], tx), lerp(grid[offset + 5], grid[offset + 6], tx), tz);
        }
    }

    /** One furnished building per selected chunk; no templates, loot or neighbor writes. */
    static void build(ChunkAccess chunk, Structure kind, int ground) {
        if (kind == Structure.NONE || chunk.getHeight() < 48) return;
        ground = Math.min(ground, chunk.getMinY() + chunk.getHeight() - 16);
        for (int x = 3; x <= 12; x++) for (int z = 3; z <= 12; z++) {
            for (int y = ground - 2; y <= ground; y++) put(chunk, x, y, z, Blocks.COBBLESTONE.defaultBlockState());
            for (int y = ground + 1; y <= ground + 12; y++) put(chunk, x, y, z, Blocks.AIR.defaultBlockState());
        }
        switch (kind) {
            case HOUSE -> house(chunk, ground);
            case TOWER -> tower(chunk, ground);
            case RUIN -> ruin(chunk, ground);
            case LIBRARY -> library(chunk, ground);
            case WORKSHOP -> workshop(chunk, ground);
            case CHAPEL -> chapel(chunk, ground);
            case GREENHOUSE -> greenhouse(chunk, ground);
            default -> { }
        }
    }

    private static void house(ChunkAccess chunk, int ground) {
        for (int x = 4; x <= 11; x++) for (int z = 4; z <= 11; z++) {
            put(chunk, x, ground, z, Blocks.OAK_PLANKS.defaultBlockState());
            boolean corner = (x == 4 || x == 11) && (z == 4 || z == 11);
            for (int y = 1; y <= 4; y++) if (x == 4 || x == 11 || z == 4 || z == 11) {
                boolean window = (y == 2 || y == 3) && ((x == 7 || x == 8) && z == 11 || (z == 7 || z == 8) && (x == 4 || x == 11));
                put(chunk, x, ground + y, z, corner ? Blocks.OAK_LOG.defaultBlockState()
                        : window ? Blocks.GLASS.defaultBlockState() : Blocks.OAK_PLANKS.defaultBlockState());
            }
        }
        var door = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.NORTH);
        put(chunk, 7, ground + 1, 4, door.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER));
        put(chunk, 7, ground + 2, 4, door.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
        for (int x = 3; x <= 12; x++) {
            int roof = ground + 5 + Math.min(x - 3, 12 - x);
            for (int z = 3; z <= 12; z++) put(chunk, x, roof, z,
                    Blocks.SPRUCE_STAIRS.defaultBlockState().setValue(net.minecraft.world.level.block.StairBlock.FACING,
                            x < 8 ? Direction.EAST : Direction.WEST));
            for (int y = ground + 5; y < roof; y++) {
                put(chunk, x, y, 4, Blocks.OAK_PLANKS.defaultBlockState());
                put(chunk, x, y, 11, Blocks.OAK_PLANKS.defaultBlockState());
            }
        }
        for (int x = 5; x <= 10; x++) put(chunk, x, ground + 5, 8, Blocks.OAK_LOG.defaultBlockState()
                .setValue(net.minecraft.world.level.block.RotatedPillarBlock.AXIS, Direction.Axis.X));
        put(chunk, 8, ground + 4, 8, Blocks.LANTERN.defaultBlockState().setValue(net.minecraft.world.level.block.LanternBlock.HANGING, true));
        bed(chunk, 9, ground + 1, 9);
        table(chunk, 6, ground + 1, 6);
        put(chunk, 5, ground + 1, 6, seat(Direction.EAST));
        put(chunk, 7, ground + 1, 6, seat(Direction.WEST));
        for (int x = 7; x <= 8; x++) for (int z = 7; z <= 8; z++) put(chunk, x, ground + 1, z, Blocks.RED_CARPET.defaultBlockState());
        put(chunk, 10, ground + 1, 5, Blocks.BARREL.defaultBlockState());
        put(chunk, 5, ground + 1, 10, Blocks.FURNACE.defaultBlockState());
        put(chunk, 6, ground + 1, 10, Blocks.CRAFTING_TABLE.defaultBlockState());
        put(chunk, 5, ground + 1, 9, Blocks.BOOKSHELF.defaultBlockState());
        for (int y = 2; y <= 10; y++) put(chunk, 5, ground + y, 10, Blocks.BRICKS.defaultBlockState());
        put(chunk, 7, ground, 3, Blocks.STONE_BRICK_STAIRS.defaultBlockState().setValue(net.minecraft.world.level.block.StairBlock.FACING, Direction.SOUTH));
    }

    private static void tower(ChunkAccess chunk, int ground) {
        for (int x = 4; x <= 11; x++) for (int z = 4; z <= 11; z++) {
            boolean wall = x == 4 || x == 11 || z == 4 || z == 11;
            for (int y = 1; y <= 10; y++) if (wall || y == 4 || y == 8) {
                if (y <= 2 && x == 7 && z == 4 || y % 4 == 2 && x == 8 && z == 11) continue;
                put(chunk, x, ground + y, z, wall ? Blocks.STONE_BRICKS.defaultBlockState() : Blocks.SPRUCE_PLANKS.defaultBlockState());
            }
            if (wall && (x + z) % 2 == 0) put(chunk, x, ground + 11, z, Blocks.STONE_BRICKS.defaultBlockState());
        }
        // A ladder shaft makes every floor and the crenellated roof accessible.
        for (int x = 4; x <= 11; x++) for (int z = 4; z <= 11; z++) put(chunk, x, ground + 11, z, Blocks.SPRUCE_PLANKS.defaultBlockState());
        for (int x = 4; x <= 11; x++) for (int z = 4; z <= 11; z++) {
            if ((x == 4 || x == 11 || z == 4 || z == 11) && (x + z) % 2 == 0)
                put(chunk, x, ground + 12, z, Blocks.STONE_BRICK_WALL.defaultBlockState());
        }
        for (int y = 1; y <= 11; y++) put(chunk, 10, ground + y, 10, Blocks.LADDER.defaultBlockState()
                .setValue(net.minecraft.world.level.block.LadderBlock.FACING, Direction.WEST));
        put(chunk, 11, ground + 11, 10, Blocks.STONE_BRICKS.defaultBlockState());
        for (int floor : new int[]{0, 4, 8}) {
            put(chunk, 5, ground + floor + 1, 5, Blocks.LANTERN.defaultBlockState());
            put(chunk, 5, ground + floor + 1, 9, Blocks.BARREL.defaultBlockState());
            put(chunk, 6, ground + floor + 1, 9, Blocks.BOOKSHELF.defaultBlockState());
        }
        table(chunk, 8, ground + 1, 8);
        put(chunk, 7, ground + 1, 8, seat(Direction.EAST));
    }

    private static void ruin(ChunkAccess chunk, int ground) {
        for (int x = 4; x <= 11; x++) for (int z = 4; z <= 11; z++) {
            if (x != 4 && x != 11 && z != 4 && z != 11) continue;
            int height = 1 + (int) (hash((long) chunk.getPos().x * 341873128712L ^ (long) chunk.getPos().z * 132897987541L ^ x * 31L ^ z) & 3);
            for (int y = 1; y <= height; y++) put(chunk, x, ground + y, z,
                    (x + z + y) % 3 == 0 ? Blocks.MOSSY_STONE_BRICKS.defaultBlockState() : Blocks.CRACKED_STONE_BRICKS.defaultBlockState());
        }
        for (int x : new int[]{5, 10}) {
            for (int y = 1; y <= 6; y++) put(chunk, x, ground + y, 8, Blocks.CHISELED_STONE_BRICKS.defaultBlockState());
        }
        for (int x = 5; x <= 10; x++) put(chunk, x, ground + 7, 8, Blocks.STONE_BRICK_SLAB.defaultBlockState());
        for (int x = 5; x <= 10; x++) for (int z = 5; z <= 10; z++) {
            if ((x + z) % 3 == 0) put(chunk, x, ground, z, Blocks.MOSSY_STONE_BRICKS.defaultBlockState());
        }
        put(chunk, 6, ground + 1, 10, Blocks.BARREL.defaultBlockState());
        put(chunk, 9, ground + 1, 10, Blocks.BOOKSHELF.defaultBlockState());
        put(chunk, 8, ground + 1, 8, Blocks.CHISELED_STONE_BRICKS.defaultBlockState());
        put(chunk, 8, ground + 2, 8, Blocks.LANTERN.defaultBlockState());
        put(chunk, 6, ground + 1, 6, seat(Direction.SOUTH));
        put(chunk, 9, ground + 1, 6, seat(Direction.SOUTH));
    }

    private static BlockState seat(Direction direction) {
        return Blocks.SPRUCE_STAIRS.defaultBlockState().setValue(net.minecraft.world.level.block.StairBlock.FACING, direction);
    }

    private static void table(ChunkAccess chunk, int x, int y, int z) {
        put(chunk, x, y, z, Blocks.OAK_FENCE.defaultBlockState());
        put(chunk, x, y + 1, z, Blocks.OAK_PRESSURE_PLATE.defaultBlockState());
    }

    private static void bed(ChunkAccess chunk, int x, int y, int z) {
        var state = Blocks.RED_BED.defaultBlockState().setValue(BedBlock.FACING, Direction.SOUTH);
        put(chunk, x, y, z, state.setValue(BedBlock.PART, BedPart.FOOT));
        put(chunk, x, y, z + 1, state.setValue(BedBlock.PART, BedPart.HEAD));
    }

    private static void hall(ChunkAccess chunk, int ground, BlockState walls, BlockState roof) {
        for (int x = 4; x <= 11; x++) for (int z = 4; z <= 11; z++) {
            put(chunk, x, ground, z, Blocks.SPRUCE_PLANKS.defaultBlockState());
            for (int y = 1; y <= 5; y++) if (x == 4 || x == 11 || z == 4 || z == 11) {
                boolean window = (y == 2 || y == 3) && ((x == 7 || x == 8) || (z == 7 || z == 8));
                put(chunk, x, ground + y, z, window ? Blocks.GLASS.defaultBlockState() : walls);
            }
            put(chunk, x, ground + 6, z, roof);
        }
        var door = Blocks.SPRUCE_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.NORTH);
        put(chunk, 7, ground + 1, 4, door.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER));
        put(chunk, 7, ground + 2, 4, door.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
        put(chunk, 8, ground + 5, 8, Blocks.LANTERN.defaultBlockState().setValue(net.minecraft.world.level.block.LanternBlock.HANGING, true));
    }

    private static void library(ChunkAccess chunk, int ground) {
        hall(chunk, ground, Blocks.DARK_OAK_PLANKS.defaultBlockState(), Blocks.DARK_OAK_SLAB.defaultBlockState());
        for (int z = 6; z <= 10; z++) for (int y = 1; y <= 3; y++) {
            put(chunk, 5, ground + y, z, Blocks.BOOKSHELF.defaultBlockState());
            put(chunk, 10, ground + y, z, Blocks.BOOKSHELF.defaultBlockState());
        }
        for (int z = 5; z <= 10; z++) put(chunk, 7, ground + 1, z, Blocks.BLUE_CARPET.defaultBlockState());
        put(chunk, 7, ground + 1, 9, Blocks.LECTERN.defaultBlockState());
        table(chunk, 8, ground + 1, 6);
        put(chunk, 9, ground + 1, 6, seat(Direction.WEST));
        put(chunk, 8, ground + 1, 10, Blocks.BARREL.defaultBlockState());
    }

    private static void workshop(ChunkAccess chunk, int ground) {
        hall(chunk, ground, Blocks.COBBLESTONE.defaultBlockState(), Blocks.CUT_COPPER_SLAB.defaultBlockState());
        put(chunk, 5, ground + 1, 6, Blocks.SMITHING_TABLE.defaultBlockState());
        put(chunk, 5, ground + 1, 7, Blocks.CRAFTING_TABLE.defaultBlockState());
        put(chunk, 5, ground + 1, 8, Blocks.STONECUTTER.defaultBlockState());
        put(chunk, 8, ground + 1, 8, Blocks.ANVIL.defaultBlockState());
        for (int x = 8; x <= 10; x++) put(chunk, x, ground + 1, 10, Blocks.FURNACE.defaultBlockState());
        for (int z = 5; z <= 7; z++) put(chunk, 10, ground + 1, z, Blocks.BARREL.defaultBlockState());
        for (int y = 2; y <= 9; y++) put(chunk, 9, ground + y, 10, Blocks.BRICKS.defaultBlockState());
    }

    private static void chapel(ChunkAccess chunk, int ground) {
        hall(chunk, ground, Blocks.STONE_BRICKS.defaultBlockState(), Blocks.DEEPSLATE_TILES.defaultBlockState());
        for (int y = 2; y <= 4; y++) put(chunk, 8, ground + y, 11, Blocks.PURPLE_STAINED_GLASS.defaultBlockState());
        for (int z : new int[]{6, 8}) for (int x : new int[]{5, 6, 9, 10}) put(chunk, x, ground + 1, z, seat(Direction.SOUTH));
        for (int z = 5; z <= 10; z++) put(chunk, 7, ground + 1, z, Blocks.RED_CARPET.defaultBlockState());
        for (int x = 6; x <= 9; x++) put(chunk, x, ground + 1, 10, Blocks.QUARTZ_SLAB.defaultBlockState());
        put(chunk, 8, ground + 2, 10, Blocks.LECTERN.defaultBlockState());
        for (int y = 7; y <= 10; y++) put(chunk, 7, ground + y, 5, Blocks.CHISELED_STONE_BRICKS.defaultBlockState());
        for (int x = 6; x <= 8; x++) put(chunk, x, ground + 9, 5, Blocks.CHISELED_STONE_BRICKS.defaultBlockState());
    }

    private static void greenhouse(ChunkAccess chunk, int ground) {
        hall(chunk, ground, Blocks.GLASS.defaultBlockState(), Blocks.GLASS.defaultBlockState());
        for (int x : new int[]{4, 11}) for (int z : new int[]{4, 11})
            for (int y = 1; y <= 6; y++) put(chunk, x, ground + y, z, Blocks.STRIPPED_OAK_LOG.defaultBlockState());
        for (int z = 5; z <= 10; z++) for (int x : new int[]{5, 6, 9, 10}) {
            put(chunk, x, ground, z, Blocks.MOSS_BLOCK.defaultBlockState());
            put(chunk, x, ground + 1, z, (x + z) % 2 == 0 ? Blocks.POTTED_POPPY.defaultBlockState() : Blocks.POTTED_FERN.defaultBlockState());
        }
        put(chunk, 8, ground + 1, 10, Blocks.COMPOSTER.defaultBlockState());
        put(chunk, 8, ground + 1, 5, Blocks.BARREL.defaultBlockState());
    }

    private static void put(ChunkAccess chunk, int x, int y, int z, BlockState state) {
        if (y < chunk.getMinY() || y >= chunk.getMinY() + chunk.getHeight()) return;
        var pos = new BlockPos(chunk.getPos().getMinBlockX() + x, y, chunk.getPos().getMinBlockZ() + z);
        chunk.removeBlockEntity(pos);
        chunk.setBlockState(pos, state);
        if (state.getBlock() instanceof EntityBlock block) {
            var entity = block.newBlockEntity(pos, state);
            if (entity != null) chunk.setBlockEntity(entity);
        }
    }
}
