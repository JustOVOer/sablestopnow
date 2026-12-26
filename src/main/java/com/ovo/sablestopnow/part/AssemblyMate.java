package com.ovo.sablestopnow.part;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/**
 * 装配体顶层的新配合对象（§3.1 / §6）。
 *
 * <p>{@code id} / {@code bodyId} / 端点 / 参数 / 开关 / 有效性全部持久化。
 * {@code valid} 只表示引用几何是否仍匹配当前定义；实例被禁用配合时由
 * {@link AssemblyMateSolver#status} 计算为 SUPPRESSED（不破坏原配合，重新启用后恢复）。
 */
public record AssemblyMate(UUID id, UUID bodyId, int number, AssemblyMateKind kind,
                           MateEndpoint a, MateEndpoint b,
                           double value, boolean flip, boolean enabled,
                           boolean valid, String name) {

    public AssemblyMate {
        Objects.requireNonNull(id, "mate id");
        Objects.requireNonNull(bodyId, "mate body");
        Objects.requireNonNull(kind, "mate kind");
        Objects.requireNonNull(a, "mate endpoint a");
        Objects.requireNonNull(b, "mate endpoint b");
        if (!Double.isFinite(value)) {
            value = 0.0;
        }
        if (number < 0) {
            number = 0;
        }
        name = name == null ? "" : name;
    }

    public static AssemblyMate create(final UUID id, final UUID bodyId, final AssemblyMateKind kind,
                                      final MateEndpoint a, final MateEndpoint b,
                                      final double value, final boolean flip) {
        return new AssemblyMate(id, bodyId, 0, kind, a, b, value, flip, true, true, "");
    }

    public AssemblyMate withNumber(final int next) {
        return new AssemblyMate(id, bodyId, next, kind, a, b, value, flip, enabled, valid, name);
    }

    public AssemblyMate withKind(final AssemblyMateKind next) {
        return new AssemblyMate(id, bodyId, number, next, a, b, value, flip, enabled, valid, name);
    }

    public AssemblyMate withValue(final double next) {
        return new AssemblyMate(id, bodyId, number, kind, a, b, next, flip, enabled, valid, name);
    }

    public AssemblyMate withFlip(final boolean next) {
        return new AssemblyMate(id, bodyId, number, kind, a, b, value, next, enabled, valid, name);
    }

    public AssemblyMate withEnabled(final boolean next) {
        return new AssemblyMate(id, bodyId, number, kind, a, b, value, flip, next, valid, name);
    }

    public AssemblyMate withValid(final boolean next) {
        return new AssemblyMate(id, bodyId, number, kind, a, b, value, flip, enabled, next, name);
    }

    public AssemblyMate withName(final String next) {
        return new AssemblyMate(id, bodyId, number, kind, a, b, value, flip, enabled, valid, next);
    }

    public AssemblyMate withEndpoints(final MateEndpoint nextA, final MateEndpoint nextB,
                                      final double nextValue, final boolean nextFlip) {
        return new AssemblyMate(id, bodyId, number, kind, nextA, nextB, nextValue, nextFlip,
                enabled, valid, name);
    }

    public boolean referencesInstance(final UUID instanceId) {
        return (a.isPart() && a.part().instanceId().equals(instanceId))
                || (b.isPart() && b.part().instanceId().equals(instanceId));
    }

    public boolean referencesPart(final UUID partId) {
        return (a.isPart() && a.part().partId().equals(partId))
                || (b.isPart() && b.part().partId().equals(partId));
    }

    public CompoundTag save() {
        final CompoundTag tag = new CompoundTag();
        tag.put("id", NbtUtils.createUUID(id));
        tag.put("body", NbtUtils.createUUID(bodyId));
        tag.putInt("number", number);
        tag.putString("kind", kind.id());
        tag.put("a", a.save());
        tag.put("b", b.save());
        tag.putDouble("value", value);
        tag.putBoolean("flip", flip);
        tag.putBoolean("enabled", enabled);
        tag.putBoolean("valid", valid);
        tag.putString("name", name);
        return tag;
    }

    @Nullable
    public static AssemblyMate load(final CompoundTag tag) {
        if (tag == null) {
            return null;
        }
        try {
            final UUID id = NbtUtils.loadUUID(tag.get("id"));
            final UUID body = NbtUtils.loadUUID(tag.get("body"));
            final AssemblyMateKind kind = AssemblyMateKind.byId(tag.getString("kind"));
            final MateEndpoint a = MateEndpoint.load(tag.getCompound("a"));
            final MateEndpoint b = MateEndpoint.load(tag.getCompound("b"));
            if (id == null || body == null || kind == null || a == null || b == null) {
                return null;
            }
            return new AssemblyMate(id, body, tag.getInt("number"), kind, a, b,
                    tag.getDouble("value"), tag.getBoolean("flip"),
                    !tag.contains("enabled") || tag.getBoolean("enabled"),
                    !tag.contains("valid") || tag.getBoolean("valid"),
                    tag.getString("name"));
        } catch (final RuntimeException ignored) {
            return null;
        }
    }
}
