package io.github.sweetzonzi.machine_max.common.registry

import io.github.sweetzonzi.machine_max.common.command.AiCommand
import io.github.sweetzonzi.machine_max.common.command.AutodriveCommand
import io.github.sweetzonzi.machine_max.common.command.DebugCommand
import io.github.sweetzonzi.machine_max.common.command.ExplosionCommand
import io.github.sweetzonzi.machine_max.common.command.PartCommand
import io.github.sweetzonzi.machine_max.common.command.PhysicsTestCommand
import io.github.sweetzonzi.machine_max.common.command.ResearchCommand
import io.github.sweetzonzi.machine_max.common.command.VehicleCommand
import net.minecraft.commands.Commands
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.event.RegisterCommandsEvent

object MMCommands {
    /**
     * 在服务端构建并登记 `/mm` 根命令及各功能分支。
     *
     * @param event 提供命令派发器和构建上下文的注册事件
     */
    private fun reg(event: RegisterCommandsEvent) {
        event.dispatcher.register(
            Commands.literal("mm")
                .then(VehicleCommand().create(event.buildContext))
                .then(AiCommand().create(event.buildContext))
                .then(AutodriveCommand().create(event.buildContext))
                .then(ResearchCommand().create(event.buildContext))
                .then(DebugCommand().create(event.buildContext))
                .then(PartCommand().create(event.buildContext))
                .then(PhysicsTestCommand().create(event.buildContext))
                .then(ExplosionCommand().create(event.buildContext))
        )
    }

    @JvmStatic
    fun register() {
        NeoForge.EVENT_BUS.addListener(::reg)
    }
}
