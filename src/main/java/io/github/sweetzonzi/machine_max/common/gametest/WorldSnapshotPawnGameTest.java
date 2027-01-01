package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.event.PhysicsInputEvent;
import cn.solarmoon.spark_core.event.PhysicsSnapshotReadyEvent;
import cn.solarmoon.spark_core.physics.PhysicsHost;
import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import com.simsilica.mathd.Vec3d;
import com.jme3.bullet.collision.PhysicsCollisionObject;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.objects.PhysicsGhostObject;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityType;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.function.Consumer;

@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class WorldSnapshotPawnGameTest {
    private WorldSnapshotPawnGameTest() {
    }

    /**
     * 主线程在准备输入时交替移动实体，首批就绪监听器应在新位置同时读到刚体盒与射线命中。
     * @param helper 测试场地及事件观测窗口
     */
    @GameTest(template = "part_foundation", batch = "mmWorldSnapshotPawn", timeoutTicks = 80)
    public static void movingPawnPublishesOneConsistentSnapshot(GameTestHelper helper) {
        var level = helper.getLevel();
        var physics = SparkLevel.getPhysicsLevel(level);
        var p = helper.absolutePos(new BlockPos(1, 2, 2));
        var pig = EntityType.PIG.create(level);
        pig.setNoAi(true);
        pig.setNoGravity(true);
        pig.moveTo(p.getX() + 0.5, p.getY(), p.getZ() + 0.5);
        level.addFreshEntity(pig);
        helper.runAfterDelay(5, () -> {
            var body = (PhysicsRigidBody) ((PhysicsHost) (Object) pig).getPhysicsBody("body");
            var inputs = new ArrayList<Long>();
            var publications = new ArrayList<Integer>();
            var failures = new ArrayList<String>();
            Consumer<PhysicsInputEvent> input = event -> {
                if (event.getLevel() != level) return;
                inputs.add(level.getGameTime());
                pig.moveTo(p.getX() + 0.5 + 2 * (inputs.size() % 2), p.getY(), p.getZ() + 0.5);
            };
            Consumer<PhysicsSnapshotReadyEvent> ready = event -> {
                if (event.getPhysicsLevel() != physics) return;
                publications.add(inputs.size());
                var state = body.getBodyStateOrNull();
                var center = pig.getBoundingBox().getCenter();
                if (state == null
                        || state.getAbsoluteLocation().distanceTo(center) > 1e-4
                        || Math.abs(state.getTransform().getTranslation().x - center.x) > 1e-3
                        || Math.abs(state.getCachedBoundingBox().getCenter(null).x - center.x) > 1e-3) {
                    failures.add("刚体采样与输入不一致");
                }
                var hits = physics.getWorld().getWorldSnapshot().rayTestDp(
                        new Vec3d(center.x, center.y - 2, center.z), new Vec3d(center.x, center.y + 2, center.z),
                        new ArrayList<>());
                if (hits.stream().noneMatch(hit -> PhysicsBodyExtensionKt.getOwner(hit.getCollisionObject()) == pig)) {
                    failures.add("查询世界未跟随本刻实体");
                }
            };
            NeoForge.EVENT_BUS.addListener(input);
            NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, ready);
            helper.runAfterDelay(10, () -> {
                NeoForge.EVENT_BUS.unregister(input);
                NeoForge.EVENT_BUS.unregister(ready);
                pig.discard();
                helper.assertTrue(inputs.size() == 10 && inputs.stream().distinct().count() == 10,
                        "每游戏刻应有一次准备输入 " + inputs);
                helper.assertTrue(publications.size() >= 2 && publications.stream().distinct().count() == publications.size()
                        && !publications.contains(0), "每次输入最多发布一份快照 " + publications);
                helper.assertTrue(failures.isEmpty(), failures.toString());
                helper.succeed();
            });
        });
    }

    @GameTest(template = "part_foundation", batch = "mmWorldSnapshotPawn", timeoutTicks = 80)
    public static void ordinaryEntityProxyIsRayQueryable(GameTestHelper helper) {
        BlockPos spawn = helper.absolutePos(new BlockPos(2, 2, 2));
        var pig = EntityType.PIG.create(helper.getLevel());
        helper.assertTrue(pig != null, "pig entity can be created");
        pig.moveTo(spawn.getX() + 0.5, spawn.getY(), spawn.getZ() + 0.5);
        helper.getLevel().addFreshEntity(pig);

        helper.runAfterDelay(10, () -> {
            Object bodyObject = ((PhysicsHost) (Object) pig).getPhysicsBody("body");
            helper.assertTrue(bodyObject instanceof PhysicsRigidBody,
                    "ordinary entity has its PAWN physics proxy");
            var body = (PhysicsRigidBody) bodyObject;
            helper.assertTrue(body.getCollisionGroup() == CollisionGroups.PAWN,
                    "the entity proxy retains its PAWN collision group");
            helper.assertTrue(body.getCollideWithGroups() == CollisionGroups.NONE,
                    "the entity proxy remains non-responsive in the main physics world");

            var center = pig.getBoundingBox().getCenter();
            var hits = SparkLevel.getPhysicsLevel(helper.getLevel()).getWorld().getWorldSnapshot()
                    .rayTestDp(new Vec3d(center.x - 2, center.y, center.z),
                            new Vec3d(center.x + 2, center.y, center.z), new java.util.ArrayList<>());
            boolean found = hits.stream().anyMatch(hit ->
                    PhysicsBodyExtensionKt.getOwner(hit.getCollisionObject()) == pig);
            helper.assertTrue(found, "snapshot ray query returns the original entity owner");

            var halfExtents = new Vector3f(pig.getBbWidth() * 0.5f,
                    pig.getBbHeight() * 0.5f, pig.getBbWidth() * 0.5f);
            var query = new PhysicsGhostObject(new BoxCollisionShape(halfExtents));
            query.setPhysicsLocationDp(new Vec3d(center.x, center.y, center.z));
            query.setCollisionGroup(CollisionGroups.PAWN);
            query.setCollideWithGroups(CollisionGroups.PAWN);
            boolean[] overlapsPig = {false};
            SparkLevel.getPhysicsLevel(helper.getLevel()).getWorld().getWorldSnapshot()
                    .contactTest(query, event -> {
                        PhysicsCollisionObject other = event.getObjectA() == query
                                ? event.getObjectB() : event.getObjectA();
                        if (PhysicsBodyExtensionKt.getOwner(other) == pig) overlapsPig[0] = true;
                    });
            helper.assertTrue(overlapsPig[0],
                    "a query mask containing PAWN finds the proxy although its response mask is NONE");
            helper.succeed();
        });
    }

    @GameTest(template = "part_foundation", batch = "mmWorldSnapshotPawn", timeoutTicks = 100)
    public static void removedEntityProxyLeavesSnapshot(GameTestHelper helper) {
        BlockPos spawn = helper.absolutePos(new BlockPos(2, 2, 2));
        var pig = EntityType.PIG.create(helper.getLevel());
        helper.assertTrue(pig != null, "pig entity can be created");
        pig.moveTo(spawn.getX() + 0.5, spawn.getY(), spawn.getZ() + 0.5);
        helper.getLevel().addFreshEntity(pig);

        helper.runAfterDelay(10, () -> {
            Object bodyObject = ((PhysicsHost) (Object) pig).getPhysicsBody("body");
            helper.assertTrue(bodyObject instanceof PhysicsRigidBody,
                    "ordinary entity has its PAWN physics proxy before removal");
            var body = (PhysicsRigidBody) bodyObject;
            var center = pig.getBoundingBox().getCenter();
            var query = new PhysicsGhostObject(new BoxCollisionShape(new Vector3f(1, 1, 1)));
            query.setPhysicsLocationDp(new Vec3d(center.x, center.y, center.z));
            query.setCollisionGroup(CollisionGroups.PAWN);
            query.setCollideWithGroups(CollisionGroups.PAWN);
            var snapshot = SparkLevel.getPhysicsLevel(helper.getLevel()).getWorld().getWorldSnapshot();
            PhysicsCollisionObject[] snapshotProxy = {null};
            snapshot.contactTest(query, event -> {
                PhysicsCollisionObject a = event.getObjectA();
                PhysicsCollisionObject b = event.getObjectB();
                PhysicsCollisionObject other = a == query ? b : a;
                if (PhysicsBodyExtensionKt.getOwner(other) == pig) snapshotProxy[0] = other;
            });
            helper.assertTrue(snapshotProxy[0] != null,
                    "snapshot contains the entity proxy before removal");

            pig.discard();
            helper.runAfterDelay(10, () -> {
                boolean[] staleProxyPresent = {false};
                snapshot.contactTest(query, event -> {
                    PhysicsCollisionObject a = event.getObjectA();
                    PhysicsCollisionObject b = event.getObjectB();
                    if (a == snapshotProxy[0] || b == snapshotProxy[0]) staleProxyPresent[0] = true;
                });
                helper.assertTrue(!staleProxyPresent[0],
                        "snapshot no longer returns the removed entity proxy");
                helper.succeed();
            });
        });
    }
}
