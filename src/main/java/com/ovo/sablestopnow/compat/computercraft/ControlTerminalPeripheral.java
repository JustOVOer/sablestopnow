package com.ovo.sablestopnow.compat.computercraft;

import com.ovo.sablestopnow.anim.Animation;
import com.ovo.sablestopnow.anim.AnimationData;
import com.ovo.sablestopnow.anim.AnimationEasing;
import com.ovo.sablestopnow.anim.AnimationInput;
import com.ovo.sablestopnow.anim.AnimationMode;
import com.ovo.sablestopnow.anim.AnimationPose;
import com.ovo.sablestopnow.anim.AnimationNetworking;
import com.ovo.sablestopnow.anim.AnimationRuntime;
import com.ovo.sablestopnow.anim.AnimationService;
import com.ovo.sablestopnow.sketch.Screen;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidData;
import com.ovo.sablestopnow.terminal.ControlTerminalBlockEntity;
import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.peripheral.AttachedComputerSet;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dan200.computercraft.api.peripheral.IPeripheral;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 控制终端的唯一外设：动画 + 自绘画布。
 *
 * <p>所有方法都标注 {@code mainThread = true}，因为要读服务端世界、动画运行期和
 * {@link SolidData}。返回值只用 CC 能转换的 Map/List/String/数字/布尔。
 */
public final class ControlTerminalPeripheral implements IPeripheral {

    private static final double MAX_RANGE = 64.0;

    private final ControlTerminalBlockEntity terminal;
    private final AttachedComputerSet computers = new AttachedComputerSet();

    private final Map<UUID, AnimSnapshot> lastStates = new LinkedHashMap<>();
    private UUID lastBody;
    private UUID lastScreen;

    public ControlTerminalPeripheral(final ControlTerminalBlockEntity terminal) {
        this.terminal = terminal;
    }

    @Override
    public String getType() {
        return "sable_terminal";
    }

    @Override
    public Set<String> getAdditionalTypes() {
        return Set.of("anim_terminal");
    }

    @Override
    public void attach(final IComputerAccess computer) {
        computers.add(computer);
        computer.queueEvent("anim_attach", str(terminal.body()), str(terminal.screenId()));
    }

    @Override
    public void detach(final IComputerAccess computer) {
        computers.remove(computer);
    }

    @Override
    public boolean equals(@Nullable final IPeripheral other) {
        return other instanceof final ControlTerminalPeripheral p && p.terminal == terminal;
    }

    // ================================================================
    // 状态 / 绑定
    // ================================================================

    @LuaFunction(mainThread = true)
    public final Map<String, Object> status() {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("body", str(terminal.body()));
        out.put("screen", str(terminal.screenId()));
        out.put("bound", terminal.body() != null);
        out.put("owner", str(terminal.owner()));
        return out;
    }

    @LuaFunction(mainThread = true)
    public final List<Map<String, Object>> listBodies() {
        final ServerLevel level = terminal.serverLevel();
        final List<Map<String, Object>> out = new ArrayList<>();
        if (level == null
                || !(SubLevelContainer.getContainer(level) instanceof final ServerSubLevelContainer container)) {
            return out;
        }
        final Vec3 center = Vec3.atCenterOf(terminal.getBlockPos());
        for (final ServerSubLevel sub : container.getAllSubLevels()) {
            if (sub == null || sub.isRemoved() || sub.logicalPose() == null) {
                continue;
            }
            final var p = sub.logicalPose().position();
            final Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", sub.getUniqueId().toString());
            row.put("name", shortId(sub.getUniqueId()));
            row.put("distance", Math.sqrt(center.distanceToSqr(p.x(), p.y(), p.z())));
            out.add(row);
        }
        out.sort((a, b) -> Double.compare(
                ((Number) a.get("distance")).doubleValue(),
                ((Number) b.get("distance")).doubleValue()));
        return out;
    }

    @LuaFunction(mainThread = true)
    public final boolean bindBody(final String idOrNearest) {
        final ServerLevel level = terminal.serverLevel();
        if (level == null) {
            return false;
        }
        if (idOrNearest != null && "nearest".equalsIgnoreCase(idOrNearest.trim())) {
            final boolean ok = terminal.bindNearestBody(level);
            if (ok) {
                onBindingChanged();
            }
            return ok;
        }
        final UUID id = parseUuid(idOrNearest);
        if (id == null || AnimationService.bodyOf(level, id) == null) {
            return false;
        }
        terminal.bindBody(id);
        onBindingChanged();
        return true;
    }

    @LuaFunction(mainThread = true)
    public final String getBody() {
        return terminal.body() == null ? null : terminal.body().toString();
    }

