package dev.sonicexe;

import net.fabricmc.fabric.api.object.builder.v1.block.FabricBlockSettings;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.LeavesBlock;
import net.minecraft.block.PillarBlock;
import net.minecraft.block.enums.DoubleBlockHalf;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemConvertible;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.Heightmap;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * v7.8, шаг 2: ЗАРАЖЁННЫЕ БЛОКИ (10 обычных блоков x 2 стадии: "трещины" и "заражение").
 *
 * Как работает:
 *  - стадия заражения 2+: обычные блоки рядом с игроками (только Верхний мир, только открытые воздуху) постепенно становятся потрескавшимися;
 *  - стадия 3+: потрескавшиеся становятся заражёнными;
 *  - блок остаётся блоком (стена -- стеной, пол -- полом): дом не рассыпается, но выглядит заражённым;
 *  - сундуки, печи и прочие контейнеры в список не входят и не затрагиваются;
 *  - у каждого заражённого блока есть исходный: хорошая концовка вернёт мир (метод restoreAround уже работает, команда "infection cleanse");
 *  - покрытие: камень, булыжник, земля, дёрн, песок, дубовые доски/бревно/листва, кирпич, стекло (другие породы дерева и камня пока не заражаются).
 */
public final class InfectedBlocks {
    private InfectedBlocks() {}

    private static final Map<Block, Block> TO_CRACKED = new HashMap<>();    // обычный -> потрескавшийся
    private static final Map<Block, Block> TO_INFECTED = new HashMap<>();   // потрескавшийся -> заражённый
    private static final Map<Block, Block> TO_BASE = new HashMap<>();       // любой заражённый -> обычный
    private static final List<Block> ALL = new ArrayList<>();
    private static final List<Item> ITEMS = new ArrayList<>();
    private static Block crystalSmall, crystalMid, crystalTall;
    private static final String[] IDS = {"stone", "cobblestone", "dirt", "grass", "sand", "planks", "log", "leaves", "bricks", "glass"};

    public static void register() {
        add("stone", Blocks.STONE);
        add("cobblestone", Blocks.COBBLESTONE);
        add("dirt", Blocks.DIRT);
        add("grass", Blocks.GRASS_BLOCK);
        add("sand", Blocks.SAND);
        add("planks", Blocks.OAK_PLANKS);
        add("log", Blocks.OAK_LOG);
        add("leaves", Blocks.OAK_LEAVES);
        add("bricks", Blocks.BRICKS);
        add("glass", Blocks.GLASS);
        // 3D-кристаллы (стадии 3-4): светятся слабо, ломаются рукой, ничего не дают
        crystalSmall = reg("crystal_small", new CrystalBlock(FabricBlockSettings.copyOf(Blocks.AMETHYST_CLUSTER).strength(0.3f).noCollision(), CrystalBlock.Size.SMALL));
        crystalMid = reg("crystal_mid", new CrystalBlock(FabricBlockSettings.copyOf(Blocks.AMETHYST_CLUSTER).strength(0.4f), CrystalBlock.Size.MID));
        // высокий шпиль (2 блока): регистрируем только блок, без предмета (его не выдают, он растёт сам)
        crystalTall = Registry.register(Registries.BLOCK, new Identifier(SonicExeMod.MOD_ID, "crystal_tall"), new TallCrystalBlock(FabricBlockSettings.copyOf(Blocks.AMETHYST_CLUSTER).strength(0.5f)));
    }

    private static void add(String id, Block base) {
        Block cracked = reg("cracked_" + id, make(base));
        Block infected = reg("infected_" + id, make(base));
        TO_CRACKED.put(base, cracked);
        TO_INFECTED.put(cracked, infected);
        TO_BASE.put(cracked, base);
        TO_BASE.put(infected, base);
    }

    /** Свойства (твёрдость, звук, инструмент) копируются с обычного блока. */
    private static Block make(Block base) {
        FabricBlockSettings s = FabricBlockSettings.copyOf(base);
        return base instanceof PillarBlock ? new PillarBlock(s) : new Block(s);
    }

