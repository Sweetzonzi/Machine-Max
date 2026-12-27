package io.github.sweetzonzi.machine_max.common.registry

import io.github.sweetzonzi.machine_max.MachineMax
import io.github.sweetzonzi.machine_max.common.mech.subsystem.LauncherAmmo
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AmmoRef
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ReloadJobProgress
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity
import net.minecraft.network.codec.ByteBufCodecs
import net.minecraft.network.syncher.EntityDataSerializer
import java.util.Optional

/**
 * 自定义 `SynchedEntityData` 序列化器。
 *
 * 序列化器必须注册进 NeoForge 的受管注册表 `NeoForgeRegistries.ENTITY_DATA_SERIALIZERS`，
 * 而不是原版表：原版入口 `EntityDataSerializers.registerSerializer` 对 mod 直接抛异常，
 * 因为那张表是普通的自增身份表、两端 id 没有保障。NeoForge 注册表是 `sync(true)` 的受管注册表，
 * 两端内容一致，线号由 `256 + 注册表内 id` 换算得出（原版序列化器占用 0~255）。
 *
 * **实例与注册项必须是同一个对象**：`SynchedEntityData.defineId` 在子系统类的静态初始化里执行，
 * 那一刻 `DeferredHolder` 尚未绑定，所以下面先建好单例、注册时用 `factory` 把它交出去。
 * 注册表按实例身份查 id，两端取到不同实例就会写出 -1 并抛 `Unregistered serializer`。
 *
 * 注册时机：由 [MachineMax] 构造器调用 [register]（与其它注册文件并列），早于任何子系统实例的创建。
 */
object MMEntityDataSerializers {

    /** 触发本 object 初始化，注册随之发生。 */
    @JvmStatic
    fun register() {
    }

    /**
     * 弹药端身份：宿主 SubPart 的 int ID + 子系统在该子零件声明序中的位置。
     *
     * 传输开销为两个变长整数；空值用 [AmmoRef.NONE] 表达。
     * 这个值只在一次会话内指认同一台机器（服务端创建载体时分配 SubPart ID，随载具数据下发），
     * 来源关系本身不持久化，因此不需要重启后仍然有效。
     */
    @JvmStatic
    val AMMO_REF: EntityDataSerializer<AmmoRef> =
        EntityDataSerializer.forValueType(AmmoRef.STREAM_CODEC)

    @JvmStatic
    val AMMO_STATE: EntityDataSerializer<LauncherAmmo.State> =
        EntityDataSerializer.forValueType(LauncherAmmo.State.CODEC)

    @JvmStatic
    val BELT_DISPLAY: EntityDataSerializer<LauncherAmmo.Display> =
        EntityDataSerializer.forValueType(LauncherAmmo.Display.CODEC)

    /** 本管的装填显示样本。 */
    @JvmStatic
    val OPTIONAL_RELOAD_JOB_PROGRESS: EntityDataSerializer<Optional<ReloadJobProgress>> =
        EntityDataSerializer.forValueType(ByteBufCodecs.optional(ReloadJobProgress.STREAM_CODEC))

    /**
     * 可空目标身份（`Optional<TargetIdentity>`）。
     *
     * 空值表示座位当前没有锁定目标，用 [Optional.empty] 表达而不是在身份值里另设哨兵；
     * 非空时先写同步目标类型注册表的变长编号，再由对应 `TargetType` 的身份编解码器写类型专属字段。
     * 两端各按本地 Level 解析成目标对象，不把目标实体或可变传感器状态放进同步值。
     *
     * 座位把该访问器定义在乘员 id 之后，其后的装填候选访问器编号按定义顺序排列；
     * 定义顺序变化必须同时提升 `sync` 协议版本，保证两端按同一份访问器表解码。
     */
    @JvmStatic
    val OPTIONAL_TARGET_IDENTITY: EntityDataSerializer<Optional<TargetIdentity>> =
        EntityDataSerializer.forValueType(ByteBufCodecs.optional(TargetIdentity.STREAM_CODEC))

    init {
        MachineMax.REGISTER.entityDataSerializer<AmmoRef> {
            id = "ammo_ref"
            factory = { AMMO_REF }
        }
        MachineMax.REGISTER.entityDataSerializer<LauncherAmmo.State> {
            id = "ammo_state"
            factory = { AMMO_STATE }
        }
        MachineMax.REGISTER.entityDataSerializer<LauncherAmmo.Display> {
            id = "belt_display"
            factory = { BELT_DISPLAY }
        }
        MachineMax.REGISTER.entityDataSerializer<Optional<ReloadJobProgress>> {
            id = "optional_reload_job_progress"
            factory = { OPTIONAL_RELOAD_JOB_PROGRESS }
        }
        MachineMax.REGISTER.entityDataSerializer<Optional<TargetIdentity>> {
            id = "optional_target_identity"
            factory = { OPTIONAL_TARGET_IDENTITY }
        }
    }
}
