package io.github.sweetzonzi.machine_max.common.registry

import io.github.sweetzonzi.machine_max.MachineMax
import io.github.sweetzonzi.machine_max.common.attachment.BlueprintAttachment
import io.github.sweetzonzi.machine_max.common.attachment.ControlPreferenceAttachment
import io.github.sweetzonzi.machine_max.common.attachment.CrewReloadAttachment
import io.github.sweetzonzi.machine_max.common.attachment.LivingEntityEyesightAttachment
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.VehicleData
import io.github.sweetzonzi.machine_max.common.worldgen.PendingVehicleSpawn
import net.minecraft.world.entity.LivingEntity
import net.neoforged.neoforge.common.util.NeoForgeExtraCodecs

object MMAttachments {
    @JvmStatic
    fun register() {
    }

    //实体视线，用于获取看着的载具、部件、连接点等
    @JvmStatic
    val ENTITY_EYESIGHT = MachineMax.REGISTER.attachment {
        id = "entity_eyesight"
        factory = { holder -> LivingEntityEyesightAttachment(holder as LivingEntity) }
    }


    //实体的载具控制偏好
    @JvmStatic
    val CONTROL_PREFERENCE = MachineMax.REGISTER.attachment {
        id = "control_preference"
        factory = { _ -> ControlPreferenceAttachment() }
        copyOnDeath = true
        serializer = ControlPreferenceAttachment.CODEC
    }

    //实体的人工装填能力：有效时间倍率由属性与药水效果现算，本附件只承载"此刻在替哪条作业干活"的认领
    @JvmStatic
    val ENTITY_CREW_RELOAD = MachineMax.REGISTER.attachment {
        id = "crew_reload"
        factory = { holder -> CrewReloadAttachment(holder as LivingEntity) }
    }

    //实体保存的蓝图与研发点
    @JvmStatic
    val BLUEPRINT = MachineMax.REGISTER.attachment {
        id = "blueprint"
        factory = { _ -> BlueprintAttachment(0) }
        copyOnDeath = true
        serializer = BlueprintAttachment.CODEC
    }

    //世界的载具列表，用于保存、加载和管理世界中的载具
    @JvmStatic
    val LEVEL_VEHICLES = MachineMax.REGISTER.attachment {
        id = "level_vehicles"
        factory = { _ -> mutableSetOf<VehicleData>() }
        serializer = NeoForgeExtraCodecs.setOf(VehicleData.CODEC).xmap({ it }, ObjectManager::vehiclesForDisk)
    }

    // 结构放置写入的区块待办，由服务端生成载具后消费。
    @JvmStatic
    val CHUNK_VEHICLE_SPAWNS = MachineMax.REGISTER.attachment {
        id = "chunk_vehicle_spawns"
        factory = { _ -> emptyList<PendingVehicleSpawn>() }
        serializer = PendingVehicleSpawn.CODEC.listOf()
    }
}
