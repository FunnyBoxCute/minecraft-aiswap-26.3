package com.otto.djgun.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.otto.djgun.TestSubject;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LivingEntity.class)
abstract class LivingAiStepMixin {
    // Intercept the virtual call, including bodies such as the dragon that override
    // aiStep without calling Mob.serverAiStep.
    @WrapWithCondition(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;aiStep()V"))
    private boolean aiswap$useBodyAi(LivingEntity entity) {
        return !(entity instanceof TestSubject subject) || !subject.aiswap$tickDriver();
    }
}