    private static Block reg(String name, Block b) {
        Identifier id = new Identifier(SonicExeMod.MOD_ID, name);
        Registry.register(Registries.BLOCK, id, b);
        Item item = Registry.register(Registries.ITEM, id, new BlockItem(b, new Item.Settings()));
        ALL.add(b);
        ITEMS.add(item);
        return b;
    }

    /** Предметы-блоки для творческой вкладки мода. */
    public static List<? extends ItemConvertible> items() { return ITEMS; }

    public static boolean isInfected(Block b) { return TO_BASE.containsKey(b); }

    // ---------------------------------------------------------------------------------------------

    private static BlockState carryAxis(BlockState to, BlockState from) {
        if (from.contains(PillarBlock.AXIS) && to.contains(PillarBlock.AXIS)) to = to.with(PillarBlock.AXIS, from.get(PillarBlock.AXIS));
        return to;
    }

    private static boolean exposed(ServerWorld w, BlockPos pos) {
        for (Direction d : Direction.values()) if (w.getBlockState(pos.offset(d)).isAir()) return true;
        return false;
    }

    /**
     * Раз в секунду для каждого игрока: несколько случайных попыток вокруг него. Скорость и радиус растут со стадией.
     * Бюджет ограничен, чтобы не нагружать сервер и чтобы заражение ползло, а не вспыхивало.
     */
    public static void spread(ServerWorld w, int stage) {
        if (stage < 2) return;
        int attempts = stage >= 4 ? 240 : stage == 3 ? 160 : 100;
        int budget = stage >= 4 ? 10 : stage == 3 ? 6 : 3;
        int radius = stage >= 4 ? 48 : 32;
        int crystalBudget = stage >= 4 ? 8 : 4;
        for (ServerPlayerEntity p : w.getPlayers()) {
            if (p.isSpectator() || !p.isAlive()) continue;
            BlockPos c = p.getBlockPos();
            int done = 0, crystals = 0;
            for (int i = 0; i < attempts && (done < budget || crystals < crystalBudget); i++) {
                int x = c.getX() + w.random.nextInt(radius * 2 + 1) - radius;
                int z = c.getZ() + w.random.nextInt(radius * 2 + 1) - radius;
                BlockPos probe = new BlockPos(x, c.getY(), z);
                if (!w.isChunkLoaded(probe)) continue;
                BlockPos pos;
                if (w.random.nextInt(10) < 7) {                       // чаще заражается поверхность: так видно сразу
                    int top = w.getTopY(Heightmap.Type.WORLD_SURFACE, x, z);
                    pos = new BlockPos(x, top - 1 - (w.random.nextInt(4) == 0 ? w.random.nextInt(3) : 0), z);
                } else {
                    pos = new BlockPos(x, c.getY() + w.random.nextInt(25) - 12, z);
                }
                BlockState st = w.getBlockState(pos);
                Block b = st.getBlock();
                if (stage >= 3 && crystals < crystalBudget && TO_BASE.containsKey(b) && w.random.nextInt(5) == 0) {   // кристалл на заражённом блоке
                    BlockPos above = pos.up();
                    int roll = w.random.nextInt(100);
                    int tallChance = stage >= 4 ? 14 : 6;                  // высокие шпили редкие, на стадии 4 чаще
                    if (roll < tallChance) {
                        if (w.getBlockState(above).isAir() && w.getBlockState(above.up()).isAir() && crystalTall.getDefaultState().canPlaceAt(w, above)) {
                            ((TallCrystalBlock) crystalTall).placeAt(w, above); crystals++; continue;
                        }
                    } else {
                        BlockState cs = (roll < tallChance + 22 ? crystalMid : crystalSmall).getDefaultState();
                        if (w.getBlockState(above).isAir() && cs.canPlaceAt(w, above)) { w.setBlockState(above, cs, Block.NOTIFY_LISTENERS); crystals++; continue; }
                    }
                }
                if (done >= budget) continue;
                Block next = TO_CRACKED.get(b);
                if (next == null && stage >= 3) next = TO_INFECTED.get(b);
                if (next == null || !exposed(w, pos)) continue;
                w.setBlockState(pos, carryAxis(next.getDefaultState(), st), Block.NOTIFY_LISTENERS);
                done++;
            }
        }
    }

