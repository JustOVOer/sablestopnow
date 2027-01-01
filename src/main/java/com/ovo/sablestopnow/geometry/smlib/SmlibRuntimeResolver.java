package com.ovo.sablestopnow.geometry.smlib;

import com.ovo.sablestopnow.geometry.api.GeometryError;
import com.ovo.sablestopnow.geometry.api.GeometryKernelException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 从平台 jar 内的 {@code sablestopnow/smlib/<platform>/runtime.zip} 解出内嵌
 * Python sidecar 运行时，并返回 python.exe / sidecar.py 路径。
 *
 * <p>每个平台 jar 只包含自身的运行时资源；解压到用户目录缓存一次，命中后直接
 * 复用。没有资源时返回 {@code null}，由外部开发配置回退。这样玩家只需拖入对应
 * 平台 jar，无需安装 Python 或首次启动联网下载。
 */
public final class SmlibRuntimeResolver {

    /** 修改内嵌运行时内容/版本时递增，避免继续命中旧缓存。 */
    private static final String CACHE_FORMAT = "v1";

    public record Runtime(Path python, Path sidecar, Path directory) {
    }

    private SmlibRuntimeResolver() {
    }

    /** 当前 OS/架构对应的资源目录名，例如 {@code windows-x86_64}。 */
    public static String platformKey() {
        final String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        final String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        final String osKey;
        if (os.contains("win")) {
            osKey = "windows";
        } else if (os.contains("mac") || os.contains("darwin")) {
            osKey = "macos";
        } else {
            osKey = "linux";
        }
        final String archKey = switch (arch) {
            case "amd64", "x86_64" -> "x86_64";
            case "aarch64", "arm64" -> "aarch64";
            default -> arch;
        };
        return osKey + "-" + archKey;
    }

    /**
     * 解压（或复用缓存）内嵌运行时。当前 classpath 没有该平台资源时返回 null。
     */
    public static Runtime resolveEmbedded() {
        final String platform = platformKey();
        final String resource = "/sablestopnow/smlib/" + platform + "/runtime.zip";
        try (InputStream in = SmlibRuntimeResolver.class.getResourceAsStream(resource)) {
            if (in == null) {
                return null;
            }
            final Path cacheRoot = Path.of(System.getProperty("user.home"), ".sablestopnow",
                    "smlib-runtime");
            final Path target = cacheRoot.resolve("smlibpy-" + SmlibKernelClient.EXPECTED_SMLIBPY
                    + "-" + platform + "-" + CACHE_FORMAT);
            synchronized (SmlibRuntimeResolver.class) {
                if (!isReady(target)) {
                    extract(in, target);
                }
            }
            if (!isReady(target)) {
                throw failure("embedded runtime extraction is incomplete: " + target);
            }
            final Path python = findPython(target);
            if (python == null) {
                throw failure("embedded runtime has no Python executable: " + target);
            }
            return new Runtime(python, target.resolve("sidecar.py"), target);
        } catch (final IOException error) {
            throw failure("could not extract embedded SMLib runtime: " + error.getMessage());
        }
    }

    private static boolean isReady(final Path target) {
        return findPython(target) != null && Files.isRegularFile(target.resolve("sidecar.py"));
    }

    private static Path findPython(final Path dir) {
        for (final String name : new String[] {"python.exe", "python3", "python"}) {
            final Path candidate = dir.resolve(name);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private static void extract(final InputStream in, final Path target) throws IOException {
        final Path parent = target.getParent();
        Files.createDirectories(parent);
        final Path temp = Files.createTempDirectory(parent, target.getFileName() + "-tmp-");
        boolean moved = false;
        try {
            try (ZipInputStream zip = new ZipInputStream(in)) {
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    final String name = entry.getName().replace('\\', '/');
                    final Path out = temp.resolve(name).normalize();
                    if (!out.startsWith(temp)) {
                        throw new IOException("unsafe zip entry: " + entry.getName());
                    }
                    if (entry.isDirectory() || name.endsWith("/")) {
                        Files.createDirectories(out);
                    } else {
                        Files.createDirectories(out.getParent());
                        Files.copy(zip, out, StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
            if (!isWindows()) {
                // Unix 的 Python/扩展模块需要可执行位；ZipInputStream 不保留外部属性。
                try (Stream<Path> files = Files.walk(temp)) {
                    files.filter(Files::isRegularFile)
                            .forEach(path -> path.toFile().setExecutable(true, false));
                }
            }
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
                moved = true;
            } catch (final FileAlreadyExistsException | java.nio.file.DirectoryNotEmptyException race) {
                // Another process may have populated the cache concurrently.
            } catch (final IOException atomicUnsupported) {
                try {
                    Files.move(temp, target);
                    moved = true;
                } catch (final FileAlreadyExistsException | java.nio.file.DirectoryNotEmptyException race) {
                    // Another process won the race.
                }
            }
        } finally {
            if (!moved && Files.exists(temp)) {
                deleteRecursively(temp);
            }
        }
    }

    private static void deleteRecursively(final Path root) {
        try (Stream<Path> files = Files.walk(root)) {
            files.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (final IOException ignored) {
                    // Best-effort cleanup.
                }
            });
        } catch (final IOException ignored) {
            // Best-effort cleanup.
        }
    }

    private static boolean isWindows() {
        return platformKey().startsWith("windows-");
    }

    private static GeometryKernelException failure(final String message) {
        return new GeometryKernelException(new GeometryError(
                GeometryError.Code.KERNEL_CRASH, "start", message,
                "check that the platform jar contains sablestopnow/smlib/<platform>/runtime.zip",
                false, Map.of()));
    }
}
