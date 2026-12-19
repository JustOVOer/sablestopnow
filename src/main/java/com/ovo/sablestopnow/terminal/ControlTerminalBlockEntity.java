package com.ovo.sablestopnow.terminal;

import com.ovo.sablestopnow.SablestopNow;
import com.ovo.sablestopnow.anim.AnimationService;
import com.ovo.sablestopnow.network.SolidNetworking;
import com.ovo.sablestopnow.sketch.Screen;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidData;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

import java.util.Comparator;
import java.util.UUID;

/**
 * 控制终端方块实体：一个 body 绑定 + 一个屏幕绑定 + 画布工作副本。
 *
 * <p>画布改动不立即广播：CC 一次脚本可能连续 draw 几十次。工作副本先改，
 * 服务端 tick 末尾合并成一次 {@link SolidNetworking#broadcastScreen} 增量同步。
 * 无 CC 时这个 tick 仍然工作，右键/命令/未来 UI 也能写画布。
 */
public class ControlTerminalBlockEntity extends BlockEntity {

    private UUID body;
    private UUID screenId;
    private UUID owner;

    /** 画布工作副本；null = 尚未加载/未绑定屏幕。 */
    private Screen screen;
    private boolean screenDirty;

    public ControlTerminalBlockEntity(final BlockPos pos, final BlockState state) {
        super(ModTerminal.BLOCK_ENTITY.get(), pos, state);
    }

    // ============ 绑定 ============

    public UUID body() {
        return body;
    }

    public UUID screenId() {
        return screenId;
    }

    public UUID owner() {
        return owner;
    }

    public Screen screen() {
        return screen;
    }

    /** CC 方法都在主服务端线程执行；客户端/未加载时返回 null。 */
    public ServerLevel serverLevel() {
        return level instanceof final ServerLevel serverLevel ? serverLevel : null;
    }

    public void setOwnerIfAbsent(final UUID uuid) {
        if (owner == null && uuid != null) {
            owner = uuid;
            setChanged();
        }
    }

    /** 绑定 body；换 body 时旧屏幕解绑（它属于旧结构）。 */
    public void bindBody(final UUID next) {
        if (next == null) {
            return;
        }
        if (body != null && body.equals(next)) {
            return;
        }
        body = next;
        if (screenId != null && !screenBelongsToBody(screenId, next)) {
            screenId = null;
            screen = null;
            screenDirty = false;
        }
        setChanged();
        SablestopNow.LOGGER.info("[terminal] bind body={} at {}",
                shortId(body), worldPosition);
        // 注意：不在这里调用 bindNearestScreen —— bindNearestScreen 在找到
        // 另一个 body 上的屏幕时会回调 bindBody，直接调用会递归。
        // tick / 第一次 getSize / 右键都会继续尝试绑定屏幕。
    }

    /** 该 body 是否拥有这个零件定义（兼容旧数据：无实例时 partId==body）。 */
    private static boolean bodyOwnsPart(final ServerLevel level, final UUID body,
                                        final UUID partId) {
        if (body == null || partId == null) {
            return false;
        }
        if (partId.equals(body) && AnimationService.instancesOf(level, body).isEmpty()) {
            return true;
        }
        for (final com.ovo.sablestopnow.part.PartInstance instance
                : AnimationService.instancesOf(level, body)) {
            if (instance.partId().equals(partId)) {
                return true;
            }
        }
        return false;
    }

    /** 绑定一个文字特征并把它变成屏幕；已有画布则沿用。 */
    public boolean bindScreen(final UUID id) {
        if (body == null || id == null || !(level instanceof final ServerLevel serverLevel)) {
            return false;
        }
        final Solid solid = SolidData.get(serverLevel).all().get(id);
        if (solid == null || !bodyOwnsPart(serverLevel, body, solid.body())) {
            return false;
        }
        final Solid.Shape.Text text = solid.textShape();
        if (text == null) {
            return false;
        }
        screenId = id;
        screen = text.screen() != null
                ? text.screen()
                : Screen.fromText(text.text(), text.argb(), text.scale(), text.w(), text.h());
        screenDirty = true;
        setChanged();
        SablestopNow.LOGGER.info("[terminal] bind screen={} body={} size={}x{}",
                shortId(id), shortId(body), screen.width(), screen.height());
        return true;
    }

    public void clearBindings() {
        body = null;
        screenId = null;
        screen = null;
        screenDirty = false;
        setChanged();
        SablestopNow.LOGGER.info("[terminal] cleared at {}", worldPosition);
    }