    /** Вернуть заражённые блоки в кубе радиуса r (хорошая концовка вызовет это для всех загруженных мест). Возвращает число блоков. */
    public static int restoreAround(ServerWorld w, BlockPos center, int r) {
        int n = 0;
        for (int x = -r; x <= r; x++) {
            for (int z = -r; z <= r; z++) {
                if (!w.isChunkLoaded(center.add(x, 0, z))) continue;
                for (int y = -r; y <= r; y++) {
                    BlockPos pos = center.add(x, y, z);
                    BlockState st = w.getBlockState(pos);
                    if (st.getBlock() instanceof TallCrystalBlock) {                // высокий: убираем обе половины
                        BlockPos partner = st.get(TallCrystalBlock.HALF) == DoubleBlockHalf.LOWER ? pos.up() : pos.down();
                        w.setBlockState(pos, Blocks.AIR.getDefaultState(), Block.NOTIFY_LISTENERS);
                        if (w.getBlockState(partner).getBlock() instanceof TallCrystalBlock) w.setBlockState(partner, Blocks.AIR.getDefaultState(), Block.NOTIFY_LISTENERS);
                        n++; continue;
                    }
                    if (st.getBlock() instanceof CrystalBlock) { w.setBlockState(pos, Blocks.AIR.getDefaultState(), Block.NOTIFY_LISTENERS); n++; continue; }
                    Block base = TO_BASE.get(st.getBlock());
                    if (base == null) continue;
                    BlockState back = carryAxis(base.getDefaultState(), st);
                    if (base == Blocks.OAK_LEAVES) back = back.with(LeavesBlock.PERSISTENT, true);   // чтобы листва не осыпалась
                    w.setBlockState(pos, back, Block.NOTIFY_LISTENERS);
                    n++;
                }
            }
        }
        return n;
    }

    /** Для проверки внешнего вида: выставляет два ряда (потрескавшиеся и заражённые) перед игроком, только на место воздуха. */
    public static int placePreview(ServerWorld w, BlockPos origin) {
        int n = 0;
        for (int i = 0; i < IDS.length; i++) {
            for (int row = 0; row < 2; row++) {
                Block b = Registries.BLOCK.get(new Identifier(SonicExeMod.MOD_ID, (row == 0 ? "cracked_" : "infected_") + IDS[i]));
                BlockPos pos = origin.add(i * 2, 0, row * 2);
                if (w.getBlockState(pos).isAir()) { w.setBlockState(pos, b.getDefaultState(), Block.NOTIFY_LISTENERS); n++; }
            }
            BlockPos above = origin.add(i * 2, 1, 2);        // кристалл на заражённом блоке (где опора твёрдая)
            BlockState cs = (i % 2 == 0 ? crystalSmall : crystalMid).getDefaultState();
            if (w.getBlockState(above).isAir() && cs.canPlaceAt(w, above)) { w.setBlockState(above, cs, Block.NOTIFY_LISTENERS); n++; }
        }
        BlockPos sup = origin.add(-3, 0, 2);                  // высокий шпиль на опоре слева от рядов
        if (w.getBlockState(sup).isAir()) {
            w.setBlockState(sup, Registries.BLOCK.get(new Identifier(SonicExeMod.MOD_ID, "infected_stone")).getDefaultState(), Block.NOTIFY_LISTENERS);
            n++;
        }
        BlockPos tb = sup.up();
        if (w.getBlockState(tb).isAir() && w.getBlockState(tb.up()).isAir() && crystalTall.getDefaultState().canPlaceAt(w, tb)) {
            ((TallCrystalBlock) crystalTall).placeAt(w, tb);
            n += 2;
        }
        return n;
    }
}
