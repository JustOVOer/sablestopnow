package com.ovo.sablestopnow.sketch;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 客户端侧的草图镜像：服务端权威，这里只做投影。
 *
 * <p>与 {@code ForceClientState} 同一模式：服务端每次改动都广播该维度的全量，
 * 客户端整体替换。**不做本地乐观更新** —— 草图是求解结果，本地猜一个再被服务端纠正
 * 会出现"线闪一下又跳回去"，比慢半拍难看得多。
 *
 * <p>按维度分别存：玩家跨维度时不能还显示上一个维度的草图。
 */
public final class SketchClientState {

    /**
     * P2：零件库全局共享 —— 草图定义只存一份，不再按维度分桶。
     * 维度参数保留在方法签名里仅为兼容旧调用点，实际忽略。
     */
    private static List<Sketch> ALL = List.of();

    private SketchClientState() {
    }

    /** 收到全局全量同步：整份替换。 */
    public static void accept(final ResourceLocation dimension, final CompoundTag data) {
        // 用与服务端**同一个**解码器（SketchData.load），坏记录逐条跳过。
        final long t0 = System.nanoTime();
        final SketchData parsed = SketchData.load(data, null);
        ALL = List.copyOf(parsed.all().values());
        System.out.println("[load] sketches-parse (global, recvDim=" + dimension + ") n="
                + parsed.all().size() + " ms=" + ((System.nanoTime() - t0) / 1_000_000L));
    }

    public static void clear() {
        ALL = List.of();
    }

    /** 全部草图定义（全局，忽略维度）。 */
    public static List<Sketch> in(final ResourceLocation dimension) {
        return ALL;
    }

    /** 当前可见的全部草图定义（全局）。 */
    public static List<Sketch> current(final Level level) {
        return ALL;
    }

    /** 某个零件定义（旧参数名 body）上的草图。 */
    public static List<Sketch> ofPart(final UUID partId) {
        final List<Sketch> out = new ArrayList<>();
        for (final Sketch sketch : ALL) {
            if (sketch.body().equals(partId)) {
                out.add(sketch);
            }
        }
        return out;
    }

    /** 兼容旧调用名。 */
    public static List<Sketch> ofBody(final ResourceLocation dimension, final UUID body) {
        return ofPart(body);
    }

    public static List<Sketch> ofBody(final Level level, final UUID body) {
        return ofPart(body);
    }

    /** 按 id 找一张草图（全局）。 */
    public static Sketch byId(final ResourceLocation dimension, final UUID id) {
        for (final Sketch sketch : ALL) {
            if (sketch.id().equals(id)) {
                return sketch;
            }
        }
        return null;
    }

    public static Sketch byId(final Level level, final UUID id) {
        return byId(level.dimension().location(), id);
    }

    /** 全部草图定义总数（自检/日志用）。 */
    public static int total() {
        return ALL.size();
    }

    /** 只读快照，测试用。 */
    public static List<Sketch> snapshot() {
        return Collections.unmodifiableList(ALL);
    }
}
