package io.github.sweetzonzi.machine_max.control.drive;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P0 台架判据 T0 的依赖面：{@code common/control/drive/} 只依赖 JDK 与值类型。
 *
 * <p>跟踪器要能在 {@code ./gradlew test} 里直接构造并跑完整闭环，前提是这个包不碰
 * {@code Level}、{@code Entity}、{@code ServerPlayer}、{@code RegistryAccess}、{@code BuiltInRegistries}
 * 与 {@code Minecraft} 这些启动上下文。值类型不受限：{@code Vec3} 在单测里能直接构造。</p>
 *
 * <p>判据落在源码的 import 上而不是运行期：直接构造只能证明本例用到的那几个类没被加载，
 * 而一条没人走的 {@code import net.minecraft.world.level.Level} 正是日后把服务端状态渗进跟踪器的入口。</p>
 */
class DrivePackageContractTest {

    /** 待检查的源码目录，测试工作目录是项目根。 */
    private static final Path SOURCE_DIRECTORY =
            Path.of("src", "main", "java", "io", "github", "sweetzonzi", "machine_max", "common", "control", "drive");

    @Test
    @DisplayName("T0 drive 包只依赖 JDK 与值类型")
    void drivePackageOnlyDependsOnValueTypes() throws IOException {
        List<Path> sources;
        try (Stream<Path> stream = Files.list(SOURCE_DIRECTORY)) {
            sources = stream.filter(path -> path.getFileName().toString().endsWith(".java")).toList();
        }
        assertTrue(sources.size() >= 7, "drive 包应至少有 7 个源文件，实际 " + sources.size()
                + " 个（路径以项目根为基准：" + SOURCE_DIRECTORY.toAbsolutePath() + "）");

        List<String> violations = new ArrayList<>();
        for (Path source : sources) {
            List<String> lines = Files.readAllLines(source, StandardCharsets.UTF_8);
            for (String line : lines) {
                String trimmed = line.strip();
                if (!trimmed.startsWith("import ")) {
                    continue;
                }
                if (!isAllowedImport(trimmed)) {
                    violations.add(source.getFileName() + " -> " + trimmed);
                }
            }
        }
        assertTrue(violations.isEmpty(), () -> "drive 包只允许依赖 JDK 与值类型，出现了：" + violations);
    }

    /**
     * 允许的 import：JDK 自身、纯数学库，以及 {@code Vec3} 这一个 Minecraft 值类型。
     */
    private static boolean isAllowedImport(String importLine) {
        return importLine.startsWith("import java.")
                || importLine.startsWith("import static java.")
                || importLine.startsWith("import com.jme3.math.")
                || importLine.startsWith("import org.joml.")
                || importLine.equals("import net.minecraft.world.phys.Vec3;");
    }
}
