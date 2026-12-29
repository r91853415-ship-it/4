package dev.sonicexe;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.ShapeContext;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.shape.VoxelShape;
import net.minecraft.util.shape.VoxelShapes;
import net.minecraft.world.BlockView;
import net.minecraft.world.WorldAccess;
import net.minecraft.world.WorldView;

/**
 * v7.9, шаг 3: розовые 3D-кристаллы, торчащие из заражённых блоков (стадии заражения 3 и 4).
 * Стоят на твёрдой верхней грани, при пропаже опоры исчезают без дропа, слабо светятся.
 * Малый -- без коллизии (как трава), средний -- с узкой коллизией в центре. Высокие шпили будут только на арене финала.
 */
public class CrystalBlock extends Block {
    public enum Size { SMALL, MID }

    private static final VoxelShape SMALL_SHAPE = VoxelShapes.cuboid(0.15, 0.0, 0.15, 0.85, 0.55, 0.85);
    private static final VoxelShape MID_SHAPE = VoxelShapes.cuboid(0.15, 0.0, 0.15, 0.85, 0.85, 0.85);
    private static final VoxelShape MID_COLLISION = VoxelShapes.cuboid(0.3, 0.0, 0.3, 0.7, 0.7, 0.7);

    private final Size size;

    public CrystalBlock(Settings settings, Size size) {
        super(settings);
        this.size = size;
    }

    @Override
    public VoxelShape getOutlineShape(BlockState state, BlockView world, BlockPos pos, ShapeContext context) {
        return size == Size.SMALL ? SMALL_SHAPE : MID_SHAPE;
    }

    @Override
    public VoxelShape getCollisionShape(BlockState state, BlockView world, BlockPos pos, ShapeContext context) {
        return size == Size.SMALL ? VoxelShapes.empty() : MID_COLLISION;
    }

    @Override
    public boolean canPlaceAt(BlockState state, WorldView world, BlockPos pos) {
        BlockPos below = pos.down();
        return world.getBlockState(below).isSideSolidFullSquare(world, below, Direction.UP);
    }

    @Override
    public BlockState getStateForNeighborUpdate(BlockState state, Direction direction, BlockState neighborState, WorldAccess world, BlockPos pos, BlockPos neighborPos) {
        if (direction == Direction.DOWN && !state.canPlaceAt(world, pos)) return Blocks.AIR.getDefaultState();
        return super.getStateForNeighborUpdate(state, direction, neighborState, world, pos, neighborPos);
    }
}
