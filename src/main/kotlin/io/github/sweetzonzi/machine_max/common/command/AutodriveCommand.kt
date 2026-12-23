package io.github.sweetzonzi.machine_max.common.command

import cn.solarmoon.spark_core.command.BaseCommand
import com.mojang.brigadier.arguments.DoubleArgumentType
import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.context.CommandContext
import io.github.sweetzonzi.machine_max.common.control.drive.ReferencePath
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicAiSubsystem
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore
import net.minecraft.commands.CommandBuildContext
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.commands.arguments.coordinates.Vec2Argument
import net.minecraft.network.chat.Component
import java.util.Locale

/**
 * 自动驾驶调试命令入口，仅向权限等级达到 4 的命令来源开放。
 *
 * 作用对象是命令来源附近最近的活跃载具（坐在车上时就是这一台）：底盘的 `basic_ai` 在装配体里找，
 * 命令只负责画几何与报读数，定位（控制点、车头方向、入口车速）与收边（包络、余量）都由
 * [BasicAiSubsystem.beginAutopilot] 完成。因此这里不需要知道跟踪律吃什么参数，也不会与游戏内的驾驶环
 * 出现两套起点换算。
 *
 * 席位有人时 AI 会把驾驶让给玩家，想让它自己开就坐到乘客席；让位期间参考留着，离开驾驶位后 AI
 * 从当时的位姿重新接管，可以拿来看交接是否平滑（T8）。第一方内容里的无人车没有座位，
 * 这种情况只需站在车边执行命令。
 */
class AutodriveCommand : BaseCommand("autodrive", 4) {

    override fun putExecution(context: CommandBuildContext) {
        builder.then(
            Commands.literal("line")
                .then(
                    Commands.argument("length", DoubleArgumentType.doubleArg(1.0, 1024.0))
                        .then(
                            Commands.argument("speed", speedArgument())
                                .executes { line(it) }
                        )
                )
        )
        builder.then(
            Commands.literal("circle")
                .then(
                    Commands.argument("radius", DoubleArgumentType.doubleArg(2.0, 500.0))
                        .then(
                            Commands.argument("speed", speedArgument())
                                .executes { circle(it, laps = 1) }
                                .then(
                                    Commands.argument("laps", IntegerArgumentType.integer(1, 20))
                                        .executes { circle(it, IntegerArgumentType.getInteger(it, "laps")) }
                                )
                        )
                )
        )
        builder.then(
            Commands.literal("s")
                .then(
                    Commands.argument("radius", DoubleArgumentType.doubleArg(2.0, 500.0))
                        .then(
                            Commands.argument("speed", speedArgument())
                                .executes { sBend(it) }
                        )
                )
        )
        builder.then(
            Commands.literal("goto")
                .then(
                    Commands.argument("pos", Vec2Argument.vec2())
                        .executes { gotoPos(it, DEFAULT_GOTO_SPEED, null) }
                        .then(
                            Commands.argument("speed", speedArgument())
                                .executes { gotoPos(it, DoubleArgumentType.getDouble(it, "speed"), null) }
                                .then(
                                    Commands.argument("heading", DoubleArgumentType.doubleArg(-360.0, 360.0))
                                        .executes {
                                            gotoPos(
                                                it,
                                                DoubleArgumentType.getDouble(it, "speed"),
                                                Math.toRadians(DoubleArgumentType.getDouble(it, "heading"))
                                            )
                                        }
                                )
                        )
                )
        )
        builder.then(Commands.literal("stop").executes { stop(it) })
        builder.then(Commands.literal("status").executes { status(it) })
    }

    /** 直道：从车控的控制点沿车头方向铺 `length` 米。 */
    private fun line(ctx: CommandContext<CommandSourceStack>): Int {
        val length = DoubleArgumentType.getDouble(ctx, "length")
        return begin(ctx, String.format(Locale.ROOT, "直道 %.1f m", length)) { it.line(length) }
    }

