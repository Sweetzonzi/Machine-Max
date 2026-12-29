package io.github.sweetzonzi.machine_max.common.attachment;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.physics.PhysicsHelperKt;
import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.bullet.collision.PhysicsCollisionEvent;
import com.jme3.bullet.collision.PhysicsCollisionListener;
import com.jme3.bullet.collision.PhysicsCollisionObject;
import com.jme3.bullet.collision.PhysicsRayTestResult;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.objects.PhysicsGhostObject;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.InteractBox;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.InteractBoxes;
import io.github.sweetzonzi.machine_max.network.payload.SubsystemInteractPayload;
import io.github.sweetzonzi.machine_max.util.MMMath;
import lombok.Getter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.EntityTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArraySet;

@Getter
@EventBusSubscriber(modid = MachineMax.MOD_ID)
public class LivingEntityEyesightAttachment implements PhysicsCollisionListener {

    /**
     * 视野射线忽略的碰撞组。
     * <p>
     * 射线查询本身不检查碰撞掩码（原生射线回调只覆写 {@code addSingleResult}），
     * 可见范围完全由调用方决定，因此这里显式列出不应进入视线判定的组：
     * 投射物的运动学触发体（{@link CollisionGroups#PROJECTILE}）只是供命中检测
     * 使用的可探测体积，路过的投射物不应成为视线目标列表的一员。
     */
    private static final Set<Integer> EYESIGHT_IGNORED_GROUPS = Set.of(CollisionGroups.PROJECTILE);

    public final LivingEntity owner;
    public final PhysicsGhostObject trigger;
    private Vector3f startPos;
    private Vector3f view;
    private Vector3f endPos;
    private final ConcurrentMap<PhysicsRigidBody, PhysicsRayTestResult> targetBodies = new ConcurrentHashMap<>(2);
    private final List<PhysicsRigidBody> sortedTargetBodies = new LinkedList<>();
    private final HashMap<PhysicsRigidBody, PhysicsRayTestResult> targetBodyCache = new HashMap<>(2);
    private final CopyOnWriteArraySet<PhysicsRigidBody> sortedTargetBodyCache = new CopyOnWriteArraySet<>();
    private final CopyOnWriteArraySet<Object> sortedTargets = new CopyOnWriteArraySet<>();//刚体的持有者而非刚体本身
    private final CopyOnWriteArraySet<Object> sortedTargetCache = new CopyOnWriteArraySet<>();
    private final CopyOnWriteArraySet<InteractBox> fastInteractBoxes = new CopyOnWriteArraySet<>();
    private final CopyOnWriteArraySet<InteractBox> fastInteractBoxCache = new CopyOnWriteArraySet<>();
    private double eyesightRange;

