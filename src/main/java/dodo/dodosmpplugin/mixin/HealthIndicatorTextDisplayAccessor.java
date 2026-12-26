package dodo.dodosmpplugin.mixin;

import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Display;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Display.TextDisplay.class)
public interface HealthIndicatorTextDisplayAccessor {
    @Invoker("setText")
    void dodo$setText(Component text);

    @Invoker("setLineWidth")
    void dodo$setLineWidth(int lineWidth);

    @Invoker("setTextOpacity")
    void dodo$setTextOpacity(byte opacity);

    @Invoker("setBackgroundColor")
    void dodo$setBackgroundColor(int color);

    @Invoker("setFlags")
    void dodo$setFlags(byte flags);
}
