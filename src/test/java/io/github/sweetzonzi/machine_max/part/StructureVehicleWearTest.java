package io.github.sweetzonzi.machine_max.part;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.WearSpec;
import net.minecraft.util.RandomSource;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 结构车位磨损区间与耐久档位换算的契约。
 *
 * <p>这里只固定不依赖世界的那一半：区间语法、抽样是否落在作者声明的范围内、以及耐久比例
 * 到材料档位的换算。字段级写入（组装进度、材料供给、连接点与子系统 NBT）需要真实维度才能
 * 查配方索引，由 {@code StructureVehicleWearGameTest} 固定。</p>
 */
class StructureVehicleWearTest {
    private static WearSpec.Range range(float min, float max) {
        return new WearSpec.Range(min, max);
    }

    private static Optional<String> decodeError(String json) {
        return WearSpec.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json)).error().map(Object::toString);
    }

    @Test
    void codecRoundTripsBothAxes() {
        var spec = new WearSpec(Optional.of(range(0f, 0.35f)), Optional.of(range(0.85f, 1f)));
        var encoded = WearSpec.CODEC.encodeStart(JsonOps.INSTANCE, spec).getOrThrow();
        assertEquals(List.of("durability", "staleness"), List.copyOf(encoded.getAsJsonObject().keySet()),
                "编码只写出已声明的轴，且 durability 在前");
        assertEquals(spec, WearSpec.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow());
    }

    @Test
    void codecAcceptsEitherAxisAlone() {
        var durabilityOnly = WearSpec.CODEC.parse(JsonOps.INSTANCE,
                JsonParser.parseString("{\"durability\":[0.1,0.2]}")).getOrThrow();
        assertEquals(Optional.of(range(0.1f, 0.2f)), durabilityOnly.durability());
        assertTrue(durabilityOnly.staleness().isEmpty(), "只写耐久时侵蚀轴保持模板值");

        var stalenessOnly = WearSpec.CODEC.parse(JsonOps.INSTANCE,
                JsonParser.parseString("{\"staleness\":[0.9,1.0]}")).getOrThrow();
        assertTrue(stalenessOnly.durability().isEmpty(), "只写侵蚀时耐久轴保持模板值");
        assertEquals(Optional.of(range(0.9f, 1f)), stalenessOnly.staleness());
    }

    @Test
    void codecRejectsMalformedRanges() {
        for (String json : List.of(
                "{\"durability\":[0.5]}",
                "{\"durability\":[0.1,0.2,0.3]}",
                "{\"durability\":[]}",
                "{\"durability\":[-0.1,0.5]}",
                "{\"durability\":[0.5,1.1]}",
                "{\"durability\":[0.7,0.5]}",
                "{\"durability\":[0.0,1e999]}",
                "{\"staleness\":[0.0,1e999]}")) {
            assertTrue(decodeError(json).isPresent(), "应拒绝非法的磨损区间：" + json);
        }
    }

    @Test
    void codecRejectsEmptyObjectAndUnknownKeys() {
        assertTrue(decodeError("{}").isPresent(), "写了 wear 却什么都不改应被拒绝");
        assertTrue(decodeError("{\"durabilty\":[0.1,0.2]}").isPresent(), "拼错的键不能被静默忽略");
        assertTrue(decodeError("{\"durability\":[0.1,0.2],\"stalenes\":[0.5,0.6]}").isPresent(),
                "已知键与未知键混写同样应被拒绝");
    }

    @Test
    void samplingStaysInsideTheDeclaredRange() {
        var declared = range(0.2f, 0.6f);
        var random = RandomSource.create(1234L);
        for (int i = 0; i < 1000; i++) {
            float sampled = declared.sample(random);
            assertTrue(sampled >= declared.min() && sampled <= declared.max(),
                    "车辆级抽样越界：" + sampled);
        }
    }

    @Test
    void jitterClampsBackIntoTheDeclaredRange() {
        var declared = range(0.3f, 0.5f);
        var random = RandomSource.create(7L);
        for (int i = 0; i < 1000; i++) {
            // 基准取自区间外，抖动必须把结果夹回作者声明的范围内
            float above = declared.jitter(1f, random);
            assertTrue(above >= declared.min() && above <= declared.max(), "上界外基准的抖动越界：" + above);
            float below = declared.jitter(0f, random);
            assertTrue(below >= declared.min() && below <= declared.max(), "下界外基准的抖动越界：" + below);
        }
    }

    @Test
    void samplingIsReplayableForTheSameSeed() {
        var declared = range(0f, 1f);
        var first = RandomSource.create(99L);
        var second = RandomSource.create(99L);
        for (int i = 0; i < 100; i++) {
            assertEquals(declared.sample(first), declared.sample(second), "同种子的车辆级抽样必须逐个相等");
            assertEquals(declared.jitter(0.5f, first), declared.jitter(0.5f, second), "同种子的件级抖动必须逐个相等");
        }
    }

    @Test
    void materialTierFollowsDurabilityBoundaries() {
        assertEquals(0, RegularPart.getMaterialTierByDurabilityRatio(0f, 4), "零耐久不保留任何材料");
        assertEquals(0, RegularPart.getMaterialTierByDurabilityRatio(0.5f, 0), "没有配方时档位为零");
        assertEquals(1, RegularPart.getMaterialTierByDurabilityRatio(0.24f, 4), "不足一档时保留第一档");
        // 恰在一档的边界上保留到下一档，避免玩家修回边界时材料跟着来回跳
        assertEquals(2, RegularPart.getMaterialTierByDurabilityRatio(0.25f, 4));
        assertEquals(4, RegularPart.getMaterialTierByDurabilityRatio(1f, 4), "满耐久保留全部材料");
    }

    @Test
    void materialTierIsMonotonicAndNeverExceedsTheList() {
        int totalMaterials = 5;
        int previous = 0;
        for (int step = 0; step <= 1000; step++) {
            float ratio = step / 1000f;
            int tier = RegularPart.getMaterialTierByDurabilityRatio(ratio, totalMaterials);
            assertTrue(tier >= previous, "档位必须随耐久单调不减，在 " + ratio + " 处回退");
            assertTrue(tier <= totalMaterials, "档位不能超过材料条数，在 " + ratio + " 处越界");
            previous = tier;
        }
    }

    @Test
    void positiveDurabilityAlwaysKeepsAtLeastTheSampledRatio() {
        int totalMaterials = 7;
        for (int step = 1; step <= 1000; step++) {
            float ratio = step / 1000f;
            float progress = (float) RegularPart.getMaterialTierByDurabilityRatio(ratio, totalMaterials) / totalMaterials;
            // durabilityLimitRatio() = max(progress, 0.05) 不得把抽到的耐久再压一次
            assertTrue(progress >= ratio, "组装进度 " + progress + " 低于抽到的耐久比例 " + ratio);
            assertTrue(ratio <= Math.max(progress, 0.05f), "5% 下限必须兜得住极低的耐久比例 " + ratio);
        }
    }
}
