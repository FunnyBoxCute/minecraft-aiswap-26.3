package com.otto.djgun;

import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.serialization.Codec;
import java.util.Locale;
import java.util.function.Supplier;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.level.gamerules.GameRule;
import net.minecraft.world.level.gamerules.GameRuleCategory;
import net.minecraft.world.level.gamerules.GameRuleType;
import net.minecraft.world.level.gamerules.GameRuleTypeVisitor;
import net.minecraft.world.level.gamerules.GameRules;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.level.GameRuleChangedEvent;
import net.neoforged.neoforge.registries.DeferredRegister;

final class AISwapRules {
    private static final DeferredRegister<GameRule<?>> RULES = DeferredRegister.create(Registries.GAME_RULE, AISwap.MODID);
    private static final Supplier<GameRule<Boolean>> ANIMATION_REDIRECT = registerBoolean("animation_redirect");
    private static final Supplier<GameRule<Integer>> RANDOM_MODE = registerInteger("random_mode", 2);
    private static final Supplier<GameRule<Integer>> REROLL_DAYS = registerInteger("reroll_days", Integer.MAX_VALUE);
    private static final Supplier<GameRule<Boolean>> INCLUDE_NO_AI = registerBoolean("include_no_ai");
    private static final Supplier<GameRule<Boolean>> SPLIT_ITEMS = registerBoolean("split_items");
    private static final Supplier<GameRule<Boolean>> PER_ENTITY = registerBoolean("per_entity");

    enum RandomMode {
        OFF, SWAP, SHUFFLE;

        String commandName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    record RandomSettings(RandomMode mode, boolean includeNoAI, boolean splitItems, boolean perEntity) {
        static RandomSettings read(GameRules rules) {
            return new RandomSettings(randomMode(rules), rules.get(INCLUDE_NO_AI.get()),
                rules.get(SPLIT_ITEMS.get()), rules.get(PER_ENTITY.get()));
        }
    }

    private AISwapRules() {}

    static void register(IEventBus bus) {
        RULES.register(bus);
    }

    static GameRule<Boolean> animationRedirect() {
        return ANIMATION_REDIRECT.get();
    }

    static RandomMode randomMode(GameRules rules) {
        return RandomMode.values()[rules.get(RANDOM_MODE.get())];
    }

    static int activeRerollDays(GameRules rules) {
        int days = rules.get(REROLL_DAYS.get());
        return days == 0 || randomMode(rules) == RandomMode.OFF ? 0 : days;
    }

    static void onRuleChanged(GameRuleChangedEvent event) {
        var rule = event.getGameRule();
        if (rule == animationRedirect() && Boolean.FALSE.equals(event.getNewValue())) {
            for (var level : event.getServer().getAllLevels()) {
                for (var entity : level.getAllEntities()) {
                    DriverBoneState.clear(entity);
                }
            }
        }
        if (rule == RANDOM_MODE.get() || rule == INCLUDE_NO_AI.get() || rule == SPLIT_ITEMS.get() || rule == PER_ENTITY.get()) {
            RandomAI.rulesChanged(event.getServer());
        }
        if (rule == RANDOM_MODE.get() || rule == REROLL_DAYS.get()) {
            RandomAI.rerollScheduleChanged(event.getServer());
        }
    }

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("rule")
            .executes(ctx -> showRules(ctx.getSource()))
            .then(booleanCommand("animationRedirect", ANIMATION_REDIRECT))
            .then(modeCommand())
            .then(Commands.literal("reroll").executes(ctx -> reroll(ctx.getSource())))
            .then(Commands.literal("rerollDays")
                .executes(ctx -> showRerollDays(ctx.getSource(), false))
                .then(Commands.argument("days", REROLL_DAYS.get().argument()).executes(ctx -> {
                    var source = ctx.getSource();
                    var server = source.getServer();
                    server.getGameRules().set(REROLL_DAYS.get(), IntegerArgumentType.getInteger(ctx, "days"), server);
                    return showRerollDays(source, true);
                })))
            .then(booleanCommand("includeNoAI", INCLUDE_NO_AI))
            .then(booleanCommand("splitItems", SPLIT_ITEMS))
            .then(booleanCommand("perEntity", PER_ENTITY))
            .then(RandomAIRestrictions.blacklistCommand(RandomAIRestrictions.Blacklist.ENTITY))
            .then(RandomAIRestrictions.blacklistCommand(RandomAIRestrictions.Blacklist.AI))
            .then(RandomAIRestrictions.overrideCommand());
    }

