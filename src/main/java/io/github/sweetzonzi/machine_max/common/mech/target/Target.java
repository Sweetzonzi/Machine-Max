package io.github.sweetzonzi.machine_max.common.mech.target;

import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * 可以被单独选中的目标，如整辆载具、载具上的某个碰撞箱或原版实体。
 *
 * <p>{@code VehicleCore} 与 {@code HitBox} 等领域对象直接实现它；原版实体通过 Mixin
 * 实现 {@link EntityTarget}。主线程与物理线程分别从所属时间轴取样。</p>
 *
 * <p>{@code Target} 表示「可被锁定的对象类别」，不表示「对本传感器可锁」；某部传感器锁不上
 * 某个目标是传感器的判定，不是目标的属性。</p>
 *
 * <p>本接口留在共通代码里：实现中不得引用客户端类。</p>
 */
public interface Target {

    /** 返回描述此目标身份编码与解析规则的已注册类型。 */
    TargetType<? extends Target, ? extends TargetIdentity> type();

    /** 显示名。 */
    Component label();

    /**
     * 真值点，世界坐标（米）。
     *
     * <p>主线程显示与低频取点使用此入口。传感器估计值独立于目标真值。</p>
     *
     * <p>点随刚体每 tick 更新，逐帧绘制必须带插值系数，否则标记会比画面里的载具慢半拍地跳。
     * 按 tick 使用（例如每 tick 上报一次的瞄准点）传 {@code 1}，即当 tick 末的状态。</p>
     *
     * @param partialTick 上一 tick 到本 tick 的插值系数，通常取 {@code DeltaTracker} 的
     *                    {@code getGameTimeDeltaPartialTick(false)}
     */
    Vec3 point(Number partialTick);

    /**
     * 主线程取得瞄准点及速度。锁定权限由观察源另行判断。
     * @param partialTick 呈现插值比例 0 至 1，逻辑判定传 1
     * @param out 调用方复用的样本，仅成功时消费
     * @return 位置有效时为真，速度可单独未知
     */
    boolean sample(float partialTick, TargetSample out);

    /**
     * 服务端物理线程读取本批快照或本子步刚体。不得回调主线程入口。
     * @param out 调用方已设好批次的复用样本
     * @return 本批有效且位置有限时为真，失败时不得消费残值
     */
    boolean samplePhysics(TargetSample out);

    /**
     * 对象侧此刻仍可作为锁定目标。
     *
     * <p>这是状态而非类型：被摧毁、被条件关闭、宿主部件已移除时返回 {@code false}。
     * 锁定方每 tick 校验一次，不缓存布尔值。</p>
     */
    boolean isLockable();

    /**
     * 目标朝给定观察方向呈现的特征线性尺寸，单位为世界格。
     *
     * <p>返回值为正对观察者的投影轮廓面积之平方根，不是体积、最长边或包围盒对角线。
     * 载具与命中框按自身几何的有向包围盒投影；原版实体按世界轴对齐包围盒投影；没有几何
     * 或几何退化的实现返回 {@code 0}，由观察者的获取求值映射为中性视觉系数 {@code 1}。</p>
     *
     * @param toViewer 从目标指向观察视点的世界方向，允许未归一化；零向量或非有限值按无有效方向处理
     * @return 有限且大于 {@code 0} 的特征线性尺寸，单位为格；无有效几何或方向时返回 {@code 0}
     */
    default double visualExtent(@Nullable Vec3 toViewer) {
        return 0.0;
    }
}