    @LuaFunction(mainThread = true)
    public final List<Map<String, Object>> listScreens() {
        final ServerLevel level = terminal.serverLevel();
        final List<Map<String, Object>> out = new ArrayList<>();
        if (level == null || !ensureBody()) {
            return out;
        }
        final UUID body = terminal.body();
        for (final Solid solid : SolidData.get(level).ofBody(body)) {
            final Solid.Shape.Text text = solid.textShape();
            if (text == null) {
                continue;
            }
            final Screen screen = text.screen();
            final Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", solid.id().toString());
            row.put("index", solid.index());
            row.put("name", text.ccNameOrDefault(solid.index()));
            row.put("ccName", text.ccNameOrDefault(solid.index()));
            row.put("width", text.w());
            row.put("height", text.h());
            row.put("canvasWidth", screen == null
                    ? Screen.widthFor(text.w(), text.h()) : screen.width());
            row.put("canvasHeight", screen == null
                    ? Screen.DEFAULT_HEIGHT : screen.height());
            row.put("bound", solid.id().equals(terminal.screenId()));
            out.add(row);
        }
        out.sort((a, b) -> Integer.compare((Integer) a.get("index"), (Integer) b.get("index")));
        return out;
    }

    @LuaFunction(mainThread = true)
    public final boolean bindScreen(final String idNearestOrIndex) {
        final ServerLevel level = terminal.serverLevel();
        if (level == null || !ensureBody()) {
            return false;
        }
        if (idNearestOrIndex != null && "nearest".equalsIgnoreCase(idNearestOrIndex.trim())) {
            final boolean ok = terminal.bindNearestScreen(level);
            if (ok) {
                onBindingChanged();
            }
            return ok;
        }
        UUID id = parseUuid(idNearestOrIndex);
        if (id == null) {
            id = screenIdByIndex(level, idNearestOrIndex);
        }
        if (id == null) {
            id = screenIdByName(level, idNearestOrIndex);
        }
        // 名字是跨 body 唯一的，按名字找到文字后允许把终端 body 校正到文字所在结构。
        // 这对“终端/电脑都在结构上，但 body 自动绑定到了另一个 plot”的情况是必要的。
        if (id != null) {
            final Solid target = SolidData.get(level).all().get(id);
            if (target != null && target.textShape() != null
                    && !target.body().equals(terminal.body())) {
                com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                        "[terminal] bind screen re-target body {} -> {}",
                        terminal.shortBody(), target.body().toString().substring(0, 8));
                terminal.bindBody(target.body());
            }
        }
        if (id == null || !terminal.bindScreen(id)) {
            com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                    "[terminal] bind screen failed key={} body={} resolved={}",
                    idNearestOrIndex, terminal.shortBody(),
                    id == null ? "none" : id.toString().substring(0, 8));
            return false;
        }
        onBindingChanged();
        return true;
    }

    @LuaFunction(mainThread = true)
    public final String getScreen() {
        return terminal.screenId() == null ? null : terminal.screenId().toString();
    }

    // ================================================================
    // 动画
    // ================================================================

    @LuaFunction(mainThread = true)
    public final List<Map<String, Object>> listAnimations() {
        final ServerLevel level = terminal.serverLevel();
        final List<Map<String, Object>> out = new ArrayList<>();
        if (level == null || !ensureBody()) {
            return out;
        }
        for (final Animation animation : AnimationData.get(level).ofBody(terminal.body())) {
            final AnimationRuntime runtime = AnimationService.runtime(level, animation.id());
            out.add(animationMap(animation, runtime));
        }
        return out;
    }

    @LuaFunction(mainThread = true)
    public final Map<String, Object> getState(final String idOrName) {
        final Animation animation = resolveAnimation(idOrName);
        if (animation == null) {
            return null;
        }
        final ServerLevel level = terminal.serverLevel();
        if (level == null) {
            return null;
        }
        return animationMap(animation, AnimationService.runtime(level, animation.id()));
    }

    /**
     * 只返回布尔值，避免 Lua 里 `if not term.getState(...)` 把 table 当 true。
     * 脉冲动画结束后返回 false。
     */
    @LuaFunction(value = {"isRunning", "isAnimRunning"}, mainThread = true)
    public final boolean isRunning(final String idOrName) {
        final Animation animation = resolveAnimation(idOrName);
        final ServerLevel level = terminal.serverLevel();
        if (animation == null || level == null) {
            return false;
        }
        final AnimationRuntime runtime = AnimationService.runtime(level, animation.id());
        return runtime != null && runtime.running();
    }

    @LuaFunction(mainThread = true)
    public final int getOutput(final String idOrName) {
        final Animation animation = resolveAnimation(idOrName);
        final ServerLevel level = terminal.serverLevel();
        if (animation == null || level == null) {
            return 0;
        }
        final AnimationRuntime runtime = AnimationService.runtime(level, animation.id());
        return runtime == null ? 0 : runtime.output();
    }

    @LuaFunction(mainThread = true)
    public final boolean pulse(final String idOrName) {
        return manualAction(idOrName, AnimationMode.PULSE);
    }

    @LuaFunction(mainThread = true)
    public final boolean toggle(final String idOrName) {
        return manualAction(idOrName, AnimationMode.TOGGLE);
    }

    @LuaFunction(mainThread = true)
    public final boolean setAnalog(final String idOrName, final int value15) {
        final Animation animation = resolveAnimation(idOrName);
        final ServerLevel level = terminal.serverLevel();
        if (animation == null || level == null
                || animation.input() != AnimationInput.MANUAL
                || animation.mode() != AnimationMode.ANALOG
                || !inRange(level, animation)) {
            return false;
        }
        final AnimationRuntime runtime = AnimationService.runtime(level, animation.id());
        if (runtime == null) {
            return false;
        }
        runtime.manualAnalog(Math.max(0, Math.min(15, value15)) / 15.0);
        AnimationNetworking.broadcastState(level, animation, runtime);
        return true;
    }

    @LuaFunction(mainThread = true)
    public final boolean setState(final String idOrName, final int state) {
        final Animation animation = resolveAnimation(idOrName);
        final ServerLevel level = terminal.serverLevel();
        if (animation == null || level == null
                || animation.input() != AnimationInput.MANUAL
                || !inRange(level, animation)) {
            return false;
        }
        final AnimationRuntime runtime = AnimationService.runtime(level, animation.id());
        if (runtime == null) {
            return false;
        }
        final boolean target2 = state != 0;
        final long now = level.getGameTime();
        switch (animation.mode()) {
            case ANALOG -> runtime.manualAnalog(target2 ? 1.0 : 0.0);
            case PULSE -> {
                if (!target2) {
                    return true;
                }
                runtime.manualPulse(now);
            }
            case TOGGLE -> {
                final double target = runtime.phase() == AnimationRuntime.Phase.IDLE
                        ? runtime.t() : runtime.toT();
                if (target2 != (target >= 0.5)) {
                    runtime.manualToggle(now);
                }
            }
            case CC -> {
                return false;
            }
        }
        AnimationNetworking.broadcastState(level, animation, runtime);
        return true;
    }

    /**
     * CC 任意模式：设置目标旋转/位置，并按单步时长与缓动过渡。
     *
     * <p>旋转/位置坐标与普通动画的状态2 完全一致：
     * 旋转单位是度（先 X 再 Y 再 Z），位置是 plot 局部空间里沿动画坐标系 F 的平移。
     *
     * @param rx,ry,rz 目标旋转（度）
     * @param tx,ty,tz 目标位置（plot 局部）
     * @param time     单步时长（秒；0 = 立即）
     * @param easing   linear / ease_in / ease_out / ease_in_out / smoothstep
     */
    @LuaFunction(value = {"setPose", "ccPose", "movePose"}, mainThread = true)
    public final boolean setPose(final String idOrName,
                                 final double rx, final double ry, final double rz,
                                 final double tx, final double ty, final double tz,
                                 final Optional<Double> time,
                                 final Optional<String> easing) {
        final Animation animation = resolveAnimation(idOrName);
        final ServerLevel level = terminal.serverLevel();
        if (animation == null || level == null
                || animation.mode() != AnimationMode.CC
                || !inRange(level, animation)) {
            return false;
        }
        final AnimationRuntime runtime = AnimationService.runtime(level, animation.id());
        if (runtime == null) {
            return false;
        }
        final double seconds = time.orElse(0.5);
        runtime.manualCcPose(new AnimationPose(rx, ry, rz, tx, ty, tz),
                seconds, AnimationEasing.fromId(easing.orElse("linear")),
                level.getGameTime());
        AnimationNetworking.broadcastState(level, animation, runtime);
        return true;
    }

    @LuaFunction(mainThread = true)
    public final Map<String, Object> getPose(final String idOrName) {
        final Animation animation = resolveAnimation(idOrName);
        final ServerLevel level = terminal.serverLevel();
        if (animation == null || level == null) {
            return null;
        }
        final AnimationRuntime runtime = AnimationService.runtime(level, animation.id());
        final AnimationPose pose = runtime == null ? AnimationPose.ZERO : runtime.pose();
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", animation.ccNameOrDefault());
        out.put("mode", animation.mode().id());
        out.put("rx", pose.rx());
        out.put("ry", pose.ry());
        out.put("rz", pose.rz());
        out.put("tx", pose.tx());
        out.put("ty", pose.ty());
        out.put("tz", pose.tz());
        out.put("moving", runtime != null && runtime.poseMoving());
        out.put("easing", runtime == null
                ? AnimationEasing.LINEAR.id() : runtime.easing().id());
        return out;
    }

    /** 事件推送：只在 attach 的电脑存在时做，不进入每 tick 的网络包。 */
    public void tick() {
        if (!computers.hasComputers()) {
            return;
        }
        final ServerLevel level = terminal.serverLevel();
        if (level == null) {
            return;
        }
        if (!same(lastBody, terminal.body()) || !same(lastScreen, terminal.screenId())) {
            lastBody = terminal.body();
            lastScreen = terminal.screenId();
            lastStates.clear();
            computers.queueEvent("anim_attach", str(lastBody), str(lastScreen));
        }
        if (terminal.body() == null) {
            lastStates.clear();
            return;
        }
        final List<Animation> animations = AnimationData.get(level).ofBody(terminal.body());
        final Set<UUID> alive = new java.util.HashSet<>();
        for (final Animation animation : animations) {
            final AnimationRuntime runtime = AnimationService.runtime(level, animation.id());
            if (runtime == null) {
                continue;
            }
            alive.add(animation.id());
            final AnimSnapshot next = new AnimSnapshot(runtime.t(), runtime.output(), runtime.running());
            final AnimSnapshot previous = lastStates.get(animation.id());
            if (previous == null || previous.differs(next)) {
                lastStates.put(animation.id(), next);
                computers.queueEvent("anim_state", animation.id().toString(),
                        next.t(), next.output(), next.running());
            }
        }
        lastStates.keySet().removeIf(id -> !alive.contains(id));
    }

    // ================================================================
    // 画布
    // ================================================================

    @LuaFunction(mainThread = true)
    public final Map<String, Object> getSize() {
        final Screen screen = ensureScreen();
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("width", screen == null ? 0 : screen.width());
        out.put("height", screen == null ? 0 : screen.height());
        com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                "[terminal] getSize body={} screen={} -> {}x{}",
                terminal.shortBody(), terminal.shortScreen(),
                screen == null ? 0 : screen.width(),
                screen == null ? 0 : screen.height());
        return out;
    }

    @LuaFunction(mainThread = true)
    public final boolean clear(final Optional<Double> argb) {
        final Screen screen = ensureScreen();
        if (screen == null) {
            return false;
        }
        final int background = color(argb.orElse((double) Screen.DEFAULT_BACKGROUND));
        // 0 = 明确透明（默认）；非 0 的 0xRRGGBB 自动补 alpha。
        terminal.setScreen(screen.cleared(background == 0
                ? 0 : Screen.normalizeArgb(background)));
        return true;
    }

    @LuaFunction(mainThread = true)
    public final boolean setBackground(final double argb) {
        final Screen screen = ensureScreen();
        if (screen == null) {
            return false;
        }
        final int background = color(argb);
        terminal.setScreen(screen.withBackground(background == 0
                ? 0 : Screen.normalizeArgb(background)));
        return true;
    }

    @LuaFunction(value = {"drawText", "text"}, mainThread = true)
    public final boolean drawText(final double x, final double y, final String text,
                                  final double argb, final Optional<Double> size,
                                  final Optional<Boolean> vertical) {
        final Screen screen = ensureScreen();
        // CC 的 Lua 字符串是字节串，getString() 常按 ISO-8859-1 交给 Java；
        // 直接画会把 UTF-8 中文显示成“æŸ³å·ž”。这里还原成 UTF-8。
        final String decoded = decodeCcText(text);
        if (screen == null || decoded == null || decoded.isEmpty()) {
            return false;
        }
        final Screen.TextOp op = new Screen.TextOp(x, y, decoded, color(argb),
                size.orElse(8.0), vertical.orElse(false));
        return append(screen, op);
    }

    @LuaFunction(value = {"drawRect", "rect"}, mainThread = true)
    public final boolean drawRect(final double x, final double y, final double w,
                                  final double h, final double argb,
                                  final Optional<String> mode) {
        final Screen screen = ensureScreen();
        if (screen == null) {
            return false;
        }
        return append(screen, new Screen.RectOp(x, y, w, h, color(argb),
                Screen.Mode.fromId(mode.orElse("over"))));
    }

    @LuaFunction(value = {"drawPoint", "point"}, mainThread = true)
    public final boolean drawPoint(final double x, final double y, final double argb,
                                   final Optional<Double> size,
                                   final Optional<String> mode) {
        final Screen screen = ensureScreen();
        if (screen == null) {
            return false;
        }
        return append(screen, new Screen.PointOp(x, y, size.orElse(1.0),
                color(argb), Screen.Mode.fromId(mode.orElse("over"))));
    }

    @LuaFunction(value = {"drawLine", "line"}, mainThread = true)
    public final boolean drawLine(final double x1, final double y1,
                                  final double x2, final double y2,
                                  final double argb, final Optional<Double> thickness,
                                  final Optional<String> mode) {
        final Screen screen = ensureScreen();
        if (screen == null) {
            return false;
        }
        return append(screen, new Screen.LineOp(x1, y1, x2, y2, color(argb),
                thickness.orElse(1.0), Screen.Mode.fromId(mode.orElse("over"))));
    }

    @LuaFunction(mainThread = true)
    public final boolean flush() {
        final ServerLevel level = terminal.serverLevel();
        final boolean ok = level != null && terminal.flushScreen(level);
        com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                "[terminal] lua flush screen={} ops={} ok={}",
                terminal.shortScreen(),
                terminal.screen() == null ? -1 : terminal.screen().ops().size(), ok);
        return ok;
    }

    /**
     * **一次 Lua 调用提交整帧**。
     *
     * <p>CC 的每个 {@code @LuaFunction(mainThread=true)} 都要排到服务器线程执行，
     * 逐条 draw 的往返成本约 0.05s/次。这里把整帧命令压成一个表，服务器线程里
     * 只构建一次 {@link Screen}、只 flush/广播一次。
     *
     * <p>表元素也是数组；命令：
     * <pre>
     * {"clear", [bg]}
     * {"background", bg}
     * {"text", x, y, text, argb [, size [, vertical]]}
     * {"rect", x, y, w, h, argb [, mode]}
     * {"point", x, y, argb [, size [, mode]]}
     * {"line", x1, y1, x2, y2, argb [, thickness [, mode]]}
     * {"pulse"|"toggle", idOrName}
     * {"analog", idOrName, 0..15}
     * {"state", idOrName, 0|1}
     * </pre>
     * `submit` 是**整帧替换**；增量绘制仍可用 drawText/rect/...。
     */
    @LuaFunction(mainThread = true)
    public final Map<String, Object> submit(final IArguments args) throws LuaException {
        final Map<String, Object> out = new LinkedHashMap<>();
        final Screen screen = ensureScreen();
        if (args.count() < 1) {
            out.put("ok", false);
            out.put("error", "missing command table");
            return out;
        }
        final Map<?, ?> commands = args.getTable(0);
        final List<Screen.Op> ops = new ArrayList<>();
        int width = screen == null ? 64 : screen.width();
        int height = screen == null ? Screen.DEFAULT_HEIGHT : screen.height();
        int background = screen == null ? 0 : screen.backgroundArgb();
        int applied = 0;
        int animations = 0;
        int skipped = 0;
        boolean screenChanged = false;

        for (final Object raw : sortedValues(commands)) {
            if (!(raw instanceof final Map<?, ?> command)) {
                skipped++;
                continue;
            }
            final List<Object> a = sortedValues(command);
            if (a.isEmpty() || !(a.get(0) instanceof final String name)) {
                skipped++;
                continue;
            }
            switch (name.toLowerCase(Locale.ROOT)) {
                case "clear" -> {
                    ops.clear();
                    final int bg = a.size() > 1 ? colorArg(a, 1, 0) : 0;
                    background = bg == 0 ? 0 : Screen.normalizeArgb(bg);
                    screenChanged = true;
                    applied++;
                }
                case "background", "bg" -> {
                    final int bg = colorArg(a, 1, background);
                    background = bg == 0 ? 0 : Screen.normalizeArgb(bg);
                    screenChanged = true;
                    applied++;
                }
                case "text" -> {
                    if (screen == null || a.size() < 5) {
                        skipped++;
                        continue;
                    }
                    final String text = textArg(a, 3);
                    if (text.isEmpty()) {
                        skipped++;
                        continue;
                    }
                    ops.add(new Screen.TextOp(num(a, 1, 0), num(a, 2, 0), text,
                            colorArg(a, 4, 0xFFFFFFFF),
                            a.size() > 5 ? num(a, 5, 8) : 8.0,
                            a.size() > 6 && bool(a, 6, false)));
                    screenChanged = true;
                    applied++;
                }
                case "rect" -> {
                    if (screen == null || a.size() < 6) {
                        skipped++;
                        continue;
                    }
                    ops.add(new Screen.RectOp(num(a, 1, 0), num(a, 2, 0),
                            num(a, 3, 0), num(a, 4, 0), colorArg(a, 5, 0xFFFFFFFF),
                            Screen.Mode.fromId(a.size() > 6 ? str(a, 6, "over") : "over")));
                    screenChanged = true;
                    applied++;
                }
                case "point" -> {
                    if (screen == null || a.size() < 4) {
                        skipped++;
                        continue;
                    }
                    ops.add(new Screen.PointOp(num(a, 1, 0), num(a, 2, 0),
                            a.size() > 4 ? num(a, 4, 1) : 1.0,
                            colorArg(a, 3, 0xFFFFFFFF),
                            Screen.Mode.fromId(a.size() > 5 ? str(a, 5, "over") : "over")));
                    screenChanged = true;
                    applied++;
                }
                case "line" -> {
                    if (screen == null || a.size() < 6) {
                        skipped++;
                        continue;
                    }
                    ops.add(new Screen.LineOp(num(a, 1, 0), num(a, 2, 0),
                            num(a, 3, 0), num(a, 4, 0), colorArg(a, 5, 0xFFFFFFFF),
                            a.size() > 6 ? num(a, 6, 1) : 1.0,
                            Screen.Mode.fromId(a.size() > 7 ? str(a, 7, "over") : "over")));
                    screenChanged = true;
                    applied++;
                }
                case "pulse" -> {
                    if (a.size() >= 2 && manualAction(str(a, 1, ""), AnimationMode.PULSE)) {
                        animations++;
                    } else {
                        skipped++;
                    }
                }
                case "toggle" -> {
                    if (a.size() >= 2 && manualAction(str(a, 1, ""), AnimationMode.TOGGLE)) {
                        animations++;
                    } else {
                        skipped++;
                    }
                }
                case "analog" -> {
                    if (a.size() >= 3 && setAnalog(str(a, 1, ""), (int) num(a, 2, 0))) {
                        animations++;
                    } else {
                        skipped++;
                    }
                }
                case "state" -> {
                    if (a.size() >= 3 && setState(str(a, 1, ""), (int) num(a, 2, 0))) {
                        animations++;
                    } else {
                        skipped++;
                    }
                }
                case "pose" -> {
                    if (a.size() >= 8 && setPose(str(a, 1, ""),
                            num(a, 2, 0), num(a, 3, 0), num(a, 4, 0),
                            num(a, 5, 0), num(a, 6, 0), num(a, 7, 0),
                            a.size() > 8 ? Optional.of(num(a, 8, 0.5)) : Optional.empty(),
                            a.size() > 9 ? Optional.of(str(a, 9, "linear")) : Optional.empty())) {
                        animations++;
                    } else {
                        skipped++;
                    }
                }
                default -> skipped++;
            }
        }

        boolean flushed = false;
        if (screen != null && screenChanged) {
            terminal.setScreen(new Screen(width, height, background, ops));
            final ServerLevel level = terminal.serverLevel();
            flushed = level != null && terminal.flushScreen(level);
        }
        out.put("ok", screenChanged || animations > 0);
        out.put("ops", ops.size());
        out.put("applied", applied);
        out.put("animations", animations);
        out.put("skipped", skipped);
        out.put("flushed", flushed);
        out.put("width", width);
        out.put("height", height);
        out.put("body", str(terminal.body()));
        out.put("screen", str(terminal.screenId()));
        return out;
    }

    private static List<Object> sortedValues(final Map<?, ?> map) {
        final List<Map.Entry<?, ?>> entries = new ArrayList<>(map.entrySet());
        entries.sort(Comparator.comparingDouble(e -> keyNumber(e.getKey())));
        final List<Object> out = new ArrayList<>(entries.size());
        for (final Map.Entry<?, ?> entry : entries) {
            out.add(entry.getValue());
        }
        return out;
    }

    private static double keyNumber(final Object key) {
        return key instanceof final Number n ? n.doubleValue() : 0.0;
    }

    private static double num(final List<Object> args, final int index, final double fallback) {
        return args.size() > index && args.get(index) instanceof final Number n
                ? n.doubleValue() : fallback;
    }

    private static int colorArg(final List<Object> args, final int index, final int fallback) {
        return args.size() > index && args.get(index) instanceof final Number n
                ? color(n.doubleValue()) : fallback;
    }

    private static boolean bool(final List<Object> args, final int index, final boolean fallback) {
        return args.size() > index && args.get(index) instanceof final Boolean b ? b : fallback;
    }

    private static String textArg(final List<Object> args, final int index) {
        return args.size() > index && args.get(index) instanceof final String s
                ? decodeCcText(s) : "";
    }

    private static String str(final List<Object> args, final int index, final String fallback) {
        return args.size() > index && args.get(index) instanceof final String s ? s : fallback;
    }

    // ================================================================
    // 内部
    // ================================================================

    private boolean append(final Screen screen, final Screen.Op op) {
        if (!screen.canAppend()) {
            return false;
        }
        terminal.setScreen(screen.append(op));
        return true;
    }

    private Screen ensureScreen() {
        if (terminal.screenId() != null) {
            if (terminal.screen() != null) {
                return terminal.screen();
            }
            final ServerLevel level = terminal.serverLevel();
            if (level != null) {
                terminal.bindScreen(terminal.screenId());
                if (terminal.screen() != null) {
                    return terminal.screen();
                }
            }
        }
        final ServerLevel level = terminal.serverLevel();
        if (level == null || !ensureBody()) {
            return null;
        }
        if (terminal.bindNearestScreen(level)) {
            onBindingChanged();
            return terminal.screen();
        }
        return null;
    }

    private boolean ensureBody() {
        if (terminal.body() != null) {
            return true;
        }
        final ServerLevel level = terminal.serverLevel();
        if (level == null) {
            return false;
        }
        // 先认“终端所在的子结构”，再退回到最近结构；避免 world 里最近结构误绑。
        if (terminal.bindToContainingSubLevel(level)) {
            onBindingChanged();
            return true;
        }
        final boolean ok = terminal.bindNearestBody(level);
        if (ok) {
            onBindingChanged();
        }
        return ok;
    }

    private boolean manualAction(final String idOrName, final AnimationMode expected) {
        final Animation animation = resolveAnimation(idOrName);
        final ServerLevel level = terminal.serverLevel();
        if (animation == null || level == null
                || animation.input() != AnimationInput.MANUAL
                || animation.mode() != expected
                || !inRange(level, animation)) {
            return false;
        }
        final AnimationRuntime runtime = AnimationService.runtime(level, animation.id());
        if (runtime == null) {
            return false;
        }
        final long now = level.getGameTime();
        if (expected == AnimationMode.PULSE) {
            runtime.manualPulse(now);
        } else if (expected == AnimationMode.TOGGLE) {
            runtime.manualToggle(now);
        } else {
            return false;
        }
        AnimationNetworking.broadcastState(level, animation, runtime);
        return true;
    }

    private boolean inRange(final ServerLevel level, final Animation animation) {
        final ServerSubLevel sub = AnimationService.bodyOf(level, animation.body());
        if (sub == null || sub.logicalPose() == null) {
            return false;
        }
        final Vec3 center = Vec3.atCenterOf(terminal.getBlockPos());
        // 终端在结构上时两边都是 plot 坐标；终端在世界时动画枢轴要过 logicalPose。
        // 取两种空间的较小距离，避免“终端在结构上 ⇒ 永远超距”拒绝所有动画调用。
        final double dLocal = center.distanceToSqr(animation.px(), animation.py(), animation.pz());
        final Vec3 pivot = sub.logicalPose().transformPosition(
                new Vec3(animation.px(), animation.py(), animation.pz()));
        final double dWorld = center.distanceToSqr(pivot);
        return Math.min(dLocal, dWorld) <= MAX_RANGE * MAX_RANGE;
    }

    @Nullable
    private Animation resolveAnimation(final String idOrName) {
        final ServerLevel level = terminal.serverLevel();
        if (level == null || idOrName == null || !ensureBody()) {
            return null;
        }
        final AnimationData data = AnimationData.get(level);
        final UUID id = parseUuid(idOrName);
        if (id != null) {
            final Animation animation = data.byId(id);
            return animation != null && animation.body().equals(terminal.body()) ? animation : null;
        }
        final String key = idOrName.trim().toLowerCase(Locale.ROOT);
        for (final Animation animation : data.ofBody(terminal.body())) {
            final int no = animation.nameNo();
            if (key.equals(animation.ccNameOrDefault().toLowerCase(Locale.ROOT))
                    || key.equals(String.valueOf(no))
                    || key.equals("anim_" + no)
                    || key.equals("animation_" + no)
                    || key.equals("动画 " + no)
                    || key.equals("动画" + no)) {
                return animation;
            }
        }
        return null;
    }

    private Map<String, Object> animationMap(final Animation animation,
                                             final AnimationRuntime runtime) {
        final Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", animation.id().toString());
        row.put("name", animation.ccNameOrDefault());
        row.put("ccName", animation.ccNameOrDefault());
        row.put("displayName", "动画 " + animation.nameNo());
        row.put("no", animation.nameNo());
        row.put("mode", animation.mode().id());
        row.put("input", animation.input().id());
        row.put("order", animation.order());
        row.put("valid", animation.valid());
        row.put("t", runtime == null ? 0.0 : runtime.t());
        final AnimationPose pose = runtime == null ? AnimationPose.ZERO : runtime.pose();
        row.put("rx", pose.rx());
        row.put("ry", pose.ry());
        row.put("rz", pose.rz());
        row.put("tx", pose.tx());
        row.put("ty", pose.ty());
        row.put("tz", pose.tz());
        row.put("poseMoving", runtime != null && runtime.poseMoving());
        row.put("easing", runtime == null
                ? AnimationEasing.LINEAR.id() : runtime.easing().id());
        row.put("output", runtime == null ? 0 : runtime.output());
        row.put("running", runtime != null && runtime.running());
        return row;
    }

    @Nullable
    private UUID screenIdByName(final ServerLevel level, final String key) {
        if (key == null) {
            return null;
        }
        final String wanted = key.trim();
        // 名字允许跨 body 查找：终端 body 可能因 Sable split/合并而暂时不对，
        // 但用户在同一个结构上按名字调用时应该仍能找到那个文字特征。
        for (final Solid solid : SolidData.get(level).all().values()) {
            final Solid.Shape.Text text = solid.textShape();
            if (text != null && text.ccNameOrDefault(solid.index()).equalsIgnoreCase(wanted)) {
                return solid.id();
            }
        }
        return null;
    }

    @Nullable
    private UUID screenIdByIndex(final ServerLevel level, final String key) {
        if (key == null) {
            return null;
        }
        final int index;
        try {
            index = Integer.parseInt(key.trim());
        } catch (final NumberFormatException e) {
            return null;
        }
        for (final Solid solid : SolidData.get(level).ofBody(terminal.body())) {
            if (solid.index() == index && solid.textShape() != null) {
                return solid.id();
            }
        }
        return null;
    }

    private void onBindingChanged() {
        lastBody = terminal.body();
        lastScreen = terminal.screenId();
        lastStates.clear();
        if (computers.hasComputers()) {
            computers.queueEvent("anim_attach", str(lastBody), str(lastScreen));
        }
    }

    private static boolean same(final UUID a, final UUID b) {
        return a == null ? b == null : a.equals(b);
    }

    /**
     * Lua 的 0xFFRRGGBB 会以 double 传入（可能超过 {@link Integer#MAX_VALUE}）；
     * 这里截成 32 位。传 RGB 时由 {@link Screen#normalizeArgb(int)} 补 alpha。
     */
    /**
     * CC 的 Lua 字符串是字节串；Java API 常按 ISO-8859-1 转成 String。
     * 若字符串全部落在 0–255，先按字节回收，再严格按 UTF-8 解码；
     * 解出非 ASCII 才采用（ASCII/Latin-1 原样保留）。
     */
    private static String decodeCcText(final String value) {
        if (value == null) {
            return null;
        }
        boolean hasNonAscii = false;
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) > 0x7F) {
                hasNonAscii = true;
                break;
            }
        }
        if (!hasNonAscii) {
            return value;
        }
        // CC 的字节串可能被当成 ISO-8859-1，也可能被当成 Windows-1252
        // （0x9F 会变成 U+0178 'Ÿ'；截图里的“æŸ³”就是这种）。
        // 两种都尝试回收字节，再严格按 UTF-8 解码。
        final String latin = tryDecodeUtf8(value, StandardCharsets.ISO_8859_1);
        if (latin != null) {
            return latin;
        }
        final String cp1252 = tryDecodeUtf8(value, Charset.forName("windows-1252"));
        return cp1252 != null ? cp1252 : value;
    }

    private static String tryDecodeUtf8(final String value, final Charset charset) {
        try {
            final ByteBuffer raw = charset.newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(CharBuffer.wrap(value));
            final String decoded = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(raw).toString();
            for (int i = 0; i < decoded.length(); i++) {
                if (decoded.charAt(i) > 0x7F) {
                    return decoded;
                }
            }
            return null;
        } catch (final CharacterCodingException e) {
            return null;
        }
    }

    private static int color(final double value) {
        if (!Double.isFinite(value)) {
            return 0xFFFFFFFF;
        }
        return (int) (long) value;
    }

    @Nullable
    private static UUID parseUuid(final String value) {
        if (value == null) {
            return null;
        }
        try {
            return UUID.fromString(value.trim());
        } catch (final IllegalArgumentException e) {
            return null;
        }
    }

    private static String str(final UUID id) {
        return id == null ? "" : id.toString();
    }

    private static String shortId(final UUID id) {
        return id.toString().substring(0, 8);
    }

    private record AnimSnapshot(double t, int output, boolean running) {
        boolean differs(final AnimSnapshot other) {
            return other == null
                    || Math.abs(this.t - other.t) > 0.02
                    || this.output != other.output
                    || this.running != other.running;
        }
    }
}