    private static Supplier<GameRule<Boolean>> registerBoolean(String id) {
        return RULES.register(id, () -> new GameRule<>(GameRuleCategory.MOBS, GameRuleType.BOOL, BoolArgumentType.bool(),
            GameRuleTypeVisitor::visitBoolean, Codec.BOOL, value -> value ? 1 : 0, false, FeatureFlagSet.of()));
    }

    private static Supplier<GameRule<Integer>> registerInteger(String id, int max) {
        return RULES.register(id, () -> new GameRule<>(GameRuleCategory.MOBS, GameRuleType.INT, IntegerArgumentType.integer(0, max),
            GameRuleTypeVisitor::visitInteger, Codec.intRange(0, max), value -> value, 0, FeatureFlagSet.of()));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> booleanCommand(String name, Supplier<GameRule<Boolean>> rule) {
        return Commands.literal(name)
            .executes(ctx -> showBoolean(ctx.getSource(), name, rule.get(), false))
            .then(Commands.argument("enabled", BoolArgumentType.bool()).executes(ctx -> {
                var source = ctx.getSource();
                var server = source.getServer();
                server.getGameRules().set(rule.get(), BoolArgumentType.getBool(ctx, "enabled"), server);
                return showBoolean(source, name, rule.get(), true);
            }));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> modeCommand() {
        var command = Commands.literal("randomMode").executes(ctx -> showMode(ctx.getSource(), false));
        for (var mode : RandomMode.values()) {
            command.then(Commands.literal(mode.commandName()).executes(ctx -> {
                var source = ctx.getSource();
                var server = source.getServer();
                server.getGameRules().set(RANDOM_MODE.get(), mode.ordinal(), server);
                showMode(source, true);
                return 1;
            }));
        }
        return command;
    }

    private static int reroll(CommandSourceStack source) {
        var server = source.getServer();
        var rules = server.getGameRules();
        var mode = randomMode(rules);
        if (mode == RandomMode.OFF) {
            mode = RandomMode.SHUFFLE;
            rules.set(RANDOM_MODE.get(), mode.ordinal(), server);
        }
        RandomAI.reroll(server);
        String modeName = mode.commandName();
        source.sendSuccess(() -> Component.translatable("commands.aiswap.reroll.success", modeName), true);
        return 1;
    }

    private static int showRules(CommandSourceStack source) {
        showMode(source, false);
        showRerollDays(source, false);
        showBoolean(source, "includeNoAI", INCLUDE_NO_AI.get(), false);
        showBoolean(source, "splitItems", SPLIT_ITEMS.get(), false);
        showBoolean(source, "perEntity", PER_ENTITY.get(), false);
        return showBoolean(source, "animationRedirect", animationRedirect(), false);
    }

    private static int showBoolean(CommandSourceStack source, String name, GameRule<Boolean> rule, boolean changed) {
        boolean enabled = source.getServer().getGameRules().get(rule);
        source.sendSuccess(() -> Component.literal(name + " = " + enabled), changed);
        return enabled ? 1 : 0;
    }

    private static int showMode(CommandSourceStack source, boolean changed) {
        var mode = randomMode(source.getServer().getGameRules());
        source.sendSuccess(() -> Component.literal("randomMode = " + mode.commandName()), changed);
        return mode.ordinal();
    }

    private static int showRerollDays(CommandSourceStack source, boolean changed) {
        int days = source.getServer().getGameRules().get(REROLL_DAYS.get());
        source.sendSuccess(() -> Component.literal("rerollDays = " + days), changed);
        return days;
    }
}
