package com.ovo.sablestopnow.part;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;

import java.util.Objects;
import java.util.UUID;

/**
 * 零件定义在物理结构（body）中的一次放置。
 *
 * <p>{@code instanceNo} 在同一个装配体（body）内创建时分配，删除后不复用，
 * 用作 CC/红石通信名的后缀；{@code driver} 为 null 表示根实例，否则由对应
 * {@link PartOperation} 驱动（P4 启用）。
 */
public record PartInstance(
        UUID id,
        UUID partId,
        UUID bodyId,
        int instanceNo,
        String name,
        InstanceTransform transform,
        boolean visible,
        boolean translucent,
        boolean draggable,
        boolean mateEnabled,
        UUID driver,
        int order) {

    public PartInstance {
        Objects.requireNonNull(id, "instance id");
        Objects.requireNonNull(partId, "part id");
        Objects.requireNonNull(bodyId, "body id");
        if (instanceNo < 1) {
            throw new IllegalArgumentException("instanceNo must be >= 1");
        }
        name = name == null || name.isBlank() ? "Instance-" + instanceNo : name.trim();
        transform = transform == null ? InstanceTransform.IDENTITY : transform;
    }

    public static PartInstance root(final UUID id, final UUID partId, final UUID bodyId,
                                    final int instanceNo, final String name,
                                    final InstanceTransform transform, final int order) {
        return new PartInstance(id, partId, bodyId, instanceNo, name,
                transform == null ? InstanceTransform.IDENTITY : transform,
                true, false, true, true, null, order);
    }

    public PartInstance withTransform(final InstanceTransform next) {
        return new PartInstance(id, partId, bodyId, instanceNo, name, next,
                visible, translucent, draggable, mateEnabled, driver, order);
    }

    public PartInstance withName(final String next) {
        return new PartInstance(id, partId, bodyId, instanceNo, next, transform,
                visible, translucent, draggable, mateEnabled, driver, order);
    }

    public PartInstance withVisible(final boolean next) {
        return new PartInstance(id, partId, bodyId, instanceNo, name, transform,
                next, translucent, draggable, mateEnabled, driver, order);
    }

    public PartInstance withTranslucent(final boolean next) {
        return new PartInstance(id, partId, bodyId, instanceNo, name, transform,
                visible, next, draggable, mateEnabled, driver, order);
    }

    public PartInstance withDraggable(final boolean next) {
        return new PartInstance(id, partId, bodyId, instanceNo, name, transform,
                visible, translucent, next, mateEnabled, driver, order);
    }

    public PartInstance withMateEnabled(final boolean next) {
        return new PartInstance(id, partId, bodyId, instanceNo, name, transform,
                visible, translucent, draggable, next, driver, order);
    }

    public PartInstance withDriver(final UUID next) {
        return new PartInstance(id, partId, bodyId, instanceNo, name, transform,
                visible, translucent, draggable, mateEnabled, next, order);
    }

    public boolean isRoot() {
        return driver == null;
    }

    public CompoundTag save() {
        final CompoundTag tag = new CompoundTag();
        tag.put("id", NbtUtils.createUUID(id));
        tag.put("part", NbtUtils.createUUID(partId));
        tag.put("body", NbtUtils.createUUID(bodyId));
        tag.putInt("instanceNo", instanceNo);
        tag.putString("name", name);
        tag.put("transform", transform.save());
        tag.putBoolean("visible", visible);
        tag.putBoolean("translucent", translucent);
        tag.putBoolean("draggable", draggable);
        tag.putBoolean("mateEnabled", mateEnabled);
        if (driver != null) {
            tag.put("driver", NbtUtils.createUUID(driver));
        }
        tag.putInt("order", order);
        return tag;
    }

    public static PartInstance load(final CompoundTag tag) {
        if (tag == null || !tag.contains("id") || !tag.contains("part") || !tag.contains("body")) {
            return null;
        }
        try {
            final UUID id = NbtUtils.loadUUID(tag.get("id"));
            final UUID partId = NbtUtils.loadUUID(tag.get("part"));
            final UUID bodyId = NbtUtils.loadUUID(tag.get("body"));
            if (id == null || partId == null || bodyId == null) {
                return null;
            }
            final UUID driver = tag.contains("driver") ? NbtUtils.loadUUID(tag.get("driver")) : null;
            return new PartInstance(
                    id, partId, bodyId,
                    tag.getInt("instanceNo"),
                    tag.getString("name"),
                    InstanceTransform.load(tag.getCompound("transform")),
                    !tag.contains("visible") || tag.getBoolean("visible"),
                    tag.contains("translucent") && tag.getBoolean("translucent"),
                    !tag.contains("draggable") || tag.getBoolean("draggable"),
                    !tag.contains("mateEnabled") || tag.getBoolean("mateEnabled"),
                    driver,
                    tag.getInt("order"));
        } catch (final RuntimeException ignored) {
            return null;
        }
    }
}
