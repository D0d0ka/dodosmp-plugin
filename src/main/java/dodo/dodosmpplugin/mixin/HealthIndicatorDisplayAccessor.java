package dodo.dodosmpplugin.mixin;

import com.mojang.math.Transformation;
import net.minecraft.world.entity.Display;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Display.class)
public interface HealthIndicatorDisplayAccessor {
    @Invoker("setTransformation")
    void dodo$setTransformation(Transformation transformation);

    @Invoker("setBillboardConstraints")
    void dodo$setBillboardConstraints(Display.BillboardConstraints constraints);

    @Invoker("setPosRotInterpolationDuration")
    void dodo$setPosRotInterpolationDuration(int duration);
}
