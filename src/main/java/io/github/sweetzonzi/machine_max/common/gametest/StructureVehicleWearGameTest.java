package io.github.sweetzonzi.machine_max.common.gametest;

import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.RegularPartData;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.SubPartData;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.VehicleData;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.WearSpec;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.Map;
import java.util.Optional;

/**
 * 结构车位磨损抽样写入载具数据的服务端契约。
 *
 * <p>这里固定四件事：抽到的耐久与侵蚀落在作者声明的区间内并写进每一个承载字段；组装进度与
 * 材料供给按运行期同一条档位换算得出；抽样不修改模板实例（模板同时被创造栏预览、蓝图库与
 * 之后的每一次生成共享）；省掉某一轴时该轴整体保持模板值。</p>
 *
 * <p>{@code d = 0} 的整件解体依赖摧毁倒计时与拓扑摘除，那两条路径由
 * {@code PartDestroyStateGameTest} 覆盖，这里只固定抽样产出的数据确实为零耐久零材料。</p>
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class StructureVehicleWearGameTest {
    private static final String BATCH = "mmStructureVehicleWear";
    private static final float EPSILON = 1e-4f;
    private static final ResourceLocation TEMPLATE = ResourceLocation.parse("machine_max:mini_ev");

    private StructureVehicleWearGameTest() {
    }

    private static VehicleData template() {
        VehicleData template = MMDynamicRes.TEMPLATES.get(TEMPLATE);
        if (template == null) throw new IllegalStateException("缺少样板模板 " + TEMPLATE);
        return template;
    }

    private static String json(VehicleData data) {
        return VehicleData.CODEC.encodeStart(JsonOps.INSTANCE, data).getOrThrow().toString();
    }

    private static float ratio(CompoundTag tag, String key) {
        return tag.contains(key) ? tag.getFloat(key) : Float.NaN;
    }

    private static WearSpec spec(float durabilityMin, float durabilityMax, float stalenessMin, float stalenessMax) {
        return new WearSpec(Optional.of(new WearSpec.Range(durabilityMin, durabilityMax)),
                Optional.of(new WearSpec.Range(stalenessMin, stalenessMax)));
    }

    /**
     * 两条轴都声明时，耐久写进每个承载字段，组装进度与材料供给按档位换算。
     *
     * @param helper 服务端测试场地
     */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void wearWritesEveryDurabilityCarrier(GameTestHelper helper) {
        var level = helper.getLevel();
        var spec = spec(0.3f, 0.7f, 0.4f, 0.8f);
        var worn = template().withWear(level, spec, RandomSource.create(42L));

        helper.assertTrue(worn.hpRatio >= 0.3f && worn.hpRatio <= 0.7f,
                "整车耐久应落在车辆级抽样区间内，实际 " + worn.hpRatio);
        helper.assertTrue(!worn.parts.isEmpty(), "样板模板应至少有一个零件");
        for (Map.Entry<String, RegularPartData> entry : worn.parts.entrySet()) {
            RegularPartData part = entry.getValue();
            float durability = part.sharedDurabilityRatio;
            String where = entry.getKey() + "/" + part.registryKey;
            helper.assertTrue(durability >= 0.3f && durability <= 0.7f,
                    where + " 的耐久比例应落在区间内，实际 " + durability);
            helper.assertTrue(part.staleness >= 0.4f && part.staleness <= 0.8f,
                    where + " 的陈旧度应落在区间内，实际 " + part.staleness);

            int totalMaterials = materials(level, part);
            if (totalMaterials > 0) {
                int expectedTier = RegularPart.getMaterialTierByDurabilityRatio(durability, totalMaterials);
                helper.assertTrue(part.materialAssemblingProgress == expectedTier,
                        where + " 的材料供给应为 " + expectedTier + "，实际 " + part.materialAssemblingProgress);
                helper.assertTrue(Math.abs(part.assemblingProgress - (float) expectedTier / totalMaterials) <= EPSILON,
                        where + " 的组装进度应为 " + (float) expectedTier / totalMaterials
                                + "，实际 " + part.assemblingProgress);
                // durabilityLimitRatio() = max(progress, 0.05) 不得把抽到的耐久再压一次
                helper.assertTrue(part.assemblingProgress >= durability,
                        where + " 的组装进度低于抽到的耐久比例：" + part.assemblingProgress + " < " + durability);
            } else {
                helper.assertTrue(Math.abs(part.assemblingProgress - durability) <= EPSILON,
                        where + " 没有配方时进度应直接跟随耐久，实际 " + part.assemblingProgress);
            }

            for (Map.Entry<String, SubPartData> subEntry : part.subParts.entrySet()) {
                SubPartData sub = subEntry.getValue();
                helper.assertTrue(Math.abs(sub.durabilityRatio - durability) <= EPSILON,
                        where + " 的子零件耐久应为 " + durability + "，实际 " + sub.durabilityRatio);
                for (Map.Entry<String, CompoundTag> connector : sub.connectorData.entrySet()) {
                    float written = ratio(connector.getValue(), AbstractConnector.TAG_INTEGRITY_RATIO);
                    helper.assertTrue(Math.abs(written - durability) <= EPSILON,
                            where + " 的连接点 " + connector.getKey() + " 完整度应为 " + durability + "，实际 " + written);
                }
                for (Map.Entry<String, CompoundTag> subsystem : sub.subsystemData.entrySet()) {
                    float written = ratio(subsystem.getValue(), AbstractSubsystem.TAG_DURABILITY_RATIO);
                    helper.assertTrue(Math.abs(written - durability) <= EPSILON,
                            where + " 的子系统 " + subsystem.getKey() + " 耐久应为 " + durability + "，实际 " + written);
                }
            }
        }
        helper.succeed();
    }

    /**
     * 抽样只产出新副本：模板实例与其中的 NBT 标签都不被修改。
     *
     * <p>这一条是 {@link VehicleData#withWear} 里"复制标签再写"的唯一守门用例——就地
     * {@code putFloat} 会改到模板，污染创造栏预览、蓝图库与之后的每一次生成，而现场表现
     * 要等到下一次生成才看得出来。</p>
     *
     * @param helper 服务端测试场地
     */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void wearLeavesTheTemplateUntouched(GameTestHelper helper) {
        var level = helper.getLevel();
        var template = template();
        String before = json(template);
        var worn = template.withWear(level, spec(0f, 0.2f, 0.9f, 1f), RandomSource.create(7L));
        helper.assertTrue(worn != template, "抽样应返回新实例");
        helper.assertTrue(before.equals(json(template)), "抽样不得修改模板实例的任何字段与 NBT 标签");
        helper.assertTrue(!before.equals(json(worn)), "抽到的残骸应与模板不同");
        helper.succeed();
    }

    /**
     * 只声明侵蚀时，耐久相关字段整体保持模板值且不消耗随机数。
     *
     * @param helper 服务端测试场地
     */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void absentDurabilityAxisKeepsTemplateValues(GameTestHelper helper) {
        var template = template();
        var worn = template.withWear(helper.getLevel(),
                new WearSpec(Optional.empty(), Optional.of(new WearSpec.Range(0.9f, 1f))),
                RandomSource.create(11L));
        helper.assertTrue(Math.abs(worn.hpRatio - template.hpRatio) <= EPSILON,
                "未声明耐久轴时整车耐久应保持模板值");
        for (Map.Entry<String, RegularPartData> entry : worn.parts.entrySet()) {
            RegularPartData source = template.parts.get(entry.getKey());
            RegularPartData part = entry.getValue();
            helper.assertTrue(part.sharedDurabilityRatio == source.sharedDurabilityRatio,
                    entry.getKey() + " 的耐久比例应保持模板值");
            helper.assertTrue(part.assemblingProgress == source.assemblingProgress,
                    entry.getKey() + " 的组装进度应保持模板值");
            helper.assertTrue(part.materialAssemblingProgress == source.materialAssemblingProgress,
                    entry.getKey() + " 的材料供给应保持模板值");
            helper.assertTrue(part.staleness >= 0.9f && part.staleness <= 1f,
                    entry.getKey() + " 的陈旧度应落在声明的侵蚀区间内，实际 " + part.staleness);
            for (Map.Entry<String, SubPartData> subEntry : part.subParts.entrySet()) {
                SubPartData sourceSub = source.subParts.get(subEntry.getKey());
                helper.assertTrue(subEntry.getValue().durabilityRatio == sourceSub.durabilityRatio,
                        entry.getKey() + "/" + subEntry.getKey() + " 的子零件耐久应保持模板值");
            }
        }
        helper.succeed();
    }

    /**
     * 同一份输入配同一个种子逐字段可重放，且零件安装序不变。
     *
     * @param helper 服务端测试场地
     */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void wearIsReplayableForTheSameSeed(GameTestHelper helper) {
        var level = helper.getLevel();
        var template = template();
        var spec = spec(0f, 1f, 0f, 1f);
        var first = template.withWear(level, spec, RandomSource.create(2026L));
        var second = template.withWear(level, spec, RandomSource.create(2026L));
        helper.assertTrue(json(first).equals(json(second)), "同种子的两次抽样必须逐字段相等");
        helper.assertTrue(first.parts.keySet().equals(template.parts.keySet()),
                "抽样必须保持零件的安装序与键集");
        helper.succeed();
    }

    /**
     * 耐久抽到零时材料档位与子零件耐久同时为零。
     *
     * @param helper 服务端测试场地
     */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void zeroDurabilityKeepsNoMaterial(GameTestHelper helper) {
        var worn = template().withWear(helper.getLevel(), spec(0f, 0f, 0f, 0f), RandomSource.create(3L));
        helper.assertTrue(worn.hpRatio == 0f, "整车耐久应为零，实际 " + worn.hpRatio);
        for (Map.Entry<String, RegularPartData> entry : worn.parts.entrySet()) {
            RegularPartData part = entry.getValue();
            helper.assertTrue(part.sharedDurabilityRatio == 0f, entry.getKey() + " 的耐久比例应为零");
            helper.assertTrue(part.assemblingProgress == 0f, entry.getKey() + " 的组装进度应为零");
            helper.assertTrue(part.materialAssemblingProgress == 0, entry.getKey() + " 的材料供给应为零");
            for (SubPartData sub : part.subParts.values()) {
                helper.assertTrue(sub.durabilityRatio == 0f, entry.getKey() + " 的子零件耐久应为零");
            }
        }
        helper.succeed();
    }

    /**
     * 查一个零件型号的手动组装清单材料条数。
     *
     * @param level 服务端维度
     * @param part  零件数据
     * @return 材料条数；没有配方时为 {@code 0}
     */
    private static int materials(net.minecraft.world.level.Level level, RegularPartData part) {
        var holder = MMDynamicRes.getPartRecipe(level, part.registryKey);
        return holder == null ? 0 : holder.value().getManualAssembleIngredientList().size();
    }
}
