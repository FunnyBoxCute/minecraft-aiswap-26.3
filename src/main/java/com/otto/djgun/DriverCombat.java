package com.otto.djgun;

import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * Relays combat cues performed by an unregistered AI source onto the visible host.
 *
 * <p>The 26.3 original also carried per-swing animation data ({@code LivingEntity.SwingState} /
 * {@code SwingAnimation}) and sent {@code ClientboundSwingAnimationPacket}. Neither that accessor nor
 * that packet exists in 26.1.2, so the port falls back to the vanilla attack event and an ordinary arm
 * swing, which is what a 26.1.2 client renders.
 */
public final class DriverCombat {
    private static final Map<LivingEntity, Boolean> PENDING_MELEE = new WeakHashMap<>();

    private DriverCombat() {}

    public static void attackStarted(Entity donor) {
        if (donor instanceof LivingEntity living && MobDriver.hostFor(donor) != null) {
            PENDING_MELEE.put(living, Boolean.TRUE);
        }
    }

    public static void projectileReleased(Entity donor) {
        if (donor instanceof LivingEntity living && MobDriver.hostFor(donor) != null) {
            PENDING_MELEE.putIfAbsent(living, Boolean.FALSE);
        }
    }

    public static void flush(LivingEntity donor) {
        Boolean melee = PENDING_MELEE.remove(donor);
        if (melee == null) return;
        Entity host = MobDriver.hostFor(donor);
        if (host == null || !(host.level() instanceof ServerLevel level)) return;
        if (host instanceof LivingEntity living) {
            if (melee) {
                // 4 is the vanilla "start attacking" entity event used by iron golems, ravagers and wardens.
                level.broadcastEntityEvent(living, (byte) 4);
            } else {
                living.swing(InteractionHand.MAIN_HAND, true);
            }
        } else {
            level.sendParticles(melee ? ParticleTypes.SWEEP_ATTACK : ParticleTypes.POOF,
                host.getX(), host.getY(0.55), host.getZ(), 1, 0.0, 0.0, 0.0, 0.0);
        }
    }
}
