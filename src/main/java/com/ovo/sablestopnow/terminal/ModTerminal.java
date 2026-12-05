package com.ovo.sablestopnow.terminal;

import com.ovo.sablestopnow.SablestopNow;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * 控制终端（CC 可选外设）的注册入口。
 *
 * <p>方块/物品/方块实体**始终注册**：没有 CC 时终端仍可放置、右键绑定、
 * 保存画布；只是不会注册 {@code PeripheralCapability}。
 */
public final class ModTerminal {

    public static final DeferredRegister<Block> BLOCKS =
            DeferredRegister.create(Registries.BLOCK, SablestopNow.MOD_ID);
    public static final DeferredRegister<Item> ITEMS =
            DeferredRegister.create(Registries.ITEM, SablestopNow.MOD_ID);
    public static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES =
            DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, SablestopNow.MOD_ID);

    public static final DeferredHolder<Block, ControlTerminalBlock> BLOCK =
            BLOCKS.register("control_terminal", () -> new ControlTerminalBlock(
                    BlockBehaviour.Properties.of()
                            .mapColor(MapColor.METAL)
                            .strength(2.0F, 6.0F)
                            .requiresCorrectToolForDrops()
                            .sound(SoundType.METAL)));

    public static final DeferredHolder<Item, BlockItem> ITEM =
            ITEMS.register("control_terminal",
                    () -> new BlockItem(BLOCK.get(), new Item.Properties().stacksTo(1)));

    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<ControlTerminalBlockEntity>>
            BLOCK_ENTITY = BLOCK_ENTITIES.register("control_terminal",
                    () -> BlockEntityType.Builder
                            .of(ControlTerminalBlockEntity::new, BLOCK.get())
                            .build(null));

    private ModTerminal() {
    }

    public static void register(final IEventBus modBus) {
        BLOCKS.register(modBus);
        ITEMS.register(modBus);
        BLOCK_ENTITIES.register(modBus);
        modBus.addListener(ModTerminal::addCreative);
        SablestopNow.LOGGER.info("[terminal] control_terminal registered (CC optional)");
    }

    private static void addCreative(final BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey() == CreativeModeTabs.REDSTONE_BLOCKS) {
            event.accept(ITEM.get());
        }
    }
}
