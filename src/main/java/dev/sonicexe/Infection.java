package dev.sonicexe;

import dev.sonicexe.entity.SonicExeEntity;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * v7.7, шаг 1: ЯДРО ЗАРАЖЕНИЯ МИРА (только счётчик и стадии; блоки, кристаллы и мобы подключаются следующими шагами).
 *
 * Правила:
 *  - начинается с ПЕРВОГО появления Xenophanes (до этого мир обычный);
 *  - один счётчик на весь мир, хранится в мире (SonicState);
 *  - считается только АКТИВНОЕ время: хотя бы один живой игрок двигался за последние 30 секунд и не спит;
 *    афк, меню (в одиночной игре сервер на паузе) и сон время не двигают;
 *  - только растёт (единственный способ очистить мир -- хорошая концовка, она будет в одном из следующих шагов).
 *
 * Стадии: 1 -- с первого появления (мир обычный), 2 -- "Трещины" (блоки покрываются трещинами), 3 -- "Кристаллы" (блоки заражаются, затем из них
 * начнут торчать 3D-кристаллы), 4 -- "Мёртвый мир". Пороги: 0,5 / 1,5 / 3 часа активной игры (чтобы успевать и при быстром прохождении).
 */
public final class Infection {
    private Infection() {}

    public static final long HOUR = 20L * 60 * 60;
    /** С какого времени активной игры (в часах) начинается стадия 1, 2, 3, 4. Потом переедет в файл настроек. */
    public static final double[] STAGE_HOURS = {0.0, 0.5, 1.5, 3.0};
    private static final int AFK_TICKS = 20 * 30;

    private static final Map<UUID, Vec3d> LAST_POS = new HashMap<>();
    private static final Map<UUID, Long> LAST_MOVE = new HashMap<>();

    public static int stageOfTicks(long ticks) {
        int st = 1;
        for (int i = 1; i < STAGE_HOURS.length; i++) if (ticks >= (long) (STAGE_HOURS[i] * HOUR)) st = i + 1;
        return st;
    }

    /** 0 -- ещё не началось, иначе 1..4. */
    public static int stage(SonicState s) { return s.infectionStarted ? stageOfTicks(s.infectionTicks) : 0; }
    public static int stageNow(MinecraftServer server) { return stage(SonicState.get(server)); }
    public static double hours(SonicState s) { return s.infectionTicks / (double) HOUR; }

    /** Сколько часов активной игры до следующей стадии (-1, если уже последняя). */
    public static double hoursToNext(SonicState s) {
        int cur = stageOfTicks(s.infectionTicks);
        if (cur >= STAGE_HOURS.length) return -1;
        return STAGE_HOURS[cur] - hours(s);
    }

    public static String stageName(int stage) {
        return switch (stage) {
            case 0 -> "не началось";
            case 1 -> "1: тишина";
            case 2 -> "2: трещины";
            case 3 -> "3: кристаллы";
            default -> "4: мёртвый мир";
        };
    }

    /** Заражение начинается с первого появления Xenophanes. */
    public static void start(MinecraftServer server) {
        SonicState st = SonicState.get(server);
        if (st.infectionStarted) return;
        st.infectionStarted = true;
        st.infectionStage = 1;
        st.markDirty();
    }

    /** Админская: выставить время заражения (часы активной игры). Стадия пересчитывается молча, без сообщений. */
    public static void setHours(MinecraftServer server, double hours) {
        SonicState st = SonicState.get(server);
        st.infectionStarted = true;
        st.infectionTicks = (long) (Math.max(0, hours) * HOUR);
        st.infectionStage = stageOfTicks(st.infectionTicks);
        st.markDirty();
    }

    public static void reset(MinecraftServer server) {
        SonicState st = SonicState.get(server);
        st.infectionStarted = false;
        st.infectionTicks = 0;
        st.infectionStage = 0;
        st.markDirty();
    }

    public static void forget(UUID id) { LAST_POS.remove(id); LAST_MOVE.remove(id); }

    /** Вызывать раз в секунду. */
    public static void tick(MinecraftServer server) {
        SonicState st = SonicState.get(server);
        if (st.won) return;
        if (!st.infectionStarted) {
            if (SonicExeEntity.anyLoaded(server)) start(server); else return;
        }
        long now = server.getTicks();
        boolean active = false;
        for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
            if (p.isSpectator() || !p.isAlive()) continue;
            Vec3d pos = p.getPos();
            Vec3d last = LAST_POS.get(p.getUuid());
            if (last == null || pos.squaredDistanceTo(last) > 0.04) { LAST_MOVE.put(p.getUuid(), now); LAST_POS.put(p.getUuid(), pos); }
            Long lm = LAST_MOVE.get(p.getUuid());
            if (!p.isSleeping() && lm != null && now - lm <= AFK_TICKS) active = true;
        }
        if (!active) return;

        st.infectionTicks += 20;
        st.markDirty();
        int cur = stageOfTicks(st.infectionTicks);
        if (cur >= 2) { haze(server, cur); InfectedMobs.aura(server); }
        if (cur >= 2) {                                 // стадия 2+: блоки вокруг игроков начинают заражаться
            for (ServerWorld w : server.getWorlds()) if (w.getRegistryKey() == World.OVERWORLD) InfectedBlocks.spread(w, cur);
        }
        if (cur > st.infectionStage) {
            st.infectionStage = cur;
            announce(server, cur);
        }
    }

    /** Дымка: пепел (со стадии 2) и розовые споры (со стадии 3) в воздухе вокруг игроков, гуще с каждой стадией. Настоящий туман добавим клиентской частью. */
    private static void haze(MinecraftServer server, int stage) {
        int n = stage >= 4 ? 30 : stage == 3 ? 16 : 8;
        for (ServerWorld w : server.getWorlds()) {
            if (w.getRegistryKey() != World.OVERWORLD) continue;
            for (ServerPlayerEntity p : w.getPlayers()) {
                if (p.isSpectator()) continue;
                w.spawnParticles(ParticleTypes.ASH, p.getX(), p.getY() + 1.5, p.getZ(), n, 10, 4, 10, 0.01);
                if (stage >= 3) w.spawnParticles(ParticleTypes.CRIMSON_SPORE, p.getX(), p.getY() + 1.0, p.getZ(), n / 2, 10, 3, 10, 0.0);
            }
        }
    }

    /** Смена стадии: Xenophanes говорит об этом всем и слышен низкий пульс. Сцены (камера) добавятся позже. */
    private static void announce(MinecraftServer server, int stage) {
        Lines.Cat cat = stage == 2 ? Lines.STAGE_2 : stage == 3 ? Lines.STAGE_3 : stage >= 4 ? Lines.STAGE_4 : null;
        if (cat == null) return;
        for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
            Lines.speak(p, Lines.pick(cat));
            p.getServerWorld().playSound(null, p.getBlockPos(), SoundEvents.ENTITY_WARDEN_HEARTBEAT, SoundCategory.AMBIENT, 1.2f, 0.5f);
        }
    }
}
