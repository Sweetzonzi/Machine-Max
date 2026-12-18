package io.github.sweetzonzi.machine_max.common.registry

import com.mojang.serialization.MapCodec
import io.github.sweetzonzi.machine_max.MachineMax
import io.github.sweetzonzi.machine_max.common.mech.projectile.component.effect.WorldEffect
import io.github.sweetzonzi.machine_max.common.mech.projectile.component.guidance.GuidanceLaw
import io.github.sweetzonzi.machine_max.common.mech.target.TargetType
import io.github.sweetzonzi.machine_max.common.score_reward.RewardType

object MMDataRegistries {
    /** 战斗部 / 世界效果 Codec 注册表，按 JSON 中的 "type" 字段分派。 */
    @JvmStatic
    val WORLD_EFFECT_CODEC = MachineMax.REGISTER.registry<MapCodec<out WorldEffect>>("world_effect_codec") {
        it.sync(true).create()
    }
    /** 制导律 Codec 注册表，按 JSON 中的 "type" 字段分派。 */
    @JvmStatic
    val GUIDANCE_LAW_CODEC = MachineMax.REGISTER.registry<MapCodec<out GuidanceLaw>>("guidance_law_codec") {
        it.sync(true).create()
    }
    @JvmStatic
    val REWARD_TYPE = MachineMax.REGISTER.registry<RewardType<*>>("reward_type") {
        it.sync(true).create()
    }
    /** 目标身份类型注册表，网络使用同步编号分派各类型的身份值 StreamCodec。 */
    @JvmStatic
    val TARGET_TYPE = MachineMax.REGISTER.registry<TargetType<*, *>>("target_type") {
        it.sync(true).create()
    }
    @JvmStatic
    fun register() {}
}
