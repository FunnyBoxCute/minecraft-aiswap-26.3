package com.otto.djgun;

import com.otto.djgun.mixin.ArrowFlightAccess;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;

public interface BehaviorDriver {
    void tick();

    static void move(Entity host, net.minecraft.world.phys.Vec3 delta) {
        if (host instanceof Projectile) {
            // Let the next vanilla tick move the projectile and resolve its impacts.
            if (!(host instanceof AbstractArrow arrow) || !((ArrowFlightAccess) arrow).aiswap$isInGround()) {
                host.setDeltaMovement(delta);
            }
            return;
        }
        // Wall decorations interpret an external move as a request to break and drop.
        if (host instanceof net.minecraft.world.entity.decoration.BlockAttachedEntity) {
            host.setPos(host.position().add(delta));
        } else {
            host.move(net.minecraft.world.entity.MoverType.SELF, delta);
        }
    }
    default void close() {}

    static BehaviorDriver create(Entity host, EntityType<?> type, ServerLevel level) {
        return Guidance.TYPES.contains(type) ? new Guidance(host, type, level) : new MobDriver(host, type, level);
    }
}
