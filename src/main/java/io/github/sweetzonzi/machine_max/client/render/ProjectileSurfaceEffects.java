package io.github.sweetzonzi.machine_max.client.render;

import cn.solarmoon.spark_core.particle.client.ParticleArray;
import cn.solarmoon.spark_core.particle.client.ParticleDefinitionLoader;
import cn.solarmoon.spark_core.particle.client.ParticleEmitterManager;
import cn.solarmoon.spark_core.particle.client.ParticleMolangEnvironment;
import cn.solarmoon.spark_core.particle.common.ParticleEmitterInstance;
import cn.solarmoon.spark_core.particle.common.data.IEmitterComponent;
import cn.solarmoon.spark_core.particle.common.data.ParticleEffectDefinition;
import cn.solarmoon.spark_core.particle.common.data.ParticlePreset;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileSurfaceHit;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileSurfaceHit.Kind;
import io.github.sweetzonzi.machine_max.util.mechanic.ArmorUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.client.ParticleStatus;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.TerrainParticle;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.Tags;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

import java.util.ArrayList;
import java.util.Arrays;

/**
 * 客户端主线程在暴露表面播放瞬时粒子。单次命中共享外法线、切向速度、档位与距离衰减。
 * 发射器只负责出生，抛射轨迹留在世界空间。数量和发射器数分别设上限，约束密集命中。
 */
public final class ProjectileSurfaceEffects {
    private static final int[] CHIPS = {4, 9, 18};
    private static final double SURFACE_OFFSET = 0.04;
    private static final int RANGE = 112;
    private static long tick = Long.MIN_VALUE;
    private static int particlesLeft;
    private static int emittersLeft;

    private enum Layer {
        DUST("impact_dust", 4, 11, 28),
        EJECTA("impact_ejecta", 19, 40, 62),
        SPARK("impact_spark", 5, 13, 26),
        PLUME("impact_plume", 14, 28, 61),
        MIST("impact_mist", 1, 3, 6),
        DROP("impact_drop", 13, 24, 52),
        FOAM("impact_foam", 4, 8, 14);

        final ResourceLocation id;
        final int[] counts;

