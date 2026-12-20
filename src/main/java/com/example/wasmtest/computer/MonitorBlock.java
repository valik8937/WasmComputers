package com.example.wasmtest.computer;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraftforge.network.NetworkHooks;

import javax.annotation.Nullable;

/** Monitor block: opens the terminal of an adjacent computer case. */
public class MonitorBlock extends HorizontalDirectionalBlock {
    public static final DirectionProperty FACING = HorizontalDirectionalBlock.FACING;

    public MonitorBlock(Properties properties) {
        super(properties);
        this.registerDefaultState(this.stateDefinition.any().setValue(FACING, Direction.NORTH));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }

    @Nullable
    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return this.defaultBlockState().setValue(FACING, context.getHorizontalDirection().getOpposite());
    }

    @Override
    public BlockState rotate(BlockState state, Rotation rotation) {
        return state.setValue(FACING, rotation.rotate(state.getValue(FACING)));
    }

    @Override
    public BlockState mirror(BlockState state, Mirror mirror) {
        return state.rotate(mirror.getRotation(state.getValue(FACING)));
    }

    @Override
    public InteractionResult use(BlockState state, Level level, BlockPos pos, Player player, InteractionHand hand, BlockHitResult hit) {
        if (level.isClientSide) {
            return InteractionResult.SUCCESS;
        }
        if (!(player instanceof ServerPlayer serverPlayer)) {
            return InteractionResult.CONSUME;
        }
        BlockPos computerPos = findComputer(level, pos);
        if (computerPos == null) {
            serverPlayer.displayClientMessage(Component.translatable("message.wasmtest.no_computer"), false);
            return InteractionResult.CONSUME;
        }
        SimpleMenuProvider provider = new SimpleMenuProvider(
                (containerId, inventory, p) -> new TerminalMenu(containerId, inventory, computerPos),
                Component.translatable("gui.wasmtest.terminal.title"));
        NetworkHooks.openScreen(serverPlayer, provider, buffer -> buffer.writeBlockPos(computerPos));
        if (level.getBlockEntity(computerPos) instanceof ComputerCaseBlockEntity computer) {
            computer.addViewer(serverPlayer);
        }
        return InteractionResult.CONSUME;
    }

    @Nullable
    private static BlockPos findComputer(Level level, BlockPos monitorPos) {
        for (Direction direction : Direction.values()) {
            BlockPos neighbor = monitorPos.relative(direction);
            if (level.getBlockEntity(neighbor) instanceof ComputerCaseBlockEntity) {
                return neighbor;
            }
        }
        return null;
    }
}
