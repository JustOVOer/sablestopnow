package com.ovo.sablestopnow.compat.computercraft;

import com.ovo.sablestopnow.terminal.ControlTerminalBlockEntity;
import com.ovo.sablestopnow.terminal.ModTerminal;
import com.ovo.sablestopnow.terminal.TerminalHooks;
import dan200.computercraft.api.peripheral.IPeripheral;
import dan200.computercraft.api.peripheral.PeripheralCapability;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * CC 集成入口。**只有 CC 已加载时才会加载这个类**（见主类的 ModList 判断）。
 *
 * <p>方块实体本身不认识 {@code dan200.*}：外设对象缓存放在这里，
 * 这样无 CC 环境不会因为类加载/常量池解析而崩溃。
 */
public final class CCIntegration {

    private static final Map<ControlTerminalBlockEntity, ControlTerminalPeripheral> PERIPHERALS =
            new WeakHashMap<>();

    private CCIntegration() {
    }

    public static void register(final IEventBus modBus) {
        modBus.addListener(CCIntegration::registerCapabilities);
        TerminalHooks.register(CCIntegration::tick);
        TerminalHooks.registerRemoved(CCIntegration::removed);
        com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                "[terminal] ComputerCraft detected: peripheral capability enabled");
    }

    private static void registerCapabilities(final RegisterCapabilitiesEvent event) {
        event.registerBlockEntity(PeripheralCapability.get(),
                ModTerminal.BLOCK_ENTITY.get(),
                (be, side) -> peripheral(be));
    }

    /** 同一个方块实体只对应一个外设对象（CC 可能从不同面多次查询）。 */
    public static IPeripheral peripheral(final ControlTerminalBlockEntity terminal) {
        if (terminal == null) {
            return null;
        }
        synchronized (PERIPHERALS) {
            return PERIPHERALS.computeIfAbsent(terminal, ControlTerminalPeripheral::new);
        }
    }

    private static void removed(final ControlTerminalBlockEntity terminal) {
        synchronized (PERIPHERALS) {
            PERIPHERALS.remove(terminal);
        }
    }

    private static void tick(final ControlTerminalBlockEntity terminal) {
        final ControlTerminalPeripheral peripheral;
        synchronized (PERIPHERALS) {
            peripheral = PERIPHERALS.get(terminal);
        }
        if (peripheral != null) {
            peripheral.tick();
        }
    }
}
