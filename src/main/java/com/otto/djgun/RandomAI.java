package com.otto.djgun;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.otto.djgun.AISwapRules.RandomMode;
import com.otto.djgun.AISwapRules.RandomSettings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.RandomSupport;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

final class RandomAI {
    // An empty value opts the entity out of automatic assignment.
    // A source ID records the automatic choice even if its driver has since failed.
    static final AttachmentType<String> SELECTION = AttachmentType.builder(() -> "")
        .serialize(Codec.STRING.fieldOf("source")).build();
    private static final Map<MinecraftServer, RandomAI> SERVERS = new HashMap<>();
    private static final long SEED_SALT = 0x4149537761704149L;

    private Set<Entity> joining = new LinkedHashSet<>();
    private boolean refreshLoaded;
    private Assignments assignments;

    static void entityJoining(EntityJoinLevelEvent event) {
        var entity = event.getEntity();
        if (event.getLevel() instanceof ServerLevel level && EntityHosts.selectable(entity)
            && (AISwapRules.randomMode(level.getGameRules()) != RandomMode.OFF || isAutomatic(entity))) {
            forServer(level.getServer()).joining.add(entity);
        }
    }

    static void rulesChanged(MinecraftServer server) {
        forServer(server).refreshAssignments();
    }

    static void reroll(MinecraftServer server) {
        var overworld = server.overworld();
        var rerolls = overworld.getDataStorage().computeIfAbsent(Rerolls.TYPE);
        rerolls.startInterval(AISwapRules.activeRerollDays(server.getGameRules()), overworld.getOverworldClockTime());
        forServer(server).advanceRerolls(rerolls, 1);
        ChunkDiagnostics.rerolled(server, rerolls.count, 1, "manual");
    }

    static void rerollScheduleChanged(MinecraftServer server) {
        var overworld = server.overworld();
        if (overworld == null) return;
        int days = AISwapRules.activeRerollDays(server.getGameRules());
        var storage = overworld.getDataStorage();
        var rerolls = days == 0 ? storage.get(Rerolls.TYPE) : storage.computeIfAbsent(Rerolls.TYPE);
        if (rerolls != null && rerolls.intervalDays != days) {
            rerolls.startInterval(days, overworld.getOverworldClockTime());
        }
    }

    static void beforeServerTick(ServerTickEvent.Pre event) {
        var server = event.getServer();
        var overworld = server.overworld();
        if (overworld != null) {
            int days = AISwapRules.activeRerollDays(server.getGameRules());
            if (days > 0) checkScheduledReroll(overworld, days);
        }

        var randomAI = SERVERS.get(server);
        if (randomAI != null && (randomAI.refreshLoaded || !randomAI.joining.isEmpty())) {
            randomAI.update(server);
        }
    }

    static void serverStopped(ServerStoppedEvent event) {
        SERVERS.remove(event.getServer());
    }

    static void manualOverride(Entity entity, MinecraftServer server) {
        if (AISwapRules.randomMode(server.getGameRules()) == RandomMode.OFF) {
            entity.removeData(SELECTION);
        } else {
            suppressAutomatic(entity);
        }
    }

    static void suppressAutomatic(Entity entity) {
        entity.setData(SELECTION, "");
    }

    static boolean isAutomatic(Entity entity) {
        return entity.hasData(SELECTION) && !entity.getData(SELECTION).isEmpty();
    }

    private static RandomAI forServer(MinecraftServer server) {
        return SERVERS.computeIfAbsent(server, ignored -> new RandomAI());
    }

    private static void checkScheduledReroll(ServerLevel overworld, int days) {
        var rerolls = overworld.getDataStorage().computeIfAbsent(Rerolls.TYPE);
        long now = overworld.getOverworldClockTime();
        if (rerolls.intervalDays != days || now < rerolls.intervalStart) {
            rerolls.startInterval(days, now);
            return;
        }

        long intervalTicks = (long) days * SharedConstants.TICKS_PER_GAME_DAY;
        long elapsed = now - rerolls.intervalStart;
        long intervals = Long.divideUnsigned(elapsed, intervalTicks);
        if (intervals > 0) {
            // A time skip can cross several intervals. Only apply the final assignment.
            rerolls.intervalStart = now - Long.remainderUnsigned(elapsed, intervalTicks);
            var server = overworld.getServer();
            forServer(server).advanceRerolls(rerolls, intervals);
            ChunkDiagnostics.rerolled(server, rerolls.count, intervals, "scheduled");
        }
    }

    private void advanceRerolls(Rerolls rerolls, long rounds) {
        rerolls.count += rounds;
        rerolls.setDirty();
        refreshAssignments();
    }

    private void refreshAssignments() {
        assignments = null;
        refreshLoaded = true;
    }

    private void update(MinecraftServer server) {
        var settings = RandomSettings.read(server.getGameRules());
        if (settings.mode() != RandomMode.OFF && assignments == null) {
            var overworld = server.overworld();
            var rerolls = overworld.getDataStorage().get(Rerolls.TYPE);
            long count = rerolls == null ? 0 : rerolls.count;
            long seed = overworld.getSeed() ^ SEED_SALT ^ RandomSupport.mixStafford13(count);
            assignments = new Assignments(overworld, seed, RandomAIRestrictions.load(server));
        }
        var currentAssignments = assignments;

        // Apply outside EntityJoinLevelEvent, where chunks can still be loading.
        var pending = joining;
        joining = new LinkedHashSet<>();
        if (refreshLoaded) {
            refreshLoaded = false;
            for (var level : server.getAllLevels()) {
                for (var entity : level.getAllEntities()) pending.add(entity);
            }
            ChunkDiagnostics.assignmentsRefreshed(server, settings.mode().commandName(), pending.size());
        }
        for (var entity : pending) updateEntity(entity, settings, currentAssignments);
    }

