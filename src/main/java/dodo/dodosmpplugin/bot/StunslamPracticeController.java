package dodo.dodosmpplugin.bot;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Items;

/** Stationary shield practice. Movement, damage, shield delay and cooldown stay vanilla. */
public final class StunslamPracticeController implements BotController {
    @Override public void tick(BotPlayer bot) {
        ServerPlayer nearest = null;
        double nearestDistance = Double.POSITIVE_INFINITY;
        for (ServerPlayer player : bot.level().players()) {
            if (player instanceof BotPlayer || !player.isAlive() || player.isSpectator()) continue;
            double distance = bot.distanceToSqr(player);
            if (distance < nearestDistance) {
                nearest = player;
                nearestDistance = distance;
            }
        }
        if (nearest != null) {
            var direction = nearest.getEyePosition().subtract(bot.getEyePosition());
            double horizontal = Math.sqrt(direction.x * direction.x + direction.z * direction.z);
            if (direction.lengthSqr() > 1.0E-8) {
                float yaw = (float) Math.toDegrees(Math.atan2(-direction.x, direction.z));
                float pitch = (float) -Math.toDegrees(Math.atan2(direction.y, horizontal));
                bot.setYRot(yaw);
                bot.setYHeadRot(yaw);
                bot.setYBodyRot(yaw);
                bot.setXRot(pitch);
            }
        }

        var shield = bot.getOffhandItem();
        if (shield.is(Items.SHIELD) && !bot.getCooldowns().isOnCooldown(shield)) {
            if (!bot.isUsingItem() || bot.getUsedItemHand() != InteractionHand.OFF_HAND)
                bot.startUsingItem(InteractionHand.OFF_HAND);
        } else if (bot.isUsingItem() && bot.getUsedItemHand() == InteractionHand.OFF_HAND) {
            bot.stopUsingItem();
        }
    }
}
