package dodo.dodosmpplugin.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dodo.dodosmpplugin.feature.OptimizationFeature;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.EnumSet;

@Mixin(GoalSelector.class)
public abstract class OptimizationGoalSelectorMixin {
    @WrapOperation(method = "tick", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/entity/ai/goal/GoalSelector;goalContainsAnyFlags(Lnet/minecraft/world/entity/ai/goal/WrappedGoal;Ljava/util/EnumSet;)Z"))
    private static boolean dodo$checkDisabledFlags(WrappedGoal goal, EnumSet<Goal.Flag> disabled,
                                                  Operation<Boolean> original) {
        if (!OptimizationFeature.optimizeGoalFlags()) return original.call(goal, disabled);
        EnumSet<Goal.Flag> flags = goal.getFlags();
        // Usually no controls are disabled. Avoid inspecting every flag of every
        // goal in that case, without skipping any AI decisions or goal callbacks.
        if (flags.isEmpty() || disabled.isEmpty()) return false;
        // Retain EnumSet's order and snapshot semantics for the nonempty case.
        for (Goal.Flag flag : flags) {
            if (disabled.contains(flag)) return true;
        }
        return false;
    }
}