    private void updateEntity(Entity entity, RandomSettings settings, Assignments currentAssignments) {
        if (!EntityHosts.selectable(entity) || EntityHosts.expireAI(entity)) return;
        var recorded = entity.hasData(SELECTION) ? entity.getData(SELECTION) : null;
        var current = EntityHosts.current(entity);
        if ("".equals(recorded) || (recorded == null && current != null)) return;

        EntityType<?> source = null;
        if (settings.mode() != RandomMode.OFF && !(entity instanceof Mob mob && mob.isNoAi())) {
            source = currentAssignments.source(entity, settings);
        }
        if (source == null) {
            if (recorded != null) {
                EntityHosts.apply(entity, null);
                entity.removeData(SELECTION);
            }
            return;
        }

        String selected = EntityType.getKey(source).toString();
        if (selected.equals(recorded)) return;
        var replacement = source == entity.getType() ? null : source;
        if (current != replacement) EntityHosts.apply(entity, replacement);
        entity.setData(SELECTION, selected);
    }

    private static final class Rerolls extends SavedData {
        private static final Codec<Rerolls> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.LONG.fieldOf("count").forGetter(rerolls -> rerolls.count),
            Codec.INT.optionalFieldOf("interval_days", 0).forGetter(rerolls -> rerolls.intervalDays),
            Codec.LONG.optionalFieldOf("interval_start", 0L).forGetter(rerolls -> rerolls.intervalStart)
        ).apply(instance, Rerolls::new));
        static final SavedDataType<Rerolls> TYPE = new SavedDataType<>(
            Identifier.fromNamespaceAndPath(AISwap.MODID, "random_ai"), () -> new Rerolls(0, 0, 0), CODEC);

        private long count;
        private int intervalDays;
        private long intervalStart;

        Rerolls(long count, int intervalDays, long intervalStart) {
            this.count = count;
            this.intervalDays = intervalDays;
            this.intervalStart = intervalStart;
        }

        void startInterval(int days, long now) {
            intervalDays = days;
            intervalStart = days == 0 ? 0 : now;
            setDirty();
        }
    }

    private static final class Assignments {
        private final List<EntityType<?>> sources;
        private final Set<EntityType<?>> nativeTypes;
        private final Set<Identifier> blockedEntities;
        private final Map<Identifier, EntityType<?>> overrides = new HashMap<>();
        private final PositionalRandomFactory rolls;
        private final Map<EntityType<?>, EntityType<?>> pairs = new HashMap<>();
        private final Map<EntityType<?>, EntityType<?>> byType = new HashMap<>();
        private final Map<Item, EntityType<?>> byItem = new HashMap<>();

        Assignments(ServerLevel overworld, long seed, RandomAIRestrictions restrictions) {
            var catalog = MobCatalog.types(overworld);
            nativeTypes = Set.copyOf(catalog);
            blockedEntities = restrictions.blockedEntities();
            sources = catalog.stream().filter(type -> !restrictions.blocksAI(type)).toList();
            var allowedSources = Set.copyOf(sources);
            restrictions.overrides().forEach((host, ai) -> BuiltInRegistries.ENTITY_TYPE.getOptional(ai)
                .filter(allowedSources::contains)
                .ifPresent(type -> overrides.put(host, type)));

            rolls = new XoroshiroRandomSource(seed).forkPositional();
            var order = new ArrayList<EntityType<?>>();
            for (var type : sources) {
                var id = EntityType.getKey(type);
                if (!blockedEntities.contains(id) && !overrides.containsKey(id)) order.add(type);
            }
            Collections.shuffle(order, new SplittableRandom(seed));
            for (int i = 0; i + 1 < order.size(); i += 2) {
                var first = order.get(i);
                var second = order.get(i + 1);
                pairs.put(first, second);
                pairs.put(second, first);
            }
            if (order.size() % 2 != 0) {
                var last = order.getLast();
                pairs.put(last, last);
            }
        }

        EntityType<?> source(Entity entity, RandomSettings settings) {
            var type = entity.getType();
            var id = EntityType.getKey(type);
            if (sources.isEmpty() || blockedEntities.contains(id)) return null;
            var override = overrides.get(id);
            if (override != null) return override;
            if (!settings.includeNoAI() && !nativeTypes.contains(type)) return null;
            if (settings.perEntity()) return draw("instance/" + entity.getUUID());
            var partner = pairs.get(type);
            if (settings.mode() == RandomMode.SWAP && partner != null) return partner;
            if (settings.splitItems() && entity instanceof ItemEntity drop) {
                return byItem.computeIfAbsent(drop.getItem().getItem(), item -> draw("item/" + BuiltInRegistries.ITEM.getKey(item)));
            }
            return byType.computeIfAbsent(type, key -> draw("entity/" + id));
        }

        private EntityType<?> draw(String key) {
            return sources.get(rolls.fromHashOf(key).nextInt(sources.size()));
        }
    }
}