    /**
     * 整圆：起点在控制点、车头方向为切线，圆心在车身右侧或左侧取决于 [ReferencePath.Builder.turn] 的符号。
     *
     * @param laps 圈数，圈数大于 1 时是一段连续的同一曲率弧
     */
    private fun circle(ctx: CommandContext<CommandSourceStack>, laps: Int): Int {
        val radius = DoubleArgumentType.getDouble(ctx, "radius")
        return begin(ctx, String.format(Locale.ROOT, "圆 r=%.1f m ×%d", radius, laps)) {
            it.turn(radius, 2.0 * Math.PI * laps)
        }
    }

    /**
     * 蛇形：进场直道 → 右 90° → 左 90° → 出场直道，两段圆弧的半径相同。
     *
     * 两段的半径都写正数，方向由转角的符号给出（正值为右转）：负半径会被参考构造器当成非法输入拒掉。
     * 两段反向的 90° 让进出场的车头方向一致，整条参考横向平移 `2 × radius`。
     */
    private fun sBend(ctx: CommandContext<CommandSourceStack>): Int {
        val radius = DoubleArgumentType.getDouble(ctx, "radius")
        val straight = 2.0 * radius
        return begin(ctx, String.format(Locale.ROOT, "蛇形 r=%.1f m", radius)) {
            it.line(straight)
                .turn(radius, Math.PI / 2.0)
                .turn(radius, -Math.PI / 2.0)
                .line(straight)
        }
    }

    /**
     * 服务端主线程：按给定几何装一条参考并开始接管行驶。
     *
     * @param label 成功时回报的几何描述
     * @param geometry 在已定位的构造器上追加路段
     * @return 装上参考返回 1，失败返回 0
     */
    private fun begin(
        ctx: CommandContext<CommandSourceStack>,
        label: String,
        geometry: (ReferencePath.Builder) -> ReferencePath.Builder
    ): Int {
        val source = ctx.source
        val ai = targetAi(source) ?: return 0
        val speed = DoubleArgumentType.getDouble(ctx, "speed")
        if (!ai.beginAutopilot({ builder -> geometry(builder) }, speed)) {
            source.sendFailure(Component.literal("装不上这条参考：看服务端日志里的原因（位姿不可用、弯道超过满舵能力或没有车控）。"))
            return 0
        }
        source.sendSuccess({ Component.literal("自动驾驶已接管：$label，名义车速 ${format(speed)} m/s。") }, false)
        return 1
    }

    /** 混合 A* 绕障导航到指定平面坐标（支持相对坐标 `~`），可选车速与目标朝向（度，+X 为 0，向 +Z 为正）。 */
    private fun gotoPos(ctx: CommandContext<CommandSourceStack>, speed: Double, headingRad: Double?): Int {
        val source = ctx.source
        val ai = targetAi(source) ?: return 0
        val pos = Vec2Argument.getVec2(ctx, "pos")
        if (!ai.beginNavigateTo(pos.x.toDouble(), pos.y.toDouble(), headingRad, speed)) {
            source.sendFailure(Component.literal("无法启动导航：车辆下方缺少连续地面、位姿不可用或没有有效车控。"))
            return 0
        }
        val headingText = headingRad?.let { String.format(Locale.ROOT, "，终朝向 %.1f°", Math.toDegrees(it)) } ?: ""
        source.sendSuccess(
            {
                Component.literal(
                    String.format(
                        Locale.ROOT,
                        "混合 A* 导航已启动：目标 (%.1f, %.1f)%s，名义车速 %s m/s。",
                        pos.x.toDouble(), pos.y.toDouble(), headingText, format(speed)
                    )
                )
            },
            false
        )
        return 1
    }

    /** 不再跑参考：先按收尾程序刹车到停，停稳后再把输入交还车控。 */
    private fun stop(ctx: CommandContext<CommandSourceStack>): Int {
        val source = ctx.source
        val ai = targetAi(source) ?: return 0
        if (!ai.beginParking()) {
            source.sendSuccess({ Component.literal("自动驾驶没有接管行驶：没有要收尾的参考。") }, false)
            return 1
        }
        source.sendSuccess({ Component.literal("已接管制动，停稳后交还车控。") }, false)
        return 1
    }

