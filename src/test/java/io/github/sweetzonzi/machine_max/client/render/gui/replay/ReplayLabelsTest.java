package io.github.sweetzonzi.machine_max.client.render.gui.replay;

import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/** 客户端标注按实际瘫痪事件、模块身份和回放时钟分配位置。 */
class ReplayLabelsTest {
    /** 同名模块按各自的轨道区分，同一轨道的位置更新时保持角落。 */
    @Test
    void repeatedResultsAndMovingGunKeepOneSlot() {
        var labels = new ReplayLabels();
        var first = new ReplayDamage("engine");
        var second = new ReplayDamage("engine");
        first.disabled = second.disabled = 30;
        labels.place(first, 23, 80, 0);
        labels.place(second, 159, 30, 0);
        labels.place(first, 165, 20, 2);
        assertEquals(2, Arrays.stream(labels.slots).filter(s -> s.module != null).count());
        assertSame(first, labels.slots[2].module);
        assertSame(second, labels.slots[1].module);
        assertEquals(165f, labels.slots[2].x);
        assertEquals(20f, labels.slots[2].y);
    }

    /** 同帧超过四个模块时保留稳定的四条，下一次瘫痪可接替最早的提示。 */
    @Test
    void overflowKeepsFourNewestWithoutOscillating() {
        var labels = new ReplayLabels();
        var modules = new ReplayDamage[6];
        for (int i = 0; i < modules.length; i++) {
            var module = modules[i] = new ReplayDamage("module_" + i);
            module.disabled = i == 0 ? 9 : i == 5 ? 11 : 10;
            labels.place(module, 92, 53, 11 - module.disabled);
        }
        for (int i = 0; i < 4; i++) labels.place(modules[i], 92, 53, 11 - modules[i].disabled);
        var visible = Arrays.stream(labels.slots).map(slot -> slot.module).toList();
        assertTrue(visible.contains(modules[5]));
        assertFalse(visible.contains(modules[4]));
        assertFalse(visible.contains(modules[0]));
        assertEquals(4, visible.stream().distinct().count());
    }

    /** 半速片段中的标注和实时片段保持相同的实际显示时长。 */
    @Test
    void durationUsesPlaybackClockAcrossSlowMotion() {
        var scene = new ReplayScene(Vec3.ZERO, 10);
        var module = new ReplayDamage("engine");
        module.disabled = 10;
        var labels = scene.labels;
        assertEquals(0f, scene.elapsed(scene.cursor(13), 10));
        assertEquals(8f, scene.elapsed(scene.cursor(21), 10));
        labels.place(module, 10, 10, scene.elapsed(scene.cursor(34.5f), 10));
        assertEquals(.5f, labels.slots[0].opacity(), .001f);
        labels.update(scene, scene.cursor(37), new Matrix4f());
        assertNull(labels.slots[0].module);
        assertEquals(24f, scene.elapsed(scene.cursor(67), 34));
    }

    /** 同一模块有多个命中箱时，瘫痪命中的局部中心与刚体轨道一起切换。 */
    @Test
    void anchorFollowsActualHitBox() {
        var module = new ReplayDamage("motor");
        var turret = new ReplayTrack();
        module.locate(new ReplayTrack(), new float[]{1, 2, 0, 3, 4, 2});
        module.locate(turret, new float[]{-4, 1, -1, 2, 5, 1, -3, 2, 0});
        assertSame(turret, module.pose);
        assertEquals(new Vector3f(-1, 3, 0), module.center);
    }
}
