package io.github.sweetzonzi.machine_max.common.command

import cn.solarmoon.spark_core.command.BaseCommand
import com.mojang.brigadier.arguments.BoolArgumentType
import com.mojang.brigadier.context.CommandContext
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AiGunnerSubsystem
import net.minecraft.commands.CommandBuildContext
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.network.chat.Component

/**
 * 无人炮手调试命令入口，仅向权限等级达到 4 的命令来源开放。
 */
class AiCommand : BaseCommand("ai", 4) {
    /**
     * 在服务端注册创造模式敌对开关的查询和设置分支。
     *
     * @param context 命令树构建上下文
     */
    override fun putExecution(context: CommandBuildContext) {
        builder.then(
            Commands.literal("hostile")
                .then(
                    Commands.literal("creative_players")
                        .executes { showCreativePlayerHostility(it) }
                        .then(
                            Commands.argument("enabled", BoolArgumentType.bool())
                                .executes { setCreativePlayerHostility(it) }
                        )
                )
        )
    }

    /**
     * 在服务端主线程查询调试开关，仅向执行者反馈当前状态。
     *
     * @param ctx 当前命令上下文，不需要布尔参数
     * @return 命令成功时返回 1
     */
    private fun showCreativePlayerHostility(ctx: CommandContext<CommandSourceStack>): Int {
        val enabled = AiGunnerSubsystem.areCreativePlayersHostile()
        ctx.source.sendSuccess(
            { Component.literal("AI hostility toward creative-mode players: ${if (enabled) "enabled" else "disabled"}.") },
            false
        )
        return 1
    }

    /**
     * 在服务端主线程设置运行期调试开关，不修改存档或配置文件。
     *
     * @param ctx 含有布尔参数 `enabled` 的命令上下文
     * @return 命令成功时返回 1
     */
    private fun setCreativePlayerHostility(ctx: CommandContext<CommandSourceStack>): Int {
        val enabled = BoolArgumentType.getBool(ctx, "enabled")
        AiGunnerSubsystem.setCreativePlayersHostile(enabled)
        ctx.source.sendSuccess(
            { Component.literal("AI hostility toward creative-mode players ${if (enabled) "enabled" else "disabled"}.") },
            false
        )
        return 1
    }
}