    /** 打印最近一拍的跟踪读数：进度、横向与航向误差、转向、车速指令与实际车速。 */
    private fun status(ctx: CommandContext<CommandSourceStack>): Int {
        val source = ctx.source
        val ai = targetAi(source) ?: return 0
        val navStatus = ai.autopilotNavStatus()
        val navTag = if (navStatus.isNotEmpty()) " [$navStatus]" else ""
        val route = ai.autopilotRoute()
        if (route == null) {
            if (ai.isNavigatingGoto) {
                source.sendSuccess({ Component.literal("自动驾驶：后台规划中$navTag。") }, false)
                return 1
            }
            source.sendSuccess({ Component.literal("自动驾驶：未接管（没有装上的参考）。") }, false)
            return 1
        }
        val snapshot = ai.autopilotSnapshot()
        if (snapshot == null) {
            source.sendSuccess(
                { Component.literal(String.format(Locale.ROOT, "自动驾驶%s：参考 %.1f m，还没跑第一拍。", navTag, route.length())) },
                false
            )
            return 1
        }
        val line = String.format(
            Locale.ROOT,
            "自动驾驶%s：%.1f / %.1f m，横向 %+.2f m，航向 %+.1f°，转向 %+.2f，车速 %.2f / %.2f m/s%s",
            navTag,
            snapshot.progress(), route.length(),
            snapshot.lateralError(),
            Math.toDegrees(snapshot.headingError()),
            snapshot.steer(),
            snapshot.speed(), snapshot.speedLimit(),
            if (snapshot.steerSaturated()) "，转向贴限" else ""
        )
        source.sendSuccess({ Component.literal(line) }, false)
        return 1
    }

    /**
     * 解析要接管的那台载具上的 AI。
     *
     * 两个来源，按确定性排序：执行者正坐着的载具优先；没坐在车上时取附近最近的活跃载具。
     * 第一方内容里的无人车（MUTE-7 一族）没有座位，只能靠第二档命中，所以就近这一档不是兜底而是主路径；
     * 范围要够到跑出去的车——停止与读数都按它找目标，落空时车会按上一拍指令继续跑。
     *
     * @param source 命令来源
     * @return 可驾驶的 AI；附近没有载具、或该载具没有声明 `drive` 块时为 `null`
     */
    private fun targetAi(source: CommandSourceStack): BasicAiSubsystem? {
        val player = source.player
        val vehicle = (player?.vehicle as? MMVehicleEntity)?.vehicleCore ?: nearestVehicle(source)
        if (vehicle == null) {
            source.sendFailure(Component.literal("附近 ${TARGET_RANGE.toInt()} 格内没有活跃载具：先坐到车上，或把车叫到身边。"))
            return null
        }
        val ai = vehicle.subsystemController.allSubsystems
            .filterIsInstance<BasicAiSubsystem>()
            .firstOrNull { it.canDrive() }
        if (ai == null) {
            source.sendFailure(
                Component.literal("载具 ${vehicle.assemblyName} 没有声明 drive 块的 basic_ai，不接管行驶。")
            )
            return null
        }
        return ai
    }

    /**
     * 取命令来源附近最近的活跃载具。
     *
     * @param source 命令来源，取它的位置当圆心
     * @return 最近的一台；`TARGET_RANGE` 格内一台都没有时为 `null`
     */
    private fun nearestVehicle(source: CommandSourceStack): VehicleCore? {
        val origin = source.position
        return ObjectManager.registeredVehicles(source.level)
            .asSequence()
            .filter { ObjectManager.isVehicleActive(it) }
            .filter { it.point(1.0).distanceToSqr(origin) <= TARGET_RANGE * TARGET_RANGE }
            .minByOrNull { it.point(1.0).distanceToSqr(origin) }
    }

    private fun format(value: Double): String = String.format(Locale.ROOT, "%.1f", value)

    /**
     * 名义车速参数：低于 0.5 m/s 时跟踪器的横向增益按最低计算车速折算，高于 60 方块地图上没有意义。
     */
    private fun speedArgument(): DoubleArgumentType = DoubleArgumentType.doubleArg(0.5, 60.0)

    private companion object {
        /**
         * 就近选车的最大距离（格）。
         *
         * 要盖住“车已经跑出去”这种情况：跑完一条直道后车离玩家有整条路那么远，
         * `stop` 与 `status` 必须还找得到它，否则那次停止会落空、车按上一拍指令继续跑。
         */
        const val TARGET_RANGE = 64.0
        const val DEFAULT_GOTO_SPEED = 8.0
    }
}
