package io.github.sweetzonzi.machine_max.common.attachment;

import io.github.sweetzonzi.machine_max.common.mech.ammo.AmmoBelt;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AmmoPath;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AmmoRef;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.IAmmoConsumer;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.IAmmoSupplier;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.IAmmoTransporter;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ReloadJob;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link CrewReloadAttachment} 认领状态机的纯单测（从 CrewReloadAttachmentGameTest 迁移）。
 */
class CrewReloadClaimTest {

    private static final AmmoBelt SPEC = new AmmoBelt(null, "test_belt",
            List.of(new AmmoBelt.PatternEntry(ResourceLocation.parse("machine_max:test_round"), 5)), 5, 5, null);

    @Test
    void aClaimedCrewMemberIsBusyForEveryOtherJob() {
        CrewReloadAttachment crew = new CrewReloadAttachment(null);
        FakeConsumer owner = new FakeConsumer();
        FakeConsumer other = new FakeConsumer();

        assertTrue(crew.claim(owner, owner.job), "空闲的人可以被认领");
        assertTrue(crew.holdsClaim(owner), "认领对认领者本人生效");
        assertTrue(crew.isClaimedByOther(other), "认领后对别的作业表现为忙");
        assertFalse(crew.claim(other, other.job), "一个人一次只能推进一段人工装填");
    }

    @Test
    void releaseMatchesTheJobIdentityOnly() {
        CrewReloadAttachment crew = new CrewReloadAttachment(null);
        FakeConsumer owner = new FakeConsumer();
        FakeConsumer other = new FakeConsumer();
        crew.claim(owner, owner.job);

        assertFalse(crew.release(other.job), "身份不匹配的释放无效");
        assertFalse(crew.isIdle(), "无效释放之后人仍然是忙的");

        assertTrue(crew.release(owner.job), "身份匹配的释放摘掉认领");
        assertTrue(crew.isIdle(), "释放之后人空闲");
        assertFalse(crew.isClaimedByOther(other), "释放之后别人可以认领");
        assertTrue(crew.claim(other, other.job), "释放之后别人确实认领得到");
    }

    @Test
    void aClaimWhoseJobIsGoneCountsAsDead() {
        CrewReloadAttachment crew = new CrewReloadAttachment(null);
        FakeConsumer owner = new FakeConsumer();
        FakeConsumer other = new FakeConsumer();
        crew.claim(owner, owner.job);
        assertTrue(crew.isClaimedByOther(other), "刚认领的人对别人是忙的");

        owner.job = null;
        assertFalse(crew.isClaimedByOther(other), "作业不在了的认领按不存在处理，不把别人锁在门外");
        assertFalse(crew.holdsClaim(owner), "残骸认领不算持有着作业");
        assertTrue(crew.claim(other, other.job), "残骸认领不妨碍新人接手");
    }

    private static final class FakeConsumer implements IAmmoConsumer {
        ReloadJob job = new ReloadJob(null, SPEC.spec(), 1, ReloadJob.Stage.HUMAN, 100);

        @Override public AmmoPath getCurrentRoute() { return null; }
        @Override public List<AmmoPath> getRoutes() { return List.of(); }
        @Override public IAmmoSupplier resolveProvider(AmmoRef ref) { return null; }
        @Override public void addTransporter(IAmmoTransporter transporter, String channelName) {}
        @Override public void addProvider(IAmmoSupplier provider, String channelName) {}
        @Override public ReloadJob getReloadJob() { return job; }
        @Override public boolean canAccept(ProjectileType type) { return true; }
    }
}
