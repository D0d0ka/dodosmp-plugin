package dodo.dodosmpplugin.feature;

import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.DodoFeature;
import dodo.dodosmpplugin.mixin.ScytheEquipmentAccessor;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.AttackRange;
import net.minecraft.world.item.component.CustomData;

import java.util.Map;
import java.util.WeakHashMap;

public class ScytheFeature implements DodoFeature {
    private static final String RANGE_BACKUP = "dodosmp_scythe_range";
    // ItemStack uses identity equality. Weak keys do not keep discarded stacks alive.
    private static final Map<ItemStack, RangeState> RANGE_STATES = new WeakHashMap<>();

    private record RangeState(boolean enabled, CustomData data, AttackRange range) {
        boolean matches(boolean enabled, CustomData data, AttackRange range) {
            // Components are immutable; changed references invalidate this cache.
            return this.enabled == enabled && this.data == data && this.range == range;
        }
    }

    private static class ScytheRange {
        private static final AttackRange VALUE = create();

        private static AttackRange create() {
            AttackRange spear = Items.IRON_SPEAR.components().get(DataComponents.ATTACK_RANGE);
            // Extend reach without introducing the spear's two-block close-range dead zone.
            return new AttackRange(0, spear.maxRange(), 0, spear.maxCreativeRange(),
                    spear.hitboxMargin(), spear.mobFactor());
        }
    }

    @Override
    public String getId() {
        return "scythe";
    }

    public static boolean isScythe(ItemStack stack) {
        return stack.is(ItemTags.HOES) && DodoConfig.getInstance().isEnabled("scythe");
    }

    public static boolean isScytheAttack(LivingEntity attacker) {
        return isScythe(attacker.getMainHandItem());
    }

    public static boolean reversesShieldDirection(LivingEntity attacker) {
        // A hotbar swap stops main-hand use immediately, but vanilla updates
        // equipment attributes during the entity tick. Honor the same equipment
        // snapshot in that interval, without extending it with a timed allowance.
        ItemStack equipped = ((ScytheEquipmentAccessor) attacker).dodo$getLastEquipmentItems()
                .getOrDefault(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
        return isScytheAttack(attacker) || isScythe(attacker.getActiveItem()) || isScythe(equipped);
    }

    public static void pull(LivingEntity target, LivingEntity attacker,
                            double strength, double x, double z) {
        var before = target.getDeltaMovement();
        // Let vanilla apply resistance, velocity synchronization and ground lift first.
        target.knockback(strength, -x, -z);
        double effectiveStrength = strength * (1 - target.getAttributeValue(Attributes.KNOCKBACK_RESISTANCE));
        var towardAttacker = attacker.position().subtract(target.position());
        target.setDeltaMovement(ScythePull.velocity(before, target.getDeltaMovement(),
                towardAttacker, effectiveStrength));
    }

    @Override
    public void register() {
        // Actual stack components are synchronized to unmodified clients, so their
        // targeting range agrees with the server. Update existing and newly acquired hoes.
        ServerTickEvents.START_SERVER_TICK.register(server -> {
            boolean enabled = DodoConfig.getInstance().isEnabled("scythe");
            for (var player : server.getPlayerList().getPlayers()) {
                var inventory = player.getInventory();
                for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
                    updateRange(inventory.getItem(slot), enabled);
                }
                updateRange(player.containerMenu.getCarried(), enabled);
            }
        });
    }

    public static void updateRange(ItemStack stack) {
        updateRange(stack, DodoConfig.getInstance().isEnabled("scythe"));
    }

    private static void updateRange(ItemStack stack, boolean enabled) {
        if (stack.isEmpty() || !stack.is(ItemTags.HOES)) return;
        CustomData data = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY);
        AttackRange currentRange = stack.get(DataComponents.ATTACK_RANGE);
        RangeState state = RANGE_STATES.get(stack);
        if (state != null && state.matches(enabled, data, currentRange)) return;

        CompoundTag tag = data.copyTag();
        if (enabled) {
            AttackRange range = ScytheRange.VALUE;
            if (!tag.contains(RANGE_BACKUP)) {
                CompoundTag backup = new CompoundTag();
                // An empty backup means the original stack had no range component.
                backup.storeNullable("original", AttackRange.CODEC, stack.get(DataComponents.ATTACK_RANGE));
                backup.putBoolean("had_custom_data", stack.has(DataComponents.CUSTOM_DATA));
                tag.put(RANGE_BACKUP, backup);
                stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
            }
            if (!range.equals(stack.get(DataComponents.ATTACK_RANGE))) {
                stack.set(DataComponents.ATTACK_RANGE, range);
            }
        } else if (tag.contains(RANGE_BACKUP)) {
            CompoundTag backup = tag.getCompoundOrEmpty(RANGE_BACKUP);
            AttackRange original = backup.read("original", AttackRange.CODEC).orElse(null);
            if (original == null) stack.remove(DataComponents.ATTACK_RANGE);
            else stack.set(DataComponents.ATTACK_RANGE, original);
            tag.remove(RANGE_BACKUP);
            if (tag.isEmpty() && !backup.getBooleanOr("had_custom_data", false)) {
                stack.remove(DataComponents.CUSTOM_DATA);
            } else {
                stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
            }
        }
        RANGE_STATES.put(stack, new RangeState(enabled,
                stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY),
                stack.get(DataComponents.ATTACK_RANGE)));
    }
}