    /**
     * 如果终端本身位于某个 Sable 子结构里，直接绑定它所在的 body。
     *
     * <p>子结构的方块坐标仍在父 level 的 plot 网格坐标系里，所以用
     * {@link ServerSubLevelContainer#inBounds(BlockPos)} + {@link ServerSubLevelContainer#getPlot(ChunkPos)}
     * 查它属于哪个 plot，再取 plot 的 sublevel。世界里的普通方块不在 plot 网格内，不会误绑。
     */
    public boolean bindToContainingSubLevel(final ServerLevel level) {
        if (body != null) {
            return false;
        }
        if (!(SubLevelContainer.getContainer(level) instanceof final ServerSubLevelContainer container)) {
            return false;
        }
        if (!container.inBounds(worldPosition)) {
            return false;
        }
        final var plot = container.getPlot(new ChunkPos(worldPosition));
        if (plot == null || !(plot.getSubLevel() instanceof final ServerSubLevel sub)
                || sub.isRemoved()) {
            return false;
        }
        bindBody(sub.getUniqueId());
        SablestopNow.LOGGER.info("[terminal] auto-bound containing sublevel body={} pos={}",
                shortBody(), worldPosition);
        return true;
    }

    public boolean bindNearestBody(final ServerLevel level) {
        if (!(SubLevelContainer.getContainer(level) instanceof final ServerSubLevelContainer container)) {
            return false;
        }
        final Vec3 center = Vec3.atCenterOf(worldPosition);
        ServerSubLevel best = null;
        double bestDistance = 64.0 * 64.0;
        for (final ServerSubLevel sub : container.getAllSubLevels()) {
            if (sub == null || sub.isRemoved() || sub.logicalPose() == null) {
                continue;
            }
            final var p = sub.logicalPose().position();
            final double d = center.distanceToSqr(p.x(), p.y(), p.z());
            if (d <= bestDistance) {
                bestDistance = d;
                best = sub;
            }
        }
        if (best == null) {
            return false;
        }
        bindBody(best.getUniqueId());
        return true;
    }

    public boolean bindNearestScreen(final ServerLevel level) {
        final Vec3 center = Vec3.atCenterOf(worldPosition);
        final SolidData data = SolidData.get(level);
        Solid best = null;
        double bestDistance = 64.0 * 64.0;
        final java.util.Map<UUID, ServerSubLevel> subs = new java.util.HashMap<>();
        // 跨 body 搜索：终端自动绑定的 body 可能是相邻/拆出的另一个子结构，
        // 而文字特征在真正的那块结构上。用户按 screen_9 / nearest 找屏幕时，
        // 只要文字在 64 格内就应该能找到，并把终端 body 校正过去。
        UUID bestBody = null;
        for (final Solid solid : data.all().values()) {
            final Solid.Shape.Text text = solid.textShape();
            if (text == null) {
                continue;
            }
            // 旧单实例兼容：definition id == body id。
            final ServerSubLevel legacySub = AnimationService.bodyOf(level, solid.body());
            final double dLocal = center.distanceToSqr(text.ox(), text.oy(), text.oz());
            double dWorld = Double.MAX_VALUE;
            UUID owningBody = legacySub == null ? null : solid.body();
            if (legacySub != null && legacySub.logicalPose() != null) {
                final Vector3d p = legacySub.logicalPose().transformPosition(
                        new Vector3d(text.ox(), text.oy(), text.oz()), new Vector3d());
                dWorld = center.distanceToSqr(p.x, p.y, p.z);
            }
            // P2：遍历引用该定义的实例，按实例世界位置比较。
            for (final com.ovo.sablestopnow.part.PartInstance instance
                    : com.ovo.sablestopnow.part.PartInstanceData.get(level)
                            .instancesOfPart(solid.body())) {
                final Vec3 wp = AnimationService.instanceWorldPoint(level, instance,
                        text.ox(), text.oy(), text.oz());
                if (wp == null) {
                    continue;
                }
                final double dw = center.distanceToSqr(wp);
                if (dw < dWorld) {
                    dWorld = dw;
                    owningBody = instance.bodyId();
                }
            }
            final double d = Math.min(dLocal, dWorld);
            if (owningBody != null && d <= bestDistance) {
                bestDistance = d;
                best = solid;
                bestBody = owningBody;
            }
        }
        if (best == null) {
            return false;
        }
        if (bestBody != null && (body == null || !body.equals(bestBody))) {
            SablestopNow.LOGGER.info("[terminal] nearest screen on body {} (terminal body={})",
                    bestBody.toString().substring(0, 8), shortBody());
            bindBody(bestBody);
        }
        return bindScreen(best.id());
    }

    private boolean screenBelongsToBody(final UUID id, final UUID expectedBody) {
        if (level == null || !(level instanceof final ServerLevel serverLevel)) {
            return false;
        }
        final Solid solid = SolidData.get(serverLevel).all().get(id);
        return solid != null && solid.textShape() != null
                && bodyOwnsPart(serverLevel, expectedBody, solid.body());
    }

    // ============ 画布 ============

    /** CC/命令写入画布工作副本；tick 末尾统一落盘。 */
    public void setScreen(final Screen next) {
        if (next == null) {
            return;
        }
        screen = next;
        screenDirty = true;
        setChanged();
    }