    public LivingEntityEyesightAttachment(LivingEntity entity) {
        this.owner = entity;
        var boundingBox = entity.getBoundingBox();
        BoxCollisionShape shape = new BoxCollisionShape((float) (boundingBox.getXsize() * 0.5f), (float) (boundingBox.getYsize() * 0.5f), (float) (boundingBox.getZsize() * 0.5f));
        this.trigger = new PhysicsGhostObject(shape);
        this.trigger.setPhysicsLocation(PhysicsHelperKt.toBVector3f(entity.getPosition(1f)));
        this.trigger.setCollisionGroup(CollisionGroups.TRIGGER);
        this.trigger.setCollideWithGroups(CollisionGroups.TRIGGER);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onTick(EntityTickEvent.Post event) {
        if (event.getEntity() instanceof LivingEntity entity && entity.hasData(MMAttachments.getENTITY_EYESIGHT().get())) {
            Level level = entity.level();
            LivingEntityEyesightAttachment eyesight = entity.getData(MMAttachments.getENTITY_EYESIGHT().get());
            eyesight.eyesightRange = entity.getAttributeValue(Attributes.ENTITY_INTERACTION_RANGE);//更新射线距离
            if (eyesight.eyesightRange <= 0) return;
            eyesight.startPos = PhysicsHelperKt.toBVector3f(entity.getEyePosition());
            eyesight.view = PhysicsHelperKt.toBVector3f(entity.getForward().normalize().scale(eyesight.eyesightRange));
            eyesight.endPos = eyesight.startPos.add(eyesight.view);
            SparkLevel.getPhysicsLevel(level).submitImmediateTask(PPhase.PRE, () -> {
                eyesight.trigger.setPhysicsLocation(PhysicsHelperKt.toBVector3f(entity.getPosition(1f)));
                eyesight.targetBodies.clear();//清空射线检测结果列表
                eyesight.sortedTargetBodies.clear();//清空排序后的射线检测结果列表
                eyesight.sortedTargets.clear();//清空排序后的射线检测结果列表
                var rayTestResults = SparkLevel.getPhysicsLevel(level).getWorld().rayTest(eyesight.startPos, eyesight.endPos);
                for (PhysicsRayTestResult result : rayTestResults) {
                    PhysicsCollisionObject object = result.getCollisionObject();
                    if (object instanceof PhysicsRigidBody body
                            && !EYESIGHT_IGNORED_GROUPS.contains(body.getCollisionGroup())
                            && PhysicsBodyExtensionKt.getOwner(body) != null
                            && PhysicsBodyExtensionKt.getOwner(body) != entity) {//如果射线命中物体是刚体
                        // 子形状过滤与拾取共用同一套规则：跳过轮胎辅助球体与未激活碰撞箱，索引严格校验
                        if (PhysicsBodyExtensionKt.getOwner(body) instanceof SubPart subPart
                                && subPart.findPickableHitBox(result.triangleIndex()) == null) continue;
                        eyesight.targetBodies.put(body, result);//将射线命中物体和相应信息存入targets列表
                        eyesight.sortedTargetBodies.add(body);//将射线命中物体加入sortedTargets列表
                        if (PhysicsBodyExtensionKt.getOwner(body) instanceof InteractBoxes interactBoxes) {
                            InteractBox interactBox = interactBoxes.findInteractBox(result.triangleIndex());
                            // 物理线程只判几何：门控与目标可用性都要读主线程状态，统一留到主线程的选取里判。
                            if (interactBox != null && interactBox.interactMode == InteractBox.InteractMode.ACCURATE)
                                eyesight.sortedTargets.add(interactBox);
                        } else {
                            eyesight.sortedTargets.add(PhysicsBodyExtensionKt.getOwner(body));
                        }
                    }
                }
                eyesight.sortedTargetBodyCache.clear();
                eyesight.sortedTargetBodyCache.addAll(eyesight.sortedTargetBodies);
                eyesight.targetBodyCache.clear();
                eyesight.targetBodyCache.putAll(eyesight.targetBodies);
                eyesight.sortedTargetCache.clear();
                eyesight.sortedTargetCache.addAll(eyesight.sortedTargets);
                eyesight.fastInteractBoxes.clear();//清空交互判定区列表
                SparkLevel.getPhysicsLevel(level).getWorld().contactTest(eyesight.trigger, eyesight);
                SparkLevel.getPhysicsLevel(level).submitImmediateTask(PPhase.POST, () -> {
                    eyesight.fastInteractBoxCache.clear();
                    eyesight.fastInteractBoxCache.addAll(eyesight.fastInteractBoxes);
                    return null;
                });
                return null;
            });
        }
    }

    @Override
    public void collision(PhysicsCollisionEvent event) {
        PhysicsCollisionObject interactHitBox;
        int interactBoxIndex;
        if (event.getObjectA() == this.trigger) {
            interactHitBox = event.getObjectB();
            interactBoxIndex = event.getIndex1();
        } else if (event.getObjectB() == this.trigger) {
            interactHitBox = event.getObjectA();
            interactBoxIndex = event.getIndex0();
        } else return;//事件与交互判定无关时提前返回
        if (PhysicsBodyExtensionKt.getOwner(interactHitBox) instanceof InteractBoxes interactBoxes) {
            InteractBox interactBox = interactBoxes.getInteractBox(interactBoxIndex);
            if (interactBox != null) {
                InteractBox.InteractMode mode = interactBox.interactMode;
                if (mode == InteractBox.InteractMode.FAST) {
                    this.fastInteractBoxes.add(interactBox);
                }
            }
        }
    }

    /**
     * 获取指向的最近的尚未被占用的部件连接点，如果没有则返回null
     *
     * @return 线段命中的最近的尚未被占用的部件连接点
     */
    public AbstractConnector getEmptyConnector() {
        if (!sortedTargetBodyCache.isEmpty()) {
            for (PhysicsRigidBody body : sortedTargetBodyCache) {
                if (PhysicsBodyExtensionKt.getOwner(body) instanceof SubPart subPart && targetBodyCache.get(body) instanceof PhysicsRayTestResult rayTestResult) {//如果射线命中物体是部件
                    Vector3f hitPoint = PhysicsHelperKt.toBVector3f(owner.position()
                            .add(0, owner.getEyeHeight(), 0)
                            .add(owner.getViewVector(1).normalize().scale(this.eyesightRange * rayTestResult.getHitFraction())));
                    return nearestEmptyConnector(subPart, point -> {
                        var bodyForPoint = point.body;
                        return bodyForPoint == null ? Double.POSITIVE_INFINITY
                                : bodyForPoint.getPhysicsLocation(null).subtract(hitPoint).lengthSquared();
                    });
                } else if (PhysicsBodyExtensionKt.getOwner(body) instanceof AbstractConnector connector)
                    return connector;
            }
        }
        return null;
    }

    /** 装配和补土共用空闲外接点筛选；按命中点距离排序，等距时保留声明顺序。 */
    @Nullable
    public static AbstractConnector nearestEmptyConnector(SubPart host,
            java.util.function.ToDoubleFunction<AbstractConnector> distanceSquared) {
        AbstractConnector nearest = null;
        double best = Double.POSITIVE_INFINITY;
        for (var point : host.orderedConnectors()) {
            // 补土可直接使用刚创建的局部孔位，不要求触发体已加入物理世界。
            if (point.internal || point.hasPart()) continue;
            double distance = distanceSquared.applyAsDouble(point);
            if (distance < best) {
                best = distance;
                nearest = point;
            }
        }
        return nearest;
    }

    /**
     * 获取指向的最近的已连接的部件连接点，如果没有则返回null
     *
     * @return 线段命中的最近的已连接的部件连接点
     */
    public AbstractConnector getAttachedConnector() {
        if (!sortedTargetBodyCache.isEmpty()) {
            for (PhysicsRigidBody body : sortedTargetBodyCache) {
                if (PhysicsBodyExtensionKt.getOwner(body) instanceof SubPart subPart && targetBodyCache.get(body) instanceof PhysicsRayTestResult rayTestResult) {//如果射线命中物体是部件
                    rayTestResult.getHitFraction();//获取距离命中点最近的可用部件接口
                    Vector3f hitPoint = PhysicsHelperKt.toBVector3f(owner.position()
                            .add(0, owner.getEyeHeight(), 0)
                            .add(owner.getViewVector(1).normalize().scale(this.eyesightRange * rayTestResult.getHitFraction())));
                    AbstractConnector result = null;
                    float distance = Float.MAX_VALUE;
                    for (AbstractConnector connector : subPart.orderedConnectors()) {
                        if (!connector.internal && connector.hasPart()) {
                            Vector3f attachPos = MMMath.relPointWorldPos(connector.offsetFromMassCenter.getTranslation(), subPart.body);
                            float dist = attachPos.subtract(hitPoint).lengthSquared();
                            if (dist < distance) {//如果距离更近
                                distance = dist;//更新距离
                                result = connector;//更新结果
                            }
                        }
                    }
                    return result;
                } else if (PhysicsBodyExtensionKt.getOwner(body) instanceof AbstractConnector connector)
                    return connector;
            }
        }
        return null;
    }

    /**
     * 获取指向的最近的零件，如果没有则返回null
     *
     * @return 线段命中的最近的零件
     */
    public SubPart getSubPart() {
        if (!sortedTargetBodyCache.isEmpty()) {
            for (PhysicsRigidBody body : sortedTargetBodyCache) {
                if (PhysicsBodyExtensionKt.getOwner(body) != null && PhysicsBodyExtensionKt.getOwner(body) instanceof SubPart part) {
                    return part;
                }
            }
        }
        return null;
    }

    /**
     * 获取指向的最近的带轮面的零件，忽略车体等没有轮半径的部件。
     *
     * <p>射线会返回沿线的所有命中体；即使车体先被命中，也会继续找到后面的轮子。
     * 用于履带铺设这类“只认轮子”的选择，避免被大型碰撞箱挡住。</p>
     *
     * @return 线段命中的最近的、{@code getMaxWheelRadius() > 0} 的零件
     */
    public SubPart getWheelSubPart() {
        if (!sortedTargetBodyCache.isEmpty()) {
            for (PhysicsRigidBody body : sortedTargetBodyCache) {
                if (PhysicsBodyExtensionKt.getOwner(body) instanceof SubPart part
                        && part.getMaxWheelRadius() > 0f) {
                    return part;
                }
            }
        }
        return null;
    }

    /**
     * 获取命中点坐标
     *
     * @param result 射线检测结果
     * @return 命中点坐标
     */
    public Vector3f getHitPoint(PhysicsRayTestResult result) {
        return startPos.add(view.mult(result.getHitFraction()));
    }

    /**
     * 获取命中点坐标
     *
     * @param hitFraction 命中点距离起点的比例
     * @return 命中点坐标
     */
    public Vector3f getHitPoint(float hitFraction) {
        return startPos.add(view.mult(hitFraction));
    }

    /**
     * 获取指向的最近的实体，如果没有则返回null
     *
     * @return 线段命中的最近的实体
     */
    public Entity getEntity() {
        if (!sortedTargetBodyCache.isEmpty()) {
            for (PhysicsRigidBody body : sortedTargetBodyCache) {
                if (PhysicsBodyExtensionKt.getOwner(body) != null && PhysicsBodyExtensionKt.getOwner(body) instanceof Entity entity) {
                    return entity;
                }
            }
        }
        return null;
    }

    /**
     * 获取射线检测命中的零件的碰撞箱，如果没有则返回null
     *
     * @return 射线检测命中的零件的碰撞箱
     */
    @Nullable
    public HitBox getHitBox() {
        HitBox result = null;
        for (PhysicsRigidBody body : sortedTargetBodyCache) {
            if (PhysicsBodyExtensionKt.getOwner(body) != null && PhysicsBodyExtensionKt.getOwner(body) instanceof SubPart subPart) {
                result = subPart.getHitBox(getTargetBodyCache().get(body).triangleIndex());
            }
        }
        return result;
    }

    public InteractBox getAccurateInteractBox() {
        if (!sortedTargetCache.isEmpty()) {
            for (Object owner : sortedTargetCache) {
                if (owner instanceof InteractBox interactBox
                        && interactBox.interactMode == InteractBox.InteractMode.ACCURATE && interactBox.canInteract()) {
                    return interactBox;
                } else if (owner instanceof AbstractConnector) {
                    continue;
                } else return null;
            }
        }
        return null;
    }

    public InteractBox getFastInteractBox() {
        if (!fastInteractBoxCache.isEmpty()) {
            for (InteractBox interactBox : fastInteractBoxCache) {
                if (interactBox.canInteract()) {
                    return interactBox;
                }
            }
        }
        return null;
    }


    /**
     * 主线程为提示、按键冲突处理和实际交互选取同一目标，优先使用准星指向的交互区。
     *
     * @return 可用的精确或快速交互区，两者均未命中时返回 null
     */
    @Nullable
    public InteractBox getPreferredInteractBox() {
        InteractBox accurate = getAccurateInteractBox();
        return accurate != null ? accurate : getFastInteractBox();
    }

    /** 客户端主线程向服务端请求与选定的交互区互动。 */
    public void clientInteract() {
        InteractBox interactBox = getPreferredInteractBox();
        if (interactBox != null) {
            PacketDistributor.sendToServer(new SubsystemInteractPayload(interactBox.subPart.getId(), interactBox.name));
        }
    }
}
