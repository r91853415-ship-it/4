package dev.sonicexe;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.PersistentState;

/** Хранит в мире: победил ли игрок (убит Дракон Края). */
public class SonicState extends PersistentState {
    public boolean won = false;
    /** Сколько раз Xenophanes был побеждён (оглушён с наградами). После каждой смерти он сильнее. */
    public int deaths = 0;
    /** Заражение мира (см. Infection): началось ли, сколько тиков активной игры прошло, какая стадия уже объявлена. */
    public boolean infectionStarted = false;
    public long infectionTicks = 0;
    public int infectionStage = 0;

    public static SonicState get(MinecraftServer server) {
        return server.getOverworld().getPersistentStateManager()
                .getOrCreate(SonicState::fromNbt, SonicState::new, "sonicexe_state");
    }

    public static SonicState fromNbt(NbtCompound nbt) {
        SonicState s = new SonicState();
        s.won = nbt.getBoolean("won");
        s.deaths = nbt.getInt("deaths");
        s.infectionStarted = nbt.getBoolean("infStarted");
        s.infectionTicks = nbt.getLong("infTicks");
        s.infectionStage = nbt.getInt("infStage");
        return s;
    }

    @Override
    public NbtCompound writeNbt(NbtCompound nbt) {
        nbt.putBoolean("won", won);
        nbt.putInt("deaths", deaths);
        nbt.putBoolean("infStarted", infectionStarted);
        nbt.putLong("infTicks", infectionTicks);
        nbt.putInt("infStage", infectionStage);
        return nbt;
    }
}
