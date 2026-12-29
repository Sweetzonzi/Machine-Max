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
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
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
    private static final boolean MATERIAL_CASE = CASE.equals("materials");
    private static Scene scene;

    private ModelDecalFixture() {}

    /**
     * 客户端主线程在单人世界中构造夹具，切换世界时释放模型和贴花。
     *
     * @param event 客户端逻辑帧结束事件
     */
    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (FMLLoader.isProduction() || !(CASE.equals("overlap") || CASE.equals("delete") || MATERIAL_CASE)) return;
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
            if (!MATERIAL_CASE && (client.getResourceManager().getResource(A).isEmpty()
                    || client.getResourceManager().getResource(B).isEmpty())) return;
            scene = new Scene(client.level, position, (float) Math.atan2(-forward.x, -forward.z));
            return;
        }
        scene.tick();
    }

    /**
     * 客户端渲染线程对底模和贴花使用相同的相机相对矩阵和姿态采样。材料板关闭动态受击染色。
     *
     * @param event 当前世界绘制阶段
     */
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
        var overlay = !MATERIAL_CASE && current.age % 120 >= 108 ? OverlayTexture.pack(0, OverlayTexture.v(true)) : OverlayTexture.NO_OVERLAY;
        int tint = MATERIAL_CASE ? -1 : 0xffdfebff;
        var model = current.model.getModelController().getModel();
        root.pushPose();
        try {
            root.translate(relative.x, relative.y, relative.z);
            root.mulPose(new org.joml.Quaternionf().rotateY(current.yaw));
            var base = buffers.getBuffer(RenderType.entityCutoutNoCull(BASE));
            ModelRenderHelperKt.render(model.getOrigin(), model.getPose(), root,
                    base, light, overlay, tint, partial, true);
            ModelDecalRenderer.renderInWorld(model, root, base, light, overlay, tint, partial);
            if (MATERIAL_CASE) MaterialPanel.renderLabels(root, buffers);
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
            if (MATERIAL_CASE) {
                middle = null;
                MaterialPanel.populate(instance);
                MachineMax.LOGGER.info("[DecalFixture] materials 位置 {}", position);
                return;
            }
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

        /** 客户端主线程推进动态夹具，静态材料板无需采样动画。 */
        void tick() {
            if (MATERIAL_CASE) return;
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

    /**
     * 开发客户端按当前材料定义并排投影同一组接触，列方向是材料，行方向是口径和穿甲结果。
     * 夹具与正式载具共用样式解析和 Spark 投影器，不创建实体。
     */
    private static final class MaterialPanel {
        private static final List<String> MATERIALS = List.of("structural_steel", "glass", "ice", "hardwood",
                "softwood", "normal_tire", "pvc", "paper");
        private static final List<String> LABELS = List.of("Steel", "Glass", "Ice", "Hardwood",
                "Softwood", "Rubber", "PVC", "Paper");
        private record Row(String label, PenetrationResult result, float caliber, double tilt) {}
        private static final List<Row> ROWS = List.of(
                new Row("Through 30", PenetrationResult.PENETRATED, 30, 0),
                new Row("Through 84", PenetrationResult.PENETRATED, 84, 0),
                new Row("Blocked 84", PenetrationResult.BLOCKED, 84, 0),
                new Row("Glance 45", PenetrationResult.RICOCHET, 45, .6));

        /**
         * 客户端主线程把标定样本投影到静态灰板，关闭留痕的格子为空。
         *
         * @param model 仅包含一个正向接收面的测试模型
         */
        static void populate(ModelInstance model) {
            for (int col = 0; col < MATERIALS.size(); col++) {
                var id = ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, MATERIALS.get(col));
                var material = MMDynamicRes.MATERIALS.get(id);
                if (material == null) throw new IllegalStateException("未加载夹具材料 " + id);
                for (int row = 0; row < ROWS.size(); row++) {
                    var sample = ROWS.get(row);
                    var style = material.visual().hitDecal(sample.result);
                    if (!style.visible()) continue;
                    double width = style.width(sample.caliber);
                    var origin = new ODecal(style.textureFor(sample.result, width), width,
                            style.height(sample.result, width, sample.tilt), .04, .1, style.tintRgba());
                    var transform = new Matrix4d().translation((col - 3) * .8, 1 - row * .74, 0);
                    var decal = ModelDecalProjection.project(origin, model, transform, 1f);
                    if (decal == null) throw new IllegalStateException("未投影夹具材料 " + id + " " + sample.label);
                    model.addDecal(UUID.randomUUID(), decal);
                }
            }
        }

        /**
         * 客户端渲染线程在灰板本地坐标中标记材料和样本，口径单位为毫米。
         *
         * @param root 当前模型的姿态栈
         * @param buffers 当前帧的绘制缓冲
         */
        static void renderLabels(PoseStack root, MultiBufferSource buffers) {
            var font = Minecraft.getInstance().font;
            for (int i = -1; i < LABELS.size() + ROWS.size(); i++) {
                boolean column = i < LABELS.size();
                int ix = column ? i : i - LABELS.size();
                String label = i < 0 ? "Caliber mm" : column ? LABELS.get(ix) : ROWS.get(ix).label;
                root.pushPose();
                root.translate(column ? (ix - 3) * .8 : -3.16, column ? 1.53 : 1 - ix * .74, .01);
                root.scale(.011f, -.011f, .011f);
                font.drawInBatch(label, -font.width(label) * .5f, -4, 0xfff1f6ff, false, root.last().pose(),
                        buffers, Font.DisplayMode.NORMAL, 0, LightTexture.FULL_BRIGHT);
                root.popPose();
            }
        }
    }

    /**
     * 客户端主线程创建夹具模型。材料板只需要一个静态接收面。
     *
     * @return 可独立登记的模型定义
     */
    private static OModel createModel() {
        var bones = new LinkedHashMap<String, OBone>();
        if (MATERIAL_CASE) {
            bones.put("base", bone("base", null, List.of(face(-3.58, -1.61, 3.58, -1.61, 3.58, 1.72, -3.58, 1.72))));
            return new OModel(16, 16, bones);
        }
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
