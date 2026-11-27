package dodo.dodosmpplugin.feature;

import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.DodoFeature;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.AttackRange;
import net.minecraft.world.item.component.CustomData;

public class ScytheFeature implements DodoFeature {
    private static final String RANGE_BACKUP = "dodosmp_scythe_range";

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
            for (var player : server.getPlayerList().getPlayers()) {
                var inventory = player.getInventory();
                for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
                    updateRange(inventory.getItem(slot));
                }
                updateRange(player.containerMenu.getCarried());
            }
        });
    }

    public static void updateRange(ItemStack stack) {
        if (stack.isEmpty() || !stack.is(ItemTags.HOES)) return;
        CustomData data = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY);
        if (isScythe(stack)) {
            AttackRange spear = Items.IRON_SPEAR.components().get(DataComponents.ATTACK_RANGE);
            // Extend reach without introducing the spear's two-block close-range dead zone.
            AttackRange range = new AttackRange(0, spear.maxRange(), 0, spear.maxCreativeRange(),
                    spear.hitboxMargin(), spear.mobFactor());
            if (!data.copyTag().contains(RANGE_BACKUP)) {
                CompoundTag backup = new CompoundTag();
                // An empty backup means the original stack had no range component.
                backup.storeNullable("original", AttackRange.CODEC, stack.get(DataComponents.ATTACK_RANGE));
                backup.putBoolean("had_custom_data", stack.has(DataComponents.CUSTOM_DATA));
                CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.put(RANGE_BACKUP, backup));
            }
            if (!range.equals(stack.get(DataComponents.ATTACK_RANGE))) {
                stack.set(DataComponents.ATTACK_RANGE, range);
            }
        } else if (data.copyTag().contains(RANGE_BACKUP)) {
            CompoundTag tag = data.copyTag();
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
    }
}
