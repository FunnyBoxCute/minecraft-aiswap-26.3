package com.otto.djgun;

import com.mojang.logging.LogUtils;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.neoforged.neoforge.entity.PartEntity;
import net.neoforged.neoforge.event.entity.ProjectileImpactEvent;
import net.neoforged.neoforge.event.tick.EntityTickEvent;
import net.neoforged.neoforge.attachment.AttachmentType;

final class EntityHosts {
    static final AttachmentType<String> SOURCE = AttachmentType.builder(() -> "").serialize(com.mojang.serialization.Codec.STRING.fieldOf("id")).build();
    static final AttachmentType<State> STATE = AttachmentType.builder(State::new).build();
    static final class State {
        BehaviorDriver driver;
        int projectileImpactTick = -1;
    }

    static boolean selectable(Entity e) {
        return e != null && e.isAlive() && !(e instanceof Player) && !(e instanceof PartEntity<?>);
    }

    static EntityType<?> current(Entity e) {
        if (e instanceof TestSubject subject) return subject.aiswap$current();
        if (!e.hasData(SOURCE)) return null;
        var id = Identifier.tryParse(e.getData(SOURCE));
        return id == null ? null : BuiltInRegistries.ENTITY_TYPE.getOptional(id).orElse(null);
    }

    static void apply(Entity e, EntityType<?> type) {
        if (e instanceof TestSubject subject) { subject.aiswap$apply(type); return; }
        if (current(e) != type) HostInteractionState.release(e);
        release(e);
        if (type == null) {
            e.removeData(SOURCE);
            HostMovement.restorePrediction(e);
        } else {
            e.setData(SOURCE, EntityType.getKey(type).toString());
        }
    }

    static void release(Entity e) {
        if (!e.hasData(STATE)) return;
        var driver = e.getData(STATE).driver;
        e.removeData(STATE);
        if (driver != null) driver.close();
    }

    static BehaviorDriver driver(Entity host) {
        if (host instanceof TestSubject subject) return subject.aiswap$driver();
        if (!(host.level() instanceof ServerLevel level) || !selectable(host)) return null;
        EntityType<?> type = current(host);
        if (type == null) return null;
        var state = host.getData(STATE);
        if (state.driver == null) state.driver = BehaviorDriver.create(host, type, level);
        return state.driver;
    }

    static void projectileImpact(ProjectileImpactEvent event) {
        var projectile = event.getProjectile();
        if (projectile.level() instanceof ServerLevel && projectile.hasData(SOURCE)) {
            projectile.getData(STATE).projectileImpactTick = projectile.tickCount;
        }
    }

    static void tick(EntityTickEvent.Post event) {
        Entity e = event.getEntity();
        if (e instanceof Mob || !selectable(e) || !(e.level() instanceof ServerLevel level)) return;
        if (!e.hasData(SOURCE)) return;
        try {
            // Preserve the velocity set by vanilla when an impact leaves the projectile alive.
            if (!(e instanceof Projectile) || e.getData(STATE).projectileImpactTick != e.tickCount) {
                BehaviorDriver driver = driver(e);
                if (driver == null) { apply(e, null); return; }
                driver.tick();
            }
            HostMovement.syncDriverMovement(e);
        } catch (RuntimeException ex) {
            LogUtils.getLogger().warn("Restoring entity {} after AI {} failed", e.getUUID(), current(e), ex);
            apply(e, null);
        }
    }
}
