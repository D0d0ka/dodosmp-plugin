package dodo.dodosmpplugin.feature;

import net.minecraft.world.phys.Vec3;

/** Rotates an elevated scythe hit's impulse toward the attacker. */
public final class ScythePull {
    private ScythePull() {}

    public static Vec3 velocity(Vec3 before, Vec3 vanilla, Vec3 towardAttacker, double strength) {
        if (strength <= 0 || towardAttacker.y <= 0) return vanilla;

        Vec3 impulse = towardAttacker.normalize().scale(strength);
        // Retain vanilla's horizontal damping and ground lift. Do not let the
        // second (enchanted/sprint) hit's ground cap erase the first upward impulse.
        return new Vec3(before.x / 2 + impulse.x,
                Math.max(vanilla.y, before.y) + impulse.y,
                before.z / 2 + impulse.z);
    }
}
