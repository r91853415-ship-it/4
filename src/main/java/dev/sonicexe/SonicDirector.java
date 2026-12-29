package dev.sonicexe;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import dev.sonicexe.entity.SonicExeEntity;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.command.argument.EntityArgumentType;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.entity.Entity;
import net.minecraft.entity.boss.dragon.EnderDragonEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.network.packet.s2c.play.SubtitleS2CPacket;
import net.minecraft.network.packet.s2c.play.TitleS2CPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.Difficulty;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Режиссёр: спавн/респавн Sonic.exe, мини-игры, шум, победа, команды. */
public final class SonicDirector {
    private static final int FIRST_SPAWN_DELAY = 20 * 90;    // первое появление через 1.5 минуты
    private static final int RESPAWN_DELAY     = 20 * 100;   // повторное появление через ~1.7 минуты
    private static final Map<UUID, Integer> TIMERS = new HashMap<>();

    private SonicDirector() {}

    public static void init() {
        // страховка: если по какой-то причине загрузился второй Xenophanes (например, старый вернулся из выгруженных чанков) -- лишний исчезает
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents.ENTITY_LOAD.register((entity, world) -> {
            if (entity.getType() != ModEntities.SONIC_EXE) return;
            for (ServerWorld w : world.getServer().getWorlds())
                if (!w.getEntitiesByType(ModEntities.SONIC_EXE, e -> e != entity && e.isAlive()).isEmpty()) { entity.discard(); return; }
        });
        MiniGames.init();
        ServerTickEvents.END_WORLD_TICK.register(SonicDirector::tickWorld);
        ServerTickEvents.END_SERVER_TICK.register(SonicDirector::tickServer);

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            UUID id = handler.player.getUuid();
            TIMERS.remove(id);
            MiniGames.cancel(handler.player);
            MiniGames.forget(id);
            PlayerProfile.forget(id);
            Infection.forget(id);
        });

        // Шум: Sonic слышит, как ты копаешь и строишь
        PlayerBlockBreakEvents.AFTER.register((world, player, pos, state, be) -> {
            if (player instanceof ServerPlayerEntity sp) MiniGames.noise(sp, Vec3d.ofCenter(pos));
        });
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (!world.isClient && player instanceof ServerPlayerEntity sp && sp.getStackInHand(hand).getItem() instanceof BlockItem) {
                MiniGames.noise(sp, Vec3d.ofCenter(hit.getBlockPos().offset(hit.getSide())));
            }
            return ActionResult.PASS;
        });

        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (entity instanceof EnderDragonEntity && entity.getWorld() instanceof ServerWorld w) {
                win(w.getServer());
            }
            if (entity instanceof ServerPlayerEntity sp && sp.getWorld() instanceof ServerWorld pw) {
                MiniGames.cancel(sp);
                if (!SonicState.get(pw.getServer()).won && SonicExeEntity.nearestTo(pw, sp.getPos()) != null) {
                    Lines.speak(sp, Lines.pick(Lines.KILL));
                }
            }
        });

        CommandRegistrationCallback.EVENT.register((dispatcher, access, env) ->
                dispatcher.register(CommandManager.literal("sonicexe")
                        .requires(src -> src.hasPermissionLevel(2))
                        .then(CommandManager.literal("spawn").executes(ctx -> {
                            ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
                            boolean ok = spawnNear((ServerWorld) p.getWorld(), p);
                            ctx.getSource().sendFeedback(() -> Text.literal(ok ? "Sonic.exe появился." : "Нет места для спавна."), false);
                            return Command.SINGLE_SUCCESS;
                        }))
                        .then(CommandManager.literal("remove").executes(ctx -> {
                            int n = removeAll(ctx.getSource().getServer());
                            ctx.getSource().sendFeedback(() -> Text.literal("Удалено: " + n), false);
                            return Command.SINGLE_SUCCESS;
                        }))
                        .then(CommandManager.literal("reset").executes(ctx -> {
                            SonicState st = SonicState.get(ctx.getSource().getServer());
                            st.won = false;
                            st.markDirty();
                            TIMERS.clear();
                            ctx.getSource().sendFeedback(() -> Text.literal("Победа сброшена, охота продолжится."), true);
                            return Command.SINGLE_SUCCESS;
                        }))
                        .then(CommandManager.literal("infection")
                                .executes(ctx -> {
                                    SonicState st = SonicState.get(ctx.getSource().getServer());
                                    double next = Infection.hoursToNext(st);
                                    String msg = "Заражение: стадия " + Infection.stageName(Infection.stage(st))
                                            + String.format(", %.2f ч активной игры", Infection.hours(st))
                                            + (st.infectionStarted && next > 0 ? String.format(" (до следующей стадии %.2f ч)", next) : "");
                                    ctx.getSource().sendFeedback(() -> Text.literal(msg), false);
                                    return Command.SINGLE_SUCCESS;
                                })
                                .then(CommandManager.literal("set").then(CommandManager.argument("hours", IntegerArgumentType.integer(0, 200)).executes(ctx -> {
                                    int h = IntegerArgumentType.getInteger(ctx, "hours");
                                    Infection.setHours(ctx.getSource().getServer(), h);
                                    ctx.getSource().sendFeedback(() -> Text.literal("Заражение: " + h + " ч активной игры, стадия " + Infection.stageName(Infection.stageNow(ctx.getSource().getServer()))), true);
                                    return Command.SINGLE_SUCCESS;
                                })))
                                .then(CommandManager.literal("cleanse")
                                        .executes(ctx -> cleanse(ctx, 16))
                                        .then(CommandManager.argument("radius", IntegerArgumentType.integer(1, 48)).executes(ctx -> cleanse(ctx, IntegerArgumentType.getInteger(ctx, "radius")))))
                                .then(CommandManager.literal("mob").executes(ctx -> {
                                    String msg = InfectedMobs.infectNearest(ctx.getSource().getPlayerOrThrow());
                                    ctx.getSource().sendFeedback(() -> Text.literal(msg), false);
                                    return Command.SINGLE_SUCCESS;
                                }))
                                .then(CommandManager.literal("preview").executes(ctx -> {
                                    ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
                                    int n = InfectedBlocks.placePreview((ServerWorld) p.getWorld(), p.getBlockPos().add(3, 0, 3));
                                    ctx.getSource().sendFeedback(() -> Text.literal("Выставлено блоков: " + n + " (два ряда: трещины и заражение). Убрать: /sonicexe infection cleanse"), false);
                                    return Command.SINGLE_SUCCESS;
                                }))
                                .then(CommandManager.literal("reset").executes(ctx -> {
                                    Infection.reset(ctx.getSource().getServer());
                                    ctx.getSource().sendFeedback(() -> Text.literal("Заражение сброшено: мир чист, начнётся с нового появления Xenophanes."), true);
                                    return Command.SINGLE_SUCCESS;
                                })))
                        .then(CommandManager.literal("debug").executes(ctx -> {
                            MinecraftServer srv = ctx.getSource().getServer();
                            SonicState st = SonicState.get(srv);
                            SonicExeEntity e = SonicExeEntity.first(srv);
                            String msg = "\u00a75[Xenophanes debug]\u00a7r\nСмертей: " + st.deaths + " | заражение: " + Infection.stageName(Infection.stage(st))
                                    + String.format(", %.2f ч", Infection.hours(st)) + "\n"
                                    + (e == null ? "Xenophanes сейчас нет в мире." : e.debugInfo());
                            ctx.getSource().sendFeedback(() -> Text.literal(msg), false);
                            return Command.SINGLE_SUCCESS;
                        }))
                        .then(CommandManager.literal("deaths")
                                .executes(ctx -> {
                                    int n = SonicState.get(ctx.getSource().getServer()).deaths;
                                    ctx.getSource().sendFeedback(() -> Text.literal("Смертей Xenophanes: " + n + " (каждая делает его сильнее)"), false);
                                    return Command.SINGLE_SUCCESS;
                                })
                                .then(CommandManager.literal("reset").executes(ctx -> {
                                    SonicState st = SonicState.get(ctx.getSource().getServer());
                                    st.deaths = 0; st.markDirty();
                                    ctx.getSource().sendFeedback(() -> Text.literal("Счётчик смертей сброшен: он снова слабый."), true);
                                    return Command.SINGLE_SUCCESS;
                                }))
                                .then(CommandManager.literal("set").then(CommandManager.argument("n", IntegerArgumentType.integer(0, 200)).executes(ctx -> {
                                    int n = IntegerArgumentType.getInteger(ctx, "n");
                                    SonicState st = SonicState.get(ctx.getSource().getServer());
                                    st.deaths = n; st.markDirty();
                                    ctx.getSource().sendFeedback(() -> Text.literal("Смертей Xenophanes теперь: " + n), true);
                                    return Command.SINGLE_SUCCESS;
                                }))))
                        .then(CommandManager.literal("target")
                                .then(CommandManager.argument("player", EntityArgumentType.player()).executes(ctx -> {
                                    ServerPlayerEntity p = EntityArgumentType.getPlayer(ctx, "player");
                                    SonicExeEntity e = SonicExeEntity.first(ctx.getSource().getServer());
                                    ctx.getSource().sendFeedback(() -> Text.literal(e == null ? "Xenophanes сейчас нет в мире." : "Новая цель: " + p.getName().getString()), true);
                                    if (e != null) e.forceTarget(p);
                                    return Command.SINGLE_SUCCESS;
                                })))
                        .then(minigameNode())
                        .then(CommandManager.literal("lines").executes(ctx -> {
                            ctx.getSource().sendFeedback(() -> Text.literal("Уникальных фраз Sonic.exe: " + Lines.total()), false);
                            return Command.SINGLE_SUCCESS;
                        }))
                        .then(CommandManager.literal("loot")
                                .then(CommandManager.argument("tier", IntegerArgumentType.integer(1, 3)).executes(ctx -> {
                                    ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
                                    Loot.give(p, IntegerArgumentType.getInteger(ctx, "tier"), p.getPos());
                                    return Command.SINGLE_SUCCESS;
                                })))));
    }

    /** /sonicexe minigame <тип> -- список строится из MiniGames.Type автоматически. */
    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<ServerCommandSource> minigameNode() {
        com.mojang.brigadier.builder.LiteralArgumentBuilder<ServerCommandSource> n = CommandManager.literal("minigame");
        for (MiniGames.Type t : MiniGames.Type.values()) n.then(CommandManager.literal(t.name().toLowerCase()).executes(ctx -> mg(ctx, t)));
        return n;
    }

    /** Вернуть заражённые блоки вокруг игрока к обычным (для проверки и как аварийный откат). */
    private static int cleanse(CommandContext<ServerCommandSource> ctx, int r) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
        int n = InfectedBlocks.restoreAround((ServerWorld) p.getWorld(), p.getBlockPos(), r);
        ctx.getSource().sendFeedback(() -> Text.literal("Очищено блоков: " + n), true);
        return Command.SINGLE_SUCCESS;
    }

    private static int mg(CommandContext<ServerCommandSource> ctx, MiniGames.Type t) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
        boolean ok = MiniGames.start(p, t);
        ctx.getSource().sendFeedback(() -> Text.literal(ok ? "Мини-игра запущена." : "Не вышло (уже идёт игра или нет места)."), false);
        return Command.SINGLE_SUCCESS;
    }

    private static void tickServer(MinecraftServer server) {
        int t = server.getTicks();
        for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) PlayerProfile.get(p).track(p);
        if (t % 20 == 0) {
            for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
                if (!p.isCreative() && !p.isSpectator()) PlayerProfile.get(p).update(p);
            }
            Artifacts.passives(server);
            Infection.tick(server);
        }
        if (t % 10 == 0) MiniGames.tick(server);
    }

    private static void tickWorld(ServerWorld w) {
        if (w.getTime() % 20 != 0) return;
        if (w.getDifficulty() == Difficulty.PEACEFUL) return;
        if (SonicState.get(w.getServer()).won) return;
        int now = w.getServer().getTicks();

        for (SonicExeEntity x : w.getEntitiesByType(ModEntities.SONIC_EXE, e -> e.isAlive())) x.directorTick(w);

        for (ServerPlayerEntity p : w.getPlayers()) {
            if (p.isCreative() || p.isSpectator() || !p.isAlive()) continue;

            boolean exists = SonicExeEntity.anyLoaded(w.getServer());     // один на весь сервер, где бы он ни бродил
            boolean near = !w.getEntitiesByType(ModEntities.SONIC_EXE, p.getBoundingBox().expand(200), e -> true).isEmpty();
            if (exists) {
                TIMERS.put(p.getUuid(), RESPAWN_DELAY);
                if (near && SonicExeEntity.isTargetOf(w.getServer(), p)) MiniGames.maybeStart(p, now);       // мини-игры -- только для того, за кем он охотится
                continue;
            }
            int t = TIMERS.getOrDefault(p.getUuid(), FIRST_SPAWN_DELAY) - 20;
            if (t <= 0) {
                spawnNear(w, p);
                t = RESPAWN_DELAY;
            }
            TIMERS.put(p.getUuid(), t);
        }
    }

    public static boolean spawnNear(ServerWorld w, ServerPlayerEntity p) {
        if (SonicExeEntity.anyLoaded(w.getServer())) return false;     // не создаём второго
        BlockPos spot = SonicExeEntity.findSpotHidden(w, p.getBlockPos(), p, 26, 36, w.random);
        if (spot == null) return false;
        SonicExeEntity e = ModEntities.SONIC_EXE.create(w);
        if (e == null) return false;
        e.refreshPositionAndAngles(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5, w.random.nextFloat() * 360f, 0f);
        e.assignTarget(p);
        w.spawnEntity(e);
        Infection.start(w.getServer());               // мир начинает заражаться с его первого появления
        w.playSound(null, p.getBlockPos(), SoundEvents.ENTITY_ENDERMAN_STARE, SoundCategory.HOSTILE, 1.0f, 0.5f);
        p.sendMessage(Text.literal("\u00a74\u00a7lI'VE FOUND YOU..."), true);
        Lines.speak(p, Lines.pick(Lines.SPAWN));
        return true;
    }

    /**
     * Цель ушла в другое измерение: старый Xenophanes исчезает, и ровно один новый появляется рядом с ней (вне поля зрения).
     * Здоровье (в долях), цель и выученные веса переносятся. Двоих одновременно никогда не бывает: сначала discard, потом spawn.
     */
    public static boolean transfer(SonicExeEntity old, ServerPlayerEntity target) {
        if (!(target.getWorld() instanceof ServerWorld tw)) return false;
        BlockPos spot = SonicExeEntity.findSpotHidden(tw, target.getBlockPos(), target, 45, 65, tw.random);
        if (spot == null) return false;
        SonicExeEntity n = ModEntities.SONIC_EXE.create(tw);
        if (n == null) return false;
        n.refreshPositionAndAngles(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5, tw.random.nextFloat() * 360f, 0f);
        n.inheritFrom(old, target);
        old.discard();
        tw.spawnEntity(n);
        return true;
    }

    private static int removeAll(MinecraftServer server) {
        int n = 0;
        for (ServerWorld w : server.getWorlds()) {
            for (Entity e : w.getEntitiesByType(ModEntities.SONIC_EXE, x -> true)) {
                e.discard();
                n++;
            }
        }
        return n;
    }

    private static void win(MinecraftServer server) {
        SonicState st = SonicState.get(server);
        st.won = true;
        st.markDirty();
        removeAll(server);
        MiniGames.clearAll(server);
        for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
            Lines.speak(p, "Нет... это невозможно... Я ещё вернусь...");
            p.networkHandler.sendPacket(new TitleS2CPacket(Text.literal("\u00a7a\u00a7lТЫ ВЫЖИЛ")));
            p.networkHandler.sendPacket(new SubtitleS2CPacket(Text.literal("\u00a77Дракон Края повержен. Sonic.exe исчез...")));
        }
    }
}
