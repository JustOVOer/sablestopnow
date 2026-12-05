package com.ovo.sablestopnow.terminal;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import org.jetbrains.annotations.Nullable;

/**
 * 控制终端方块：右键自动绑定最近的 Sable body / 文字屏幕，Shift 右键清空。
 *
 * <p>它本身不实现 CC 接口；外设能力只在 CC 存在时由
 * {@code compat.computercraft.CCIntegration} 注册。
 */
public class ControlTerminalBlock extends BaseEntityBlock {

    public static final MapCodec<ControlTerminalBlock> CODEC =
            simpleCodec(ControlTerminalBlock::new);

    public ControlTerminalBlock(final Properties properties) {
        super(properties);
    }

    @Override
    protected MapCodec<? extends BaseEntityBlock> codec() {
        return CODEC;
    }

    @Override
    protected RenderShape getRenderShape(final BlockState state) {
        return RenderShape.MODEL;
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(final BlockPos pos, final BlockState state) {
        return new ControlTerminalBlockEntity(pos, state);
    }

    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(
            final Level level, final BlockState state, final BlockEntityType<T> type) {
        if (level.isClientSide) {
            return null;
        }
        return (lvl, pos, st, be) -> {
            if (be instanceof final ControlTerminalBlockEntity terminal) {
                terminal.tick();
            }
        };
    }

    @Override
    protected InteractionResult useWithoutItem(final BlockState state, final Level level,
                                               final BlockPos pos, final Player player,
                                               final BlockHitResult hit) {
        if (level.isClientSide) {
            return InteractionResult.SUCCESS;
        }
        if (!(level instanceof final ServerLevel serverLevel)
                || !(player instanceof final ServerPlayer serverPlayer)
                || !(level.getBlockEntity(pos) instanceof final ControlTerminalBlockEntity terminal)) {
            return InteractionResult.PASS;
        }
        terminal.setOwnerIfAbsent(serverPlayer.getUUID());

        if (player.isShiftKeyDown()) {
            terminal.clearBindings();
            serverPlayer.displayClientMessage(
                    Component.translatable("terminal.sablestopnow.cleared"), false);
            return InteractionResult.SUCCESS;
        }

        boolean changed = false;
        if (terminal.body() == null) {
            changed |= terminal.bindToContainingSubLevel(serverLevel);
        }
        if (terminal.body() == null) {
            changed |= terminal.bindNearestBody(serverLevel);
            if (terminal.body() == null) {
                serverPlayer.displayClientMessage(
                        Component.translatable("terminal.sablestopnow.no_body"), false);
                return InteractionResult.SUCCESS;
            }
        }
        if (terminal.screenId() == null) {
            changed |= terminal.bindNearestScreen(serverLevel);
        }
        if (terminal.screenId() == null) {
            serverPlayer.displayClientMessage(
                    Component.translatable("terminal.sablestopnow.no_screen"), false);
        } else if (changed) {
            serverPlayer.displayClientMessage(
                    Component.translatable("terminal.sablestopnow.bound",
                            terminal.shortBody(), terminal.shortScreen()), false);
        } else {
            serverPlayer.displayClientMessage(
                    Component.translatable("terminal.sablestopnow.status",
                            terminal.shortBody(), terminal.shortScreen()), false);
        }
        return InteractionResult.SUCCESS;
    }
}
