package dodo.dodosmpplugin.anticheat;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

/** Server-tick mining duration. Deliberately preserves vanilla's current-tool/attribute swapping behavior. */
public final class MiningProgress {
    private BlockPos pos;
    private BlockState block;
    private long ticks;

    public void start(BlockPos pos, BlockState block) {
        this.pos = pos.immutable();
        this.block = block;
        this.ticks = 1;
    }

    public void tick(BlockState current) {
        if (pos == null) return;
        if (current != block || current.isAir()) {
            clear();
            return;
        }
        ticks++;
    }

    public BlockPos position() { return pos; }
    public double progress(float currentSpeed) { return ticks * valid(currentSpeed); }

    public boolean ready(BlockPos target, BlockState current, float currentSpeed) {
        return target.equals(pos) && current == block && progress(currentSpeed) >= 1 - 1.0e-5;
    }

    public void clear() {
        pos = null;
        block = null;
        ticks = 0;
    }

    private static double valid(float speed) {
        // Zero-hardness vanilla blocks produce positive infinity (instant break).
        return Float.isNaN(speed) || speed <= 0 ? 0 : Math.min(speed, 1);
    }
}
