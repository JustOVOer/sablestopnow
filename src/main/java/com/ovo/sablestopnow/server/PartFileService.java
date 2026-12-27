package com.ovo.sablestopnow.server;

import com.ovo.sablestopnow.SablestopNow;
import com.ovo.sablestopnow.part.PartDefinition;
import com.ovo.sablestopnow.part.PartDefinitionCodec;
import com.ovo.sablestopnow.part.PartDefinitionData;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.storage.LevelResource;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * 零件定义文件的服务器端导入导出（P6 / §7.1）。
 *
 * <p>文件放在 {@code <world>/sablestopnow/parts/<name>.nbt}，由服务端读写，
 * 客户端只通过 {@code PartNetworking} 请求文件列表/导入/导出。
 */
public final class PartFileService {

    public static final String DIR_NAME = "sablestopnow";
    public static final String PARTS_DIR_NAME = "parts";
    public static final String EXTENSION = ".nbt";

    private PartFileService() {
    }

    public record FileResult(boolean success, @Nullable String fileName,
                             String messageKey, String arg,
                             @Nullable UUID definitionId) {
    }

    public static Path partsDirectory(final ServerLevel level) {
        final Path root = level.getServer().getWorldPath(LevelResource.ROOT);
        return root.resolve(DIR_NAME).resolve(PARTS_DIR_NAME);
    }

    /** 列出服务端零件文件（按文件名排序）。 */
    public static List<String> listFiles(final ServerLevel level) {
        final List<String> out = new ArrayList<>();
        if (level == null) {
            return out;
        }
        try {
            final Path dir = partsDirectory(level);
            Files.createDirectories(dir);
            try (Stream<Path> stream = Files.list(dir)) {
                stream.filter(Files::isRegularFile)
                        .map(p -> p.getFileName().toString())
                        .filter(name -> name.toLowerCase(Locale.ROOT).endsWith(EXTENSION))
                        .sorted(Comparator.comparing(String::toLowerCase))
                        .forEach(out::add);
            }
        } catch (final IOException | RuntimeException e) {
            SablestopNow.LOGGER.warn("[part-file] list failed: {}", e.toString());
        }
        return out;
    }

    /** 导出定义到服务端目录。 */
    public static FileResult exportDefinition(final ServerLevel level, final UUID definitionId) {
        if (level == null || definitionId == null) {
            return new FileResult(false, null, "part.file.export_failed", "invalid", null);
        }
        final PartDefinition definition = PartDefinitionData.get(level).byId(definitionId);
        if (definition == null) {
            return new FileResult(false, null, "part.file.export_failed", "missing", null);
        }
        try {
            final Path dir = partsDirectory(level);
            Files.createDirectories(dir);
            final String fileName = safeFileName(definition.name());
            final CompoundTag tag = PartDefinitionCodec.capture(level, definitionId);
            tag.putInt(PartDefinitionCodec.FORMAT_TAG, PartDefinitionCodec.FILE_FORMAT);
            tag.putString(PartDefinitionCodec.HASH_TAG, PartDefinitionCodec.contentHash(tag));
            final Path target = dir.resolve(fileName);
            NbtIo.writeCompressed(tag, target);
            SablestopNow.LOGGER.info("[part-file] exported {} -> {}",
                    definition.name(), target.getFileName());
            return new FileResult(true, fileName, "part.file.exported", fileName, definitionId);
        } catch (final IOException | RuntimeException e) {
            SablestopNow.LOGGER.warn("[part-file] export {} failed: {}", definitionId, e.toString());
            return new FileResult(false, null, "part.file.export_failed",
                    shortError(e), definitionId);
        }
    }

    /** 从服务端目录导入定义（冲突规则见 {@link PartDefinitionCodec#importDefinition}）。 */
    public static FileResult importFile(final ServerLevel level, final String requestedName) {
        if (level == null || requestedName == null || requestedName.isBlank()) {
            return new FileResult(false, null, "part.file.import_failed", "invalid name", null);
        }
        final String fileName = requestedName.trim();
        if (fileName.contains("/") || fileName.contains("\\") || fileName.contains("..")
                || !fileName.toLowerCase(Locale.ROOT).endsWith(EXTENSION)) {
            return new FileResult(false, null, "part.file.import_failed", "invalid name", null);
        }
        try {
            final Path dir = partsDirectory(level);
            final Path target = dir.resolve(fileName).normalize();
            if (!target.startsWith(dir.normalize()) || !Files.isRegularFile(target)) {
                return new FileResult(false, null, "part.file.import_failed", "missing", null);
            }
            final CompoundTag tag = NbtIo.readCompressed(target, NbtAccounter.unlimitedHeap());
            final int format = tag.contains(PartDefinitionCodec.FORMAT_TAG)
                    ? tag.getInt(PartDefinitionCodec.FORMAT_TAG) : PartDefinitionCodec.FILE_FORMAT;
            if (format != PartDefinitionCodec.FILE_FORMAT) {
                return new FileResult(false, null, "part.file.import_failed",
                        "format " + format, null);
            }
            final PartDefinitionCodec.ImportResult imported =
                    PartDefinitionCodec.importDefinition(level, tag);
            if (imported == null) {
                return new FileResult(false, null, "part.file.import_failed", "invalid data", null);
            }
            if (imported.changed()) {
                PartLibraryService.broadcastAll(level);
            }
            SablestopNow.LOGGER.info(
                    "[part-file] imported {} -> id={} name={} reused={} copied={}",
                    fileName, imported.id().toString().substring(0, 8), imported.name(),
                    imported.reused(), imported.copied());
            return new FileResult(true, fileName, imported.messageKey(), imported.name(),
                    imported.id());
        } catch (final IOException | RuntimeException e) {
            SablestopNow.LOGGER.warn("[part-file] import {} failed: {}", fileName, e.toString());
            return new FileResult(false, fileName, "part.file.import_failed",
                    shortError(e), null);
        }
    }

    /** 文件名：去掉路径/非法字符并限制长度；空名回退为 part。 */
    public static String safeFileName(@Nullable final String rawName) {
        String name = rawName == null ? "" : rawName.trim();
        name = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        while (name.startsWith(".")) {
            name = name.substring(1);
        }
        if (name.isBlank()) {
            name = "part";
        }
        if (name.length() > 80) {
            name = name.substring(0, 80);
        }
        return name + EXTENSION;
    }

    private static String shortError(final Throwable e) {
        final String msg = e.getMessage();
        final String text = msg == null || msg.isBlank()
                ? e.getClass().getSimpleName() : msg;
        return text.length() > 80 ? text.substring(0, 80) : text;
    }
}
