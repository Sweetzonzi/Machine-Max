package io.github.sweetzonzi.machine_max.client.target;

import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetType;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * 目标标记文案：发现态未识别不写字，锁定／预览未识别显示“未知”，未识别分支不读取目标名称。
 */
class TargetPresentationTest {
    private static Target target(Component label) {
        return new Target() {
            @Override
            public TargetType<? extends Target, ? extends TargetIdentity> type() {
                return TargetTypes.ENTITY;
            }

            @Override
            public Component label() {
                return label;
            }

            @Override
            public Vec3 point(Number partialTick) {
                return Vec3.ZERO;
            }

            @Override
            public boolean isLockable() {
                return true;
            }
        };
    }

    @Test
    void unidentifiedFoundTargetHasNoLabelAndDoesNotReadName() {
        Target leaking = new Target() {
            @Override
            public TargetType<? extends Target, ? extends TargetIdentity> type() {
                return TargetTypes.ENTITY;
            }

            @Override
            public Component label() {
                throw new AssertionError("未识别发现目标不应读取名称");
            }

            @Override
            public Vec3 point(Number partialTick) {
                return Vec3.ZERO;
            }

            @Override
            public boolean isLockable() {
                return true;
            }
        };
        Component found = TargetPresentation.foundLabel(leaking, false);
        assertEquals(Component.empty(), found);
        assertEquals("", found.getString());
    }

    @Test
    void identifiedFoundTargetShowsItsLabel() {
        Target target = target(Component.literal("M1A2"));
        assertEquals(target.label(), TargetPresentation.foundLabel(target, true));
    }

    @Test
    void unidentifiedRoleLabelIsUnknownAndDoesNotReadName() {
        Target leaking = new Target() {
            @Override
            public TargetType<? extends Target, ? extends TargetIdentity> type() {
                return TargetTypes.ENTITY;
            }

            @Override
            public Component label() {
                throw new AssertionError("未识别锁定／预览目标不应读取名称");
            }

            @Override
            public Vec3 point(Number partialTick) {
                return Vec3.ZERO;
            }

            @Override
            public boolean isLockable() {
                return true;
            }
        };
        Component role = TargetPresentation.roleLabel(leaking, false);
        assertEquals(Component.translatable(TargetPresentation.UNKNOWN_TARGET_KEY), role);
        assertEquals("hud.machine_max.target_unknown", TargetPresentation.UNKNOWN_TARGET_KEY);
    }

    @Test
    void identifiedRoleLabelShowsItsLabel() {
        Target target = target(Component.literal("T-90A"));
        assertEquals(target.label(), TargetPresentation.roleLabel(target, true));
        assertNotEquals(TargetPresentation.roleLabel(target, false), TargetPresentation.roleLabel(target, true));
    }

    @Test
    void nextTagDistinguishesOutOfRangeCandidates() {
        assertEquals("NEXT", TargetPresentation.nextTag(false));
        assertEquals("TOO FAR", TargetPresentation.nextTag(true));
    }
}