        /**
         * 客户端加载资源标识与三档瞬发量。
         *
         * @param path 粒子定义名称
         * @param small 小型效果的粒子数
         * @param medium 中型效果的粒子数
         * @param large 大型效果的粒子数
         */
        Layer(String path, int small, int medium, int large) {
            this.id = ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, path);
            this.counts = new int[]{small, medium, large};
        }
    }

    private final ClientLevel level;
    private final Vec3 origin;
    private final Vec3 normal;
    private final Vec3 tangent;
    private final Quaternionf orientation;
    private final boolean exit;
    private final int tier;
    private final float scale;
    private final float density;

    /**
     * 客户端主线程以外法线为局部 +Z，分离切向分量供各层独立控制前倾和漂移。
     * 穿出固体时喷射锥直接对准出射方向，切向分量置零以免重复偏转。
     *
     * @param level 当前客户端世界
     * @param hit 服务端确认的命中表面和飞行方向
     * @param density 视距及粒子选项决定的数量系数，范围 (0, 1]
     */
    private ProjectileSurfaceEffects(ClientLevel level, ProjectileSurfaceHit hit, float density) {
        this.level = level;
        normal = hit.normal().normalize();
        var d = hit.direction().normalize();
        boolean forward = hit.kind() == Kind.BLOCK_EXIT && d.dot(normal) > 0;
        var axis = forward ? d : normal;
        tangent = forward ? Vec3.ZERO : d.subtract(normal.scale(d.dot(normal)));
        orientation = new Quaternionf().rotationTo(0, 0, 1, (float) axis.x, (float) axis.y, (float) axis.z);
        exit = hit.kind() == Kind.BLOCK_EXIT || hit.kind() == Kind.WATER_EXIT;
        tier = hit.tier();
        scale = hit.scale();
        this.density = density;
        origin = hit.point().add(normal.scale(SURFACE_OFFSET));
    }

    /**
     * 客户端主线程处理一次表面事件。使用命中时的材质，方块被雕空也能正确取色。
     *
     * @param level 接收事件的世界，非当前客户端世界时忽略
     * @param hit 已解码的命中事件，档位 0 至 2
     */
    public static void play(Level level, ProjectileSurfaceHit hit) {
        if (!(level instanceof ClientLevel client)) return;
        var mc = Minecraft.getInstance();
        if (mc.level != client) return;
        var mode = mc.options.particles().get();
        if (mode == ParticleStatus.MINIMAL) return;
        double distance = mc.gameRenderer.getMainCamera().getPosition().distanceTo(hit.point());
        if (distance > RANGE || !client.hasChunkAt(BlockPos.containing(hit.point()))) return;
        boolean reduced = mode == ParticleStatus.DECREASED;
        if (tick != client.getGameTime()) {
            tick = client.getGameTime();
            particlesLeft = reduced ? 96 : 256;
            emittersLeft = reduced ? 8 : 18;
        }
        if (particlesLeft == 0) return;
        float density = (reduced ? 0.45f : 1f) * (float) Math.clamp((128 - distance) / 96, 0.25, 1);
        var effect = new ProjectileSurfaceEffects(client, hit, density);
        if (hit.kind() == Kind.WATER_ENTRY || hit.kind() == Kind.WATER_EXIT) {
            // 高柱与低冠各有独立的抛射速度分布。泡沫只在水面扩散。
            effect.burst(Layer.PLUME, null, 0, 1, 0);
            effect.burst(Layer.DROP, null, 0, 1, effect.exit ? 1.85 : 0.95);
            if (distance < 64) effect.burst(Layer.FOAM, null, 0, 1, 0.25);
            // 减少粒子档每刻只有 8 个发射器，省下水雾名额供同刻的水柱使用。
            if (!reduced && distance < 48) effect.burst(Layer.MIST, null, 0, 1, 0.35);
        } else {
            effect.solid(hit, distance);
        }
    }

    /**
     * 客户端主线程按命中材质抛出碎屑。暴露表面的高抛和低抛共用一个发射器。
     * 水下只生成原生碎屑。玻璃和湿泥没有浮尘，金属伴随火星。
     *
     * @param hit 方块表面事件
     * @param distance 相机到命中点的距离，格
     */
    private void solid(ProjectileSurfaceHit hit, double distance) {
        var state = hit.state();
        var pos = BlockPos.containing(hit.point().subtract(normal.scale(0.03)));
        boolean metal = ArmorUtil.isProjectileMetal(state);
        var sound = state.getSoundType();
        boolean glass = state.is(Tags.Blocks.GLASS_BLOCKS) || state.is(Tags.Blocks.GLASS_PANES)
                || sound == SoundType.GLASS;
        var outside = BlockPos.containing(origin);
        boolean submerged = !level.getFluidState(outside).isEmpty();
        boolean mud = state.is(Blocks.MUD) || state.is(Blocks.MUDDY_MANGROVE_ROOTS) || sound == SoundType.MUD;
        boolean sand = state.is(BlockTags.SAND) || state.is(Tags.Blocks.SANDS)
                || sound == SoundType.SAND || sound == SoundType.SOUL_SAND;
        boolean loose = !submerged && !glass && !metal && (mud || sand || state.is(BlockTags.DIRT)
                || state.is(Blocks.DIRT_PATH) || state.is(Blocks.FARMLAND) || state.is(Tags.Blocks.GRAVELS)
                || sound == SoundType.GRAVEL || sound == SoundType.ROOTED_DIRT);
        var tint = !submerged && emittersLeft > 0 ? DustTint.fromBlock(state) : null;
        if (!submerged) {
            // 图集每行高 8 像素，依次是水花、砂土、湿泥、硬质碎片和散落水滴。
            int row = mud ? 16 : loose ? 8 : 24;
            float amount = loose ? 1 : metal ? 0.36f : 0.62f;
            burst(Layer.EJECTA, tint, row, amount, 0);
        }
        if (distance < 48 && distance > 0.5) {
            scatter(state, pos, count(CHIPS[tier], metal ? 0.35f : loose && !mud ? 0.55f : 1));
        }
        if (submerged || glass || mud) return;
        if (metal) {
            burst(Layer.SPARK, null, 0, 1, 3);
            return;
        }
        boolean snow = state.is(BlockTags.SNOW) || sound == SoundType.SNOW || sound == SoundType.POWDER_SNOW;
        boolean organic = state.is(BlockTags.PLANKS) || state.is(BlockTags.LOGS)
                || state.is(BlockTags.LEAVES) || state.is(BlockTags.WOOL) || sound == SoundType.WOOD;
        float amount = sand ? 1.25f : organic ? 0.35f : 1;
        if (loose) amount *= 0.55f;
        if (level.isRainingAt(outside)) amount *= 0.4f;
        burst(Layer.DUST, tint, sand ? 0 : snow ? 16 : 8, amount, 1.9);
    }

    /**
     * 客户端主线程按剩余预算分配本层数量。同档出口的名义数量为入口的 1.3 倍。
     *
     * @param nominal 满额粒子数
     * @param amount 材质影响的数量倍率
     * @return 可分配粒子数，全局预算耗尽时为 0
     */
    private int count(int nominal, float amount) {
        return Math.min(particlesLeft, Math.max(1, Math.round(nominal * amount * density * (exit ? 1.3f : 1f))));
    }

    /**
     * 客户端主线程抛出方块碎屑。出口速度集中于弹道，入口沿外法线向四周散开。
     *
     * @param state 命中时的方块状态
     * @param pos 取材格坐标
     * @param count 已获配的碎屑数
     */
    private void scatter(BlockState state, BlockPos pos, int count) {
        particlesLeft -= count;
        var engine = Minecraft.getInstance().particleEngine;
        var random = level.random;
        float speed = (0.16f + 0.095f * tier) * scale;
        var drift = tangent.scale(speed * 0.58);
        for (int i = 0; i < count; i++) {
            float angle = random.nextFloat() * (float) (2 * Math.PI);
            float radius = (float) Math.sqrt(random.nextFloat()) * (exit ? 0.42f : 0.95f);
            var offset = orientation.transform(new org.joml.Vector3f(radius * (float) Math.cos(angle),
                    radius * (float) Math.sin(angle), exit ? 0.96f : 0.68f - 0.42f * radius));
            var chip = new TerrainParticle(level, origin.x + offset.x * 0.08, origin.y + offset.y * 0.08,
                    origin.z + offset.z * 0.08, 0, 0, 0, state, pos);
            chip.updateSprite(state, pos);
            offset.mul(speed * (0.62f + random.nextFloat() * 0.85f));
            chip.setParticleSpeed(drift.x + offset.x, drift.y + offset.y, drift.z + offset.z);
            chip.scale((exit ? 1.25f : 1f) * (0.85f + random.nextFloat() * 0.45f));
            chip.setLifetime(12 + 5 * tier + random.nextInt(6));
            engine.add(chip);
        }
    }

    /**
     * 客户端主线程为一批粒子绑定贴图、颜色和喷射轴，注册成功后扣除预算。
     * 旋转发射轴只影响初速度，重力始终向下。低处水花和浮尘沿表面漂移。
     *
     * @param layer 发射层
     * @param color 方块取色，使用粒子自身配色时传 null
     * @param row 贴图行起点，单位为像素
     * @param amount 粒子数量倍率
     * @param drift 切向漂移速率，格每秒，沿轴抛出时传零
     */
    private void burst(Layer layer, @Nullable DustTint color, int row, float amount, double drift) {
        if (emittersLeft == 0 || particlesLeft == 0) return;
        var base = ParticleDefinitionLoader.getInstance().getDefinition(layer.id);
        if (base == null) return;
        int count = count(layer.counts[tier], amount);
        var params = new Burst(count, tier, exit, row);
        var rotation = orientation;
        if ((layer == Layer.PLUME || layer == Layer.EJECTA) && tangent.lengthSqr() > 1e-6) {
            double lean = layer == Layer.PLUME ? (exit ? 0.38 : 0.19) : 0.31;
            var axis = normal.add(tangent.scale(lean)).normalize();
            rotation = new Quaternionf().rotationTo(0, 0, 1, (float) axis.x, (float) axis.y, (float) axis.z);
        }
        var effect = DustTint.withParameters(base, color, params);
        if (layer == Layer.PLUME || layer == Layer.DROP) {
            effect = withWaterSpread(effect, (float) (origin.y - SURFACE_OFFSET));
        }
        var emitter = new ParticleEmitterInstance(effect, level);
        emitter.updateTransform(new Matrix4f().translation((float) origin.x, (float) origin.y, (float) origin.z)
                .rotate(rotation).scale(scale));
        emitter.setVelocity(tangent.scale(drift * (0.8 + 0.35 * tier) * scale));
        ParticleEmitterManager.getInstance().add(emitter);
        particlesLeft -= count;
        emittersLeft--;
    }

    /**
     * 客户端主线程为水滴附加本次命中的水位。贴水运动在重力、尺寸和着色求值后处理，
     * 使每颗水滴在各自的落点向外铺开，共享同一批粒子和发射器预算。
     *
     * @param effect 使用世界坐标的水滴定义
     * @param surfaceY 命中液面的世界高度，格
     * @return 带有水面扩散组件的独立定义，与资源模板共享其余粒子组件
     */
    static ParticleEffectDefinition withWaterSpread(ParticleEffectDefinition effect, float surfaceY) {
        var preset = effect.getParticlePreset();
        var components = new ArrayList<>(Arrays.asList(preset.getAllComponents()));
        components.add(new ProjectileWaterSpread(surfaceY));
        var particles = new ParticlePreset(components, preset.getDefinitions(), preset.getFaceCameraMode(),
                preset.hasLighting(), preset.getCollisionEvents());
        return new ParticleEffectDefinition(effect.getIdentifier(), effect.getDescription(), effect.getEmitterPreset(),
                particles, effect.getCurves(), effect.getEvents());
    }

    /** 发射器私有参数。每批的计数、档位和图集行独立，出生采样只供初始条件使用。 */
    record Burst(int count, int tier, boolean exit, int row) implements IEmitterComponent {
        /**
         * 客户端主线程在瞬发计数求值前写入本层参数。
         *
         * @param env 发射器私有环境
         */
        @Override
        public void onCreate(ParticleMolangEnvironment env) {
            env.setVariable("impact_count", count);
            env.setVariable("impact_tier", tier);
            env.setVariable("impact_exit", exit ? 1 : 0);
            env.setVariable("impact_row", row);
        }

        /**
         * 客户端主线程在形状求值前把速度区间均分给本批粒子，第一颗占据最高速段。
         * 方块碎屑按奇偶交替高抛、低抛。黄金角步进让小批量粒子也能向四周散开。
         *
         * @param buffer 本次瞬发的粒子数组
         * @param index 本批从零开始的粒子序号
         * @param env 本发射器的表达式环境
         */
        @Override
        public void onSpawn(ParticleArray buffer, int index, ParticleMolangEnvironment env) {
            // 预算只够一颗时，该颗粒标记峰高。
            double sample = count == 1 ? 1 : 1 - (index + 0.2 + 0.6 * buffer.getRandom4(index)) / count;
            env.setVariable("impact_sample", sample);
            env.setVariable("impact_outer", index & 1);
            env.setVariable("impact_azimuth", index * 137.507764);
        }

        /**
         * 客户端主线程在出生后保持本层参数恒定。
         *
         * @param buffer 粒子数组
         * @param dt 逻辑步长，秒
         * @param env 发射器私有环境
         */
        @Override
        public void tick(ParticleArray buffer, float dt, ParticleMolangEnvironment env) {}
    }
}
