package dev.sonicexe;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.ShapeContext;
import net.minecraft.block.enums.DoubleBlockHalf;
import net.minecraft.state.StateManager;
import net.minecraft.state.property.EnumProperty;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.shape.VoxelShape;
import net.minecraft.util.shape.VoxelShapes;
import net.minecraft.world.BlockView;
import net.minecraft.world.World;
import net.minecraft.world.WorldAccess;
import net.minecraft.world.WorldView;

/**
 * v7.10: высокий кристалл-шпиль на два блока (как высокий цветок: нижняя и верхняя половины).
 * Ломается целиком (если убрать одну половину или опору, исчезает вся), ничего не даёт, слабо светится.
 * Растёт на заражённых блоках со стадии 3 (на стадии 4 чаще).
 */
public class TallCrystalBlock extends Block {
    public static final EnumProperty<DoubleBlockHalf> HALF = Properties.DOUBLE_BLOCK_HALF;

    private static final VoxelShape LOWER_SHAPE = VoxelShapes.cuboid(0.15, 0.0, 0.15, 0.85, 1.0, 0.85);
    private static final VoxelShape UPPER_SHAPE = VoxelShapes.cuboid(0.3, 0.0, 0.3, 0.7, 1.0, 0.7);
    private static final VoxelShape LOWER_COLLISION = VoxelShapes.cuboid(0.3, 0.0, 0.3, 0.7, 1.0, 0.7);
    private static final VoxelShape UPPER_COLLISION = VoxelShapes.cuboid(0.35, 0.0, 0.35, 0.65, 0.75, 0.65);

    public TallCrystalBlock(Settings settings) {
        super(settings);
        setDefaultState(getStateManager().getDefaultState().with(HALF, DoubleBlockHalf.LOWER));
    }

    @Override
    protected void appendProperties(StateManager.Builder<Block, BlockState> builder) { builder.add(HALF); }

    @Override
    public VoxelShape getOutlineShape(BlockState state, BlockView world, BlockPos pos, ShapeContext context) {
        return state.get(HALF) == DoubleBlockHalf.LOWER ? LOWER_SHAPE : UPPER_SHAPE;
    }

    @Override
    public VoxelShape getCollisionShape(BlockState state, BlockView world, BlockPos pos, ShapeContext context) {
        return state.get(HALF) == DoubleBlockHalf.LOWER ? LOWER_COLLISION : UPPER_COLLISION;
    }

    @Override
    public boolean canPlaceAt(BlockState state, WorldView world, BlockPos pos) {
        BlockPos below = pos.down();
        BlockState b = world.getBlockState(below);
        if (state.get(HALF) == DoubleBlockHalf.LOWER) return b.isSideSolidFullSquare(world, below, Direction.UP);
        return b.isOf(this) && b.get(HALF) == DoubleBlockHalf.LOWER;
    }

    @Override
    public BlockState getStateForNeighborUpdate(BlockState state, Direction direction, BlockState neighborState, WorldAccess world, BlockPos pos, BlockPos neighborPos) {
        DoubleBlockHalf half = state.get(HALF);
        if (direction.getAxis() == Direction.Axis.Y && (half == DoubleBlockHalf.LOWER) == (direction == Direction.UP)) {
            if (neighborState.isOf(this) && neighborState.get(HALF) != half) return state;      // парная половина на месте
            return Blocks.AIR.getDefaultState();
        }
        if (half == DoubleBlockHalf.LOWER && direction == Direction.DOWN && !state.canPlaceAt(world, pos)) return Blocks.AIR.getDefaultState();
        return super.getStateForNeighborUpdate(state, direction, neighborState, world, pos, neighborPos);
    }

    /** Ставит обе половины сразу (без обновления соседей). */
    public void placeAt(World w, BlockPos pos) {
        w.setBlockState(pos, getDefaultState().with(HALF, DoubleBlockHalf.LOWER), Block.NOTIFY_LISTENERS);
        w.setBlockState(pos.up(), getDefaultState().with(HALF, DoubleBlockHalf.UPPER), Block.NOTIFY_LISTENERS);
    }
}
