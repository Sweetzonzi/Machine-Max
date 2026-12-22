package io.github.sweetzonzi.machine_max.common.mech;

import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.item.prop.DrillSnap;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.MaterialAttr;
import io.github.sweetzonzi.machine_max.network.payload.assembly.MountEditRequest;
import io.github.sweetzonzi.machine_max.testing.ContentFiles;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 电钻网格吸附数学、工具请求编解码，以及内置材质钻孔配置的纯单测（从 StructureSequenceGameTest 迁移）。
 */
class StructureDrillSnapTest {

    private static final Path BUILTIN_ROOT = ContentFiles.PACKS.resolve("Machine-Max_Builtin").resolve("machine_max");

    @Test
    void drillSnapGridAndRequestCodec() {
        var snap = DrillSnap.DEFAULT;
        for (double step : new double[]{0.1, 0.25, 1, 1.0 / 16}) {
            assertEquals(step, snap.step().meters, "精度循环错误：" + snap);
            snap = snap.nextStep();
        }
        var surface = snap.nextMode();
        var space = surface.nextMode();
        assertEquals(DrillSnap.DEFAULT, snap, "精度循环应回到默认值");
        assertEquals(snap, space.nextMode(), "模式应循环回默认");

        var p = new Vec3(-0.19, 0.14, 0.37);
        var n = new Vec3(1, 1, 0).normalize();
        // 覆盖各主轴、负法线和水平面，验证预览相邻交点正是可吸附的下一格。
        for (var normal : List.of(n, new Vec3(1, -3, 2).normalize(), new Vec3(1, 2, -3).normalize(), new Vec3(0, 1, 0))) {
            for (var mode : List.of(surface.mode(), space.mode())) {
                for (var step : DrillSnap.Step.values()) {
                    var setting = new DrillSnap(mode, step);
                    var grid = setting.project(p, normal, "box");
                    assertTrue(grid.u().cross(grid.v()).length() >= step.meters * step.meters - 1e-8, "网格不应退化");
                    for (var delta : List.of(grid.u(), grid.v())) {
                        var next = setting.project(p.add(delta), normal, "box").point();
                        assertTrue(Math.abs(normal.dot(delta)) < 1e-7 && next.distanceTo(grid.point().add(delta)) < 1e-7,
                                "网格步进应与相邻吸附点一致：" + setting);
                    }
                }
            }
        }
        var a = surface.project(p, n, "box").point();
        var b = space.project(p, n, "box").point();
        assertTrue(Math.abs(a.subtract(p).dot(n)) < 1e-7 && Math.abs(b.subtract(p).dot(n)) < 1e-7
                && Math.abs(b.y - 0.1) < 1e-7 && Math.abs(b.z - 0.4) < 1e-7 && a.distanceTo(b) > 0.01, "斜面网格投影");
        assertEquals(b, surface.project(p, n, "sphere").point(), "曲面应临时回退至空间网格");
        assertEquals(DrillSnap.Mode.SURFACE, surface.effectiveMode("box"), "平面保持表面模式");

        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            for (var request : List.of(
                    new MountEditRequest(1, "custom.test"),
                    new MountEditRequest(2, ""),
                    new MountEditRequest(3, "", surface, a),
                    new MountEditRequest(4, "", space.nextStep(), b))) {
                MountEditRequest.STREAM_CODEC.encode(buffer, request);
                assertEquals(request, MountEditRequest.STREAM_CODEC.decode(buffer), "工具请求往返");
                assertFalse(buffer.isReadable(), "解码后不应残留字节");
            }
        } finally {
            buffer.release();
        }
    }

    @Test
    void drillableBuiltinMaterials() throws IOException {
        Path materialsDir = BUILTIN_ROOT.resolve("materials");
        Path connectorsDir = BUILTIN_ROOT.resolve("connectors");
        for (String name : List.of("structural_steel", "rha", "5083_aluminum_alloy", "7035_aluminum_alloy",
                "hardwood", "softwood", "pvc")) {
            MaterialAttr material = decodeMaterial(materialsDir.resolve(name + ".json"));
            var mount = material.mount();
            assertTrue(mount.drillable().orElse(false), "材料应允许打孔：" + name);
            ResourceLocation connectorId = mount.connector()
                    .orElseThrow(() -> new AssertionError("可打孔材料缺少连接点定义：" + name));
            assertEquals("machine_max", connectorId.getNamespace(), "内置材料连接点命名空间：" + name);
            assertTrue(Files.isRegularFile(connectorsDir.resolve(connectorId.getPath() + ".json")),
                    "材料引用的连接点 JSON 必须存在：" + connectorId);
        }
        MaterialAttr glass = decodeMaterial(materialsDir.resolve("glass.json"));
        assertFalse(glass.mount().drillable().orElse(false), "玻璃默认禁止打孔");
    }

    private static MaterialAttr decodeMaterial(Path path) throws IOException {
        return MaterialAttr.CODEC.parse(JsonOps.INSTANCE, ContentFiles.json(path)).getOrThrow();
    }
}