    /** 立即落盘并广播；没有屏幕/非法绑定返回 false。 */
    public boolean flushScreen(final ServerLevel level) {
        if (!screenDirty) {
            return false;
        }
        final boolean ok = writeScreen(level);
        // 写失败通常意味着屏幕已被删除：清掉 dirty，避免每 tick 重复失败。
        // 画布数据仍留在 BE NBT 里，重新绑定后还能继续用。
        screenDirty = false;
        return ok;
    }

    private boolean writeScreen(final ServerLevel level) {
        if (screenId == null) {
            return false;
        }
        final SolidData data = SolidData.get(level);
        final Solid solid = data.all().get(screenId);
        if (solid == null || !(solid.shape() instanceof final Solid.Shape.Text text)) {
            screenId = null;
            screen = null;
            setChanged();
            return false;
        }
        if (screen == null) {
            screen = text.screen() != null
                    ? text.screen()
                    : Screen.fromText(text.text(), text.argb(), text.scale(), text.w(), text.h());
        }
        final Solid updated = solid.withShape(text.withScreen(screen));
        data.put(updated);
        // 只同步屏幕，避免客户端重新解析整份 SolidData；后者会换掉贴图/CTM
        // 缓存，表现为每刷新一次文字，模型边缘 CTM 边框闪一下。
        SolidNetworking.broadcastScreen(level, screenId, screen);
        SablestopNow.LOGGER.info("[terminal] flush screen={} ops={}",
                shortId(screenId), screen.ops().size());
        return true;
    }

    @Override
    public void onLoad() {
        super.onLoad();
        if (level instanceof final ServerLevel serverLevel) {
            bindToContainingSubLevel(serverLevel);
        }
    }

    // ============ tick ============

    public void tick() {
        if (!(level instanceof final ServerLevel serverLevel)) {
            return;
        }
        // 终端被搬到/组装进某个物理结构上时，默认绑定该结构。
        if (body == null) {
            bindToContainingSubLevel(serverLevel);
        }
        // body 有了但还没屏幕：先按已有 screenId 恢复（防止 NBT 只有 id 没有工作副本），
        // 再退回到“该 body 上最近的文字特征”。
        // 这样 CC 侧 getSize/draw 不需要先手动 bindScreen；多屏幕时仍可用 Lua 显式覆盖。
        if (body != null) {
            if (screenId != null && screen == null) {
                bindScreen(screenId);
            } else if (screenId == null) {
                bindNearestScreen(serverLevel);
            }
        }
        // CC 事件钩子：没装 CC 时列表为空，无额外依赖。
        TerminalHooks.tick(this);
        if (screenDirty) {
            flushScreen(serverLevel);
        }
    }

    @Override
    public void setRemoved() {
        TerminalHooks.removed(this);
        super.setRemoved();
    }

    // ============ NBT ============

    @Override
    protected void saveAdditional(final CompoundTag tag, final HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        if (body != null) {
            tag.put("body", NbtUtils.createUUID(body));
        }
        if (screenId != null) {
            tag.put("screenId", NbtUtils.createUUID(screenId));
        }
        if (owner != null) {
            tag.put("owner", NbtUtils.createUUID(owner));
        }
        if (screen != null) {
            tag.put("screen", screen.save());
        }
    }

    @Override
    protected void loadAdditional(final CompoundTag tag, final HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        body = tag.contains("body") ? NbtUtils.loadUUID(tag.get("body")) : null;
        screenId = tag.contains("screenId") ? NbtUtils.loadUUID(tag.get("screenId")) : null;
        owner = tag.contains("owner") ? NbtUtils.loadUUID(tag.get("owner")) : null;
        screen = tag.contains("screen") ? Screen.load(tag.getCompound("screen")) : null;
        screenDirty = false;
    }

    // ============ 诊断 ============

    public String shortBody() {
        return shortId(body);
    }

    public String shortScreen() {
        return shortId(screenId);
    }

    private static String shortId(final UUID id) {
        return id == null ? "none" : id.toString().substring(0, 8);
    }

    /** 供命令/调试：最近距离排序的 body 列表。 */
    public static String describe(final ServerLevel level, final Vec3 center) {
        if (!(SubLevelContainer.getContainer(level) instanceof final ServerSubLevelContainer container)) {
            return "none";
        }
        return container.getAllSubLevels().stream()
                .filter(s -> s != null && !s.isRemoved() && s.logicalPose() != null)
                .sorted(Comparator.comparingDouble(s -> {
                    final var p = s.logicalPose().position();
                    return center.distanceToSqr(p.x(), p.y(), p.z());
                }))
                .limit(4)
                .map(s -> shortId(s.getUniqueId()))
                .reduce((a, b) -> a + "," + b)
                .orElse("none");
    }
}
