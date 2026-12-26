package io.github.sweetzonzi.machine_max.common.gametest;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileSurfaceHit;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileSurfaceHit.Kind;
import io.github.sweetzonzi.machine_max.network.payload.projectile.ProjectileSurfacePayload;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;

/** 使用实际方块状态表验证表面事件的传输精度和条数限制。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ProjectileSurfacePayloadGameTest {
    /**
     * 主线程往返一批含六个朝向、三档粒子量及四种事件的记录，检查远坐标、负高度和越界条数。
     *
     * @param helper 服务端测试环境
     */
    @GameTest(template = "part_foundation", batch = "mmProjectileWater")
    public static void projectileSurfacePayloadRoundTrip(GameTestHelper helper) {
        var log = Blocks.OAK_LOG.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.X);
        var hits = new ArrayList<ProjectileSurfaceHit>();
        for (int i = 0; i < 128; i++) {
            var kind = Kind.values()[i % 4];
            boolean water = kind == Kind.WATER_ENTRY || kind == Kind.WATER_EXIT;
            var normal = water ? Direction.UP : Direction.from3DDataValue((i / 4) % 6);
            var pos = new Vec3(29_998_901.3125 + i / 16.0, -63.125, -29_998_800.5);
            float scale = switch (i % 3) {
                case 0 -> 0.75f;
                case 1 -> 1.123f;
                default -> 1.30f;
            };
            hits.add(new ProjectileSurfaceHit(pos, Vec3.atLowerCornerOf(normal.getNormal()),
                    new Vec3(-0.5, water && kind == Kind.WATER_EXIT ? 0.125 : -0.125, 0.9).normalize(),
                    water ? Blocks.WATER.defaultBlockState() : log, kind, i % 3, scale, 85_000 + i));
        }
        var payload = new ProjectileSurfacePayload(helper.getLevel().dimension(), hits);
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            ProjectileSurfacePayload.STREAM_CODEC.encode(buf, payload);
            var decoded = ProjectileSurfacePayload.STREAM_CODEC.decode(buf);
            helper.assertTrue(!buf.isReadable() && payload.dimension().equals(decoded.dimension())
                    && decoded.hits().size() == 128, "维度或满批长度错误");
            for (int i = 0; i < hits.size(); i++) {
                var a = hits.get(i);
                var b = decoded.hits().get(i);
                helper.assertTrue(ProjectileSurfacePayload.valid(b) && a.kind() == b.kind() && a.tier() == b.tier()
                        && a.projectileId() == b.projectileId() && a.state() == b.state()
                        && a.normal().equals(b.normal()), "接触类型、材质或方向丢失 " + i);
                helper.assertTrue(a.point().distanceTo(b.point()) <= 0.0035
                        && a.direction().distanceTo(b.direction()) <= 0.007
                        && Math.abs(a.scale() - b.scale()) <= 0.0051, "位置、弹道方向或尺寸误差超限 " + i);
            }
            buf.clear();
            buf.writeByte(129);
            try {
                ProjectileSurfacePayload.STREAM_CODEC.decode(buf);
                helper.fail("超出单包上限的事件必须在分配条目前拒绝");
            } catch (DecoderException expected) {
                helper.succeed();
            }
        } finally {
            buf.release();
        }
    }
}
