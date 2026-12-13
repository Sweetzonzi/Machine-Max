package io.github.sweetzonzi.machine_max.client.fixture;

import cn.solarmoon.spark_core.animation.IAnimatable;
import cn.solarmoon.spark_core.animation.anim.AnimController;
import cn.solarmoon.spark_core.animation.anim.AnimInstance;
import cn.solarmoon.spark_core.animation.anim.origin.OAnimation;
import cn.solarmoon.spark_core.animation.model.ModelController;
import cn.solarmoon.spark_core.animation.model.ModelIndex;
import cn.solarmoon.spark_core.animation.model.ModelInstance;
import cn.solarmoon.spark_core.animation.model.origin.OBone;
import cn.solarmoon.spark_core.animation.model.origin.ODecal;
import cn.solarmoon.spark_core.animation.model.origin.OMesh;
import cn.solarmoon.spark_core.animation.model.origin.OMeshPolygon;
import cn.solarmoon.spark_core.animation.model.origin.OMeshVertex;
import cn.solarmoon.spark_core.animation.model.origin.OModel;
import cn.solarmoon.spark_core.animation.model.surface.ModelDecalProjection;
import cn.solarmoon.spark_core.animation.model.surface.ModelSurfaceQuery;
import cn.solarmoon.spark_core.animation.renderer.ModelRenderHelperKt;
import cn.solarmoon.spark_core.animation.renderer.decal.ModelDecalRenderer;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4d;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 仅开发客户端使用的独立模型场景。不生成载具、实体、刚体或碰撞体。 */
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public final class ModelDecalFixture {
    private static final ModelIndex INDEX = new ModelIndex("decal_fixture", texture("model"));
    private static final ResourceLocation BASE = ResourceLocation.withDefaultNamespace("textures/block/gray_concrete.png");
    private static final ResourceLocation A = texture("ring");
    private static final ResourceLocation B = texture("bars");
    private static final String CASE = System.getProperty("mmDecalFixture", "");
    private static final Vec3 FORWARD = new Vec3(0, 0, 1);
    private static Scene scene;

    private ModelDecalFixture() {}

    /** 客户端 tick，进入本地世界后构造场景，换世界时释放；删除场景按固定 tick 推进。 */
    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (FMLLoader.isProduction() || !(CASE.equals("overlap") || CASE.equals("delete"))) return;
        var client = Minecraft.getInstance();
        if (scene != null && (client.getSingleplayerServer() == null || client.level != scene.level)) {
            scene.model.getModelController().getModel().clearDecals();
            OModel.getORIGINS().remove(INDEX, scene.origin);
            scene = null;
        }
        if (client.getSingleplayerServer() == null || client.level == null || client.player == null || client.isPaused()) return;
        if (scene == null) {
            var look = client.player.getLookAngle();
            var forward = new Vec3(look.x, 0, look.z).normalize();
            if (forward.lengthSqr() == 0) forward = FORWARD;
            var position = client.player.getEyePosition().add(forward.scale(4));
            if (!client.level.hasChunkAt(BlockPos.containing(position))) return;
            if (client.getResourceManager().getResource(A).isEmpty() || client.getResourceManager().getResource(B).isEmpty()) return;
            scene = new Scene(client.level, position, (float) Math.atan2(-forward.x, -forward.z));
            return;
        }
        scene.tick();
    }

    /** 客户端渲染线程。底模和贴花使用相同的相机相对矩阵和姿态采样。 */
    @SubscribeEvent
    public static void render(RenderLevelStageEvent event) {
        var current = scene;
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES || current == null
                || Minecraft.getInstance().level != current.level) return;
        var root = event.getPoseStack();
        var relative = current.position.subtract(event.getCamera().getPosition());
        var buffers = Minecraft.getInstance().renderBuffers().bufferSource();
        var partial = event.getPartialTick().getGameTimeDeltaPartialTick(false);
        var light = LevelRenderer.getLightColor(current.level, BlockPos.containing(current.position));
        // 短暂的受击 overlay 与持续染色都同时传给底模和贴花。
        var overlay = current.age % 120 >= 108 ? OverlayTexture.pack(0, OverlayTexture.v(true)) : OverlayTexture.NO_OVERLAY;
        int tint = 0xffdfebff;
        var model = current.model.getModelController().getModel();
        root.pushPose();
        try {
            root.translate(relative.x, relative.y, relative.z);
            root.mulPose(new org.joml.Quaternionf().rotateY(current.yaw));
            var base = buffers.getBuffer(RenderType.entityCutoutNoCull(BASE));
            ModelRenderHelperKt.render(model.getOrigin(), model.getPose(), root,
                    base, light, overlay, tint, partial, true);
            ModelDecalRenderer.renderInWorld(model, root, base, light, overlay, tint, partial);
        } finally {
            root.popPose();
        }
    }

    private static final class Scene {
        final ClientLevel level;
        final Vec3 position;
        final float yaw;
        final OModel origin;
        final FixtureModel model;
        final UUID middle;
        int age;

        Scene(ClientLevel level, Vec3 position, float yaw) {
            this.level = level;
            this.position = position;
            this.yaw = yaw;
            origin = createModel();
            OModel.getORIGINS().put(INDEX, origin);
            model = new FixtureModel(level, position, yaw);
            var instance = model.getModelController().getModel();
            place(instance, A, 0xff584dce, -.20, .10, 1.26);
            middle = place(instance, B, 0x52d5ffc8, .02, .03, 1.26);
            place(instance, A, 0xffce50cc, .20, -.09, 1.26);
            for (double x : new double[]{-1.35, 0, 1.35}) {
                var point = new Vec3(x, -.9, 0);
                if (ModelSurfaceQuery.raycast(instance, point.add(FORWARD), point.subtract(FORWARD)) == null) {
                    throw new IllegalStateException("贴花夹具未命中 poly_mesh: " + x);
                }
                place(instance, B, 0x94f6a8dd, x, -.9, .78);
            }
            var animation = OAnimation.getCODEC().parse(JsonOps.INSTANCE, JsonParser.parseString("""
                    {"loop":true,"animation_length":4,"bones":{"hinge":{"rotation":{
                      "0":[0,0,0],"1.5":[0,48,0],"3":[0,-30,0],"4":[0,0,0]
                    },"scale":{"0":[1,1,1],"3.1":[1,1,1],"3.2":[0,0,0],"3.65":[0,0,0],"3.8":[1,1,1]}}}}
                    """)).getOrThrow();
            new AnimInstance(model, animation).enter();
            MachineMax.LOGGER.info("[DecalFixture] {}: 已创建 A/B/A、动骨骼与三／四／五边面，位置 {}", CASE, position);
        }

        void tick() {
            age++;
            var instance = model.getModelController().getModel();
            if (CASE.equals("delete") && age == 200) {
                if (instance.removeDecal(middle) == null) throw new IllegalStateException("夹具中间贴花不存在");
                MachineMax.LOGGER.info("[DecalFixture] delete tick 200: 已删除中间 B");
            }
            if (CASE.equals("delete") && age == 400) {
                // 新项应成为同面的最上层，不能占用先前的 B 槽位。
                place(instance, B, 0x52d5ffc8, .02, .03, 1.26, 0f);
                MachineMax.LOGGER.info("[DecalFixture] delete tick 400: 已将新 B 追加至末尾");
            }
            // 只运行动画控制器的采样与发布，不调用物理世界步进。
            model.getAnimController().physTick();
            model.getAnimController().tick();
        }
    }

    private static UUID place(ModelInstance model, ResourceLocation texture, int rgba, double x, double y, double size) {
        return place(model, texture, rgba, x, y, size, 1f);
    }

    private static UUID place(ModelInstance model, ResourceLocation texture, int rgba, double x, double y,
                              double size, float partialTick) {
        var decal = ModelDecalProjection.project(new ODecal(texture, size, size, .6, .1, rgba),
                model, new Matrix4d().translation(x, y, 0), partialTick);
        if (decal == null) throw new IllegalStateException("贴花夹具没有生成网格");
        var id = UUID.randomUUID();
        model.addDecal(id, decal);
        return id;
    }

    private static OModel createModel() {
        var bones = new LinkedHashMap<String, OBone>();
        bones.put("base", bone("base", null, List.of(face(-1.9, -.52, 0, -.52, 0, 1.0, -1.9, 1.0))));
        bones.put("hinge", bone("hinge", "base", List.of(face(0, -.52, 1.9, -.52, 1.9, 1.0, 0, 1.0))));
        bones.put("polygons", bone("polygons", "base", List.of(
                face(-1.93, -1.42, -.77, -1.42, -1.35, -.60),
                face(-.57, -1.42, .57, -1.42, .57, -.60, -.57, -.60),
                face(.83, -1.35, 1.87, -1.35, 1.96, -.84, 1.35, -.59, .74, -.84))));
        return new OModel(16, 16, bones);
    }

    private static OBone bone(String name, String parent, List<OMeshPolygon> polygons) {
        return new OBone(name, parent, Vec3.ZERO, Vec3.ZERO, new LinkedHashMap<>(), List.of(),
                new OMesh(true, 16, 16, polygons));
    }

    private static OMeshPolygon face(double... xy) {
        var vertices = new ArrayList<OMeshVertex>(xy.length / 2);
        for (int i = 0; i < xy.length; i += 2) {
            var p = new Vec3(xy[i], xy[i + 1], 0);
            vertices.add(new OMeshVertex(p, FORWARD, new Vec2((float) (p.x / 4 + .5), (float) (.5 - p.y / 4))));
        }
        return new OMeshPolygon(vertices);
    }

    private static ResourceLocation texture(String name) {
        return ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "textures/decal_fixture/" + name + ".png");
    }

    /** 夹具私有动画宿主，模型、动画与世界锚点以外不持有业务状态。 */
    private static final class FixtureModel implements IAnimatable<FixtureModel> {
        private final ClientLevel level;
        private final Vec3 position;
        private final float yaw;
        private final Map<String, Object> variables = new HashMap<>();
        private final ModelController models = new ModelController(this);
        private final AnimController animations = new AnimController(this);

        FixtureModel(ClientLevel level, Vec3 position, float yaw) {
            this.level = level;
            this.position = position;
            this.yaw = yaw;
        }

        @Override public FixtureModel getAnimatable() { return this; }
        @Override public ClientLevel getAnimLevel() { return level; }
        @Override public ModelIndex getDefaultModelIndex() { return INDEX; }
        @Override public ModelController getModelController() { return models; }
        @Override public AnimController getAnimController() { return animations; }
        @Override public Map<String, Object> getVariables() { return variables; }
        @Override public Vec3 getRenderPosition(Number partialTick) { return position; }
        @Override public Matrix4f getWorldPositionMatrix(Number partialTick) {
            return new Matrix4f().translation((float) position.x, (float) position.y, (float) position.z).rotateY(yaw);
        }
    }
}
