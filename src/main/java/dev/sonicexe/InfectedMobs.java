package dev.sonicexe;

import dev.sonicexe.entity.SonicExeEntity;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.minecraft.entity.attribute.EntityAttribute;
import net.minecraft.entity.attribute.EntityAttributeInstance;
import net.minecraft.entity.attribute.EntityAttributeModifier;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.boss.WitherEntity;
import net.minecraft.entity.boss.dragon.EnderDragonEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.mob.ElderGuardianEntity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.mob.Monster;
import net.minecraft.entity.mob.WardenEntity;
import net.minecraft.entity.passive.AnimalEntity;
import net.minecraft.entity.passive.TameableEntity;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.world.World;

import java.util.List;
import java.util.UUID;

/**
 * v7.11, шаг 4 (серверная часть): ЗАРАЖЁННЫЕ МОБЫ. Внешний вид (кровь и кристаллы на моделях) придёт отдельным клиентским шагом;
 * пока заражённых видно по розово-фиолетовой ауре из частиц.
 *
 *  - Мобы заражаются при появлении/загрузке (один бросок на моба, метка сохраняется в мире), только в Верхнем мире, начиная со стадии заражения 2:
 *    шанс 8% / 25% / 50% на стадиях 2 / 3 / 4 (для животных чуть выше).
 *  - Враждебные становятся сильнее, но НЕ слишком: здоровье +20%, урон +20%, дальность обнаружения +40%, скорость +5%.
 *  - Животные дают 0-1 предмет вместо обычного дропа.
 *  - Не заражаются: Xenophanes, боссы (Дракон, Иссушитель, Хранитель, Древний страж), прирученные питомцы, жители.
 */
public final class InfectedMobs {
    private InfectedMobs() {}

    public static final String TAG_CHECKED = "sonicexe_checked";
    public static final String TAG_INFECTED = "sonicexe_infected";
    private static final UUID MOD_ID = UUID.fromString("e1a4c7d2-5b39-4f08-9c6e-2d7b8a1f3c55");

    public static boolean isInfected(Entity e) { return e.getCommandTags().contains(TAG_INFECTED); }

    private static boolean eligible(MobEntity m) {
        if (m instanceof SonicExeEntity || m instanceof EnderDragonEntity || m instanceof WitherEntity
                || m instanceof WardenEntity || m instanceof ElderGuardianEntity) return false;
        if (m instanceof TameableEntity t && t.isTamed()) return false;
        return m instanceof Monster || m instanceof AnimalEntity;
    }

    public static void init() {
        // бросок на заражение: один раз на моба
        ServerEntityEvents.ENTITY_LOAD.register((entity, world) -> {
            if (!(entity instanceof MobEntity m) || !(world instanceof ServerWorld sw)) return;
            if (world.getRegistryKey() != World.OVERWORLD || m.getCommandTags().contains(TAG_CHECKED) || !eligible(m)) return;
            int stage = Infection.stageNow(sw.getServer());
            if (stage < 2) return;                                   // до заражения моб не помечается, бросок будет позже
            m.addCommandTag(TAG_CHECKED);
            int chance = stage >= 4 ? 50 : stage == 3 ? 25 : 8;
            if (m instanceof AnimalEntity) chance += 4;
            if (sw.random.nextInt(100) < chance) infect(m);
        });

        // животные: дроп 0-1 (предметы появляются при смерти, оставляем не более одного, с шансом 50%)
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (!(entity instanceof AnimalEntity) || !isInfected(entity) || !(entity.getWorld() instanceof ServerWorld w)) return;
            List<ItemEntity> drops = w.getEntitiesByClass(ItemEntity.class, entity.getBoundingBox().expand(2.5), it -> it.age < 5);
            ItemEntity keep = null;
            for (ItemEntity it : drops) {
                if (keep == null && w.random.nextBoolean()) { it.getStack().setCount(1); keep = it; }
                else it.discard();
            }
        });
    }

    /** Сделать моба заражённым (усиление только для враждебных). */
    public static void infect(MobEntity m) {
        m.addCommandTag(TAG_INFECTED);
        m.addCommandTag(TAG_CHECKED);
        if (m instanceof Monster) {
            mod(m, EntityAttributes.GENERIC_MAX_HEALTH, 0.20);
            mod(m, EntityAttributes.GENERIC_ATTACK_DAMAGE, 0.20);
            mod(m, EntityAttributes.GENERIC_FOLLOW_RANGE, 0.40);
            mod(m, EntityAttributes.GENERIC_MOVEMENT_SPEED, 0.05);
            m.setHealth(m.getMaxHealth());
        }
    }

    private static void mod(MobEntity m, EntityAttribute attr, double v) {
        EntityAttributeInstance a = m.getAttributeInstance(attr);
        if (a == null) return;                                       // у этого моба нет такого атрибута
        a.removeModifier(MOD_ID);
        a.addPersistentModifier(new EntityAttributeModifier(MOD_ID, "sonic_infected", v, EntityAttributeModifier.Operation.MULTIPLY_TOTAL));
    }

    /** Аура вокруг заражённых мобов рядом с игроками (раз в секунду): пока вместо моделей с кровью и кристаллами. */
    public static void aura(MinecraftServer server) {
        for (ServerWorld w : server.getWorlds()) {
            if (w.getRegistryKey() != World.OVERWORLD) continue;
            for (ServerPlayerEntity p : w.getPlayers()) {
                if (p.isSpectator()) continue;
                List<MobEntity> list = w.getEntitiesByClass(MobEntity.class, p.getBoundingBox().expand(24), InfectedMobs::isInfected);
                int n = 0;
                for (MobEntity m : list) {
                    if (n++ >= 12) break;
                    w.spawnParticles(ParticleTypes.WITCH, m.getX(), m.getY() + m.getHeight() * 0.6, m.getZ(), 3, 0.3, 0.3, 0.3, 0.0);
                    w.spawnParticles(ParticleTypes.CRIMSON_SPORE, m.getX(), m.getY() + m.getHeight() * 0.5, m.getZ(), 2, 0.3, 0.4, 0.3, 0.0);
                }
            }
        }
    }

    /** Для проверки: заразить ближайшего моба в радиусе 10 блоков. Возвращает сообщение для игрока. */
    public static String infectNearest(ServerPlayerEntity p) {
        ServerWorld w = p.getServerWorld();
        List<MobEntity> l = w.getEntitiesByClass(MobEntity.class, p.getBoundingBox().expand(10), m -> eligible(m) && !isInfected(m));
        if (l.isEmpty()) return "Рядом нет подходящих мобов (радиус 10 блоков).";
        MobEntity best = l.get(0);
        for (MobEntity m : l) if (m.squaredDistanceTo(p) < best.squaredDistanceTo(p)) best = m;
        infect(best);
        return "Заражён: " + best.getName().getString() + (best instanceof Monster ? " (здоровье, урон, обзор и скорость выше)." : " (дроп теперь 0-1).");
    }
}
