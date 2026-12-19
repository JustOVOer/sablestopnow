package com.ovo.sablestopnow.part;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;

import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;

/**
 * 零件定义深拷贝用 NBT UUID 重映射：把存档标签里所有等于旧 UUID 的
 * 4-int 数组（MC 的 UUID 表示）替换成映射后的新 UUID。
 *
 * <p>规范化序列化里的内部 id 属于内容，所以复制定义时草图/特征/动画/拓扑
 * 所有内部 id 都要换新；名称与 owner 之外的内容形状保持不变。
 */
public final class PartNbtCopy {

    private PartNbtCopy() {
    }

    public static void remapUuids(final CompoundTag tag, final Map<UUID, UUID> uuidMap) {
        if (tag == null || uuidMap == null || uuidMap.isEmpty()) {
            return;
        }
        remapTag(tag, uuidMap);
    }

    private static void remapTag(final Tag tag, final Map<UUID, UUID> uuidMap) {
        if (tag instanceof final CompoundTag compound) {
            for (final String key : new ArrayList<>(compound.getAllKeys())) {
                final Tag child = compound.get(key);
                if (child == null) {
                    continue;
                }
                if (child instanceof final IntArrayTag ints && ints.size() == 4) {
                    final UUID old = NbtUtils.loadUUID(ints);
                    final UUID now = old == null ? null : uuidMap.get(old);
                    if (now != null) {
                        compound.put(key, NbtUtils.createUUID(now));
                        continue;
                    }
                }
                if (child instanceof final ListTag list) {
                    remapList(list, uuidMap);
                } else if (child instanceof final CompoundTag nested) {
                    remapTag(nested, uuidMap);
                }
            }
        }
    }

    private static void remapList(final ListTag list, final Map<UUID, UUID> uuidMap) {
        for (int i = 0; i < list.size(); i++) {
            final Tag child = list.get(i);
            if (child instanceof final IntArrayTag ints && ints.size() == 4) {
                final UUID old = NbtUtils.loadUUID(ints);
                final UUID now = old == null ? null : uuidMap.get(old);
                if (now != null) {
                    list.set(i, NbtUtils.createUUID(now));
                }
            } else if (child instanceof final CompoundTag compound) {
                remapTag(compound, uuidMap);
            } else if (child instanceof final ListTag nested) {
                remapList(nested, uuidMap);
            }
        }
    }
}
