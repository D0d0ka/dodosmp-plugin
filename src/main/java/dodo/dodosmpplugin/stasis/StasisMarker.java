package dodo.dodosmpplugin.stasis;

import com.mojang.math.Transformation;
import dodo.dodosmpplugin.mixin.HealthIndicatorDisplayAccessor;
import dodo.dodosmpplugin.mixin.HealthIndicatorTextDisplayAccessor;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.projectile.FishingHook;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** A vanilla display has no fishing-line renderer or fishing ownership on the client. */
public final class StasisMarker extends Display.TextDisplay {
    public StasisMarker(FishingHook hook) {
        super(EntityType.TEXT_DISPLAY, (ServerLevel) hook.level());
        var display = (HealthIndicatorDisplayAccessor) (Object) this;
        display.dodo$setBillboardConstraints(Display.BillboardConstraints.CENTER);
        display.dodo$setTransformation(new Transformation(new Vector3f(), new Quaternionf(),
                new Vector3f(0.5F), new Quaternionf()));
        display.dodo$setPosRotInterpolationDuration(1);
        var text = (HealthIndicatorTextDisplayAccessor) (Object) this;
        text.dodo$setText(Component.literal("\u2588\u2588\n").withStyle(ChatFormatting.RED)
                .append(Component.literal("\u2588\u2588").withStyle(ChatFormatting.WHITE)));
        text.dodo$setLineWidth(100);
        text.dodo$setTextOpacity((byte) -1);
        text.dodo$setBackgroundColor(0);
        text.dodo$setFlags((byte) 0);
        follow(hook);
    }

    public void follow(FishingHook hook) { setPos(hook.getX(), hook.getY(), hook.getZ()); }
    @Override public boolean shouldBeSaved() { return false; }
    @Override public boolean isIgnoringBlockTriggers() { return true; }
}
