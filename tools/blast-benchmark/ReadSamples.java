import jdk.jfr.consumer.RecordingFile;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;

/** 用 JDK 21 的源文件模式读取同一进程中两组爆炸的 JFR 栈样本。包括热身，不进入耗时对照。 */
public final class ReadSamples {
    private static final List<String> SITES = List.of(
            "ExplosionInstance.advance", "TerrainVoxelDamage.walkSolidSlices", "BlastRay.markStruck",
            "ArmorUtil.getBlockArmor", "ExplosionInstance.settle", "DamageUtil.getMaxBlockDurability",
            "ExplosionInstance.execute", "VoxelCarveMath.computeFieldDelta", "Level.removeBlock",
            "PhysicsChunkManager.onBlockUpdated", "ChunkHeightIndex.updateSection",
            "TaskSubmitState.submitDeduplicatedTask");

    /**
     * 离线单线程统计包含各方法的栈数。只统计爆炸三阶段下的调用，排除布景、探针和物理线程。
     *
     * @param args 第一个参数为基准生成的 JFR 文件路径
     * @throws IOException 文件缺失或无法读取
     */
    public static void main(String[] args) throws IOException {
        int[][] counts = new int[2][SITES.size()];
        int[] totals = new int[2];
        try (var recording = new RecordingFile(Path.of(args[0]))) {
            while (recording.hasMoreEvents()) {
                var event = recording.readEvent();
                String type = event.getEventType().getName();
                if (!type.equals("jdk.ExecutionSample") && !type.equals("jdk.NativeMethodSample")) continue;
                var trace = event.getStackTrace();
                if (trace == null) continue;
                int variant = -1;
                var stack = new HashSet<String>();
                for (var frame : trace.getFrames()) {
                    var method = frame.getMethod();
                    if (method == null) continue;
                    String name = method.getType().getName();
                    name = name.substring(name.lastIndexOf('.') + 1);
                    if (name.equals("BaselineExplosionInstance")) variant = 0;
                    if (name.equals("ExplosionInstance")) variant = 1;
                    if (name.startsWith("Baseline")) name = name.substring("Baseline".length());
                    stack.add(name + "." + method.getName());
                }
                if (variant < 0 || !stack.contains("BlastBenchmark.step")) continue;
                totals[variant]++;
                for (int i = 0; i < SITES.size(); i++) {
                    if (stack.contains(SITES.get(i))) counts[variant][i]++;
                }
            }
        }
        if (totals[0] == 0 || totals[1] == 0) throw new IllegalStateException("缺少基线或实测的三阶段样本");
        System.out.println("inclusive_stack,before,after");
        System.out.println("total," + totals[0] + "," + totals[1]);
        for (int i = 0; i < SITES.size(); i++) {
            System.out.println(SITES.get(i) + "," + counts[0][i] + "," + counts[1][i]);
        }
    }
}
