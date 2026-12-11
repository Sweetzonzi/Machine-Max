package io.github.sweetzonzi.machine_max.part;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.VehicleData;
import io.github.sweetzonzi.machine_max.testing.ContentFiles;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 全部内容包载具模板的出厂状态与字段契约。
 *
 * <p>模板是"全新出库"的载具快照：部件耐久、组装进度、连接点完整度都必须为 1，部件陈旧度必须为 0。
 * 偏离只可能来自编辑模板时误留的运行时状态——耐久与完整度低于 1 时玩家读到的是一台带暗伤的载具
 * （零件耐久与轮座等连接点会同时显示为受损），陈旧度大于 0 时读到的是锈蚀外观。</p>
 *
 * <p>侵蚀属于生成时的抽样：结构车位在 {@code wear} 段声明 {@code staleness} 区间，抽样只发生在
 * 放置时，模板本身保持出厂值（见 {@code docs/plan/已实现/载具系统-结构生成载具磨损随机化实施计划.md}）。
 * 模板同时被创造栏条目、蓝图库与 {@code /mm vehicle summon} 共用，把抽样结果烘焙进模板等于让这些
 * 路径也带上旧痕，同一份模板每次放置还会得到完全相同的那一组数值。</p>
 *
 * <p>缺失字段按 {@code RegularPartData} / {@code SubPartData} / {@code AbstractConnector}
 * 的 Codec 默认值（比例字段均为 1f、{@code staleness} 为 0f）解读为出厂状态，因此只校验显式写出的字段。</p>
 *
 * <p>字段契约同样在这里钉住：模板里出现的每个键都必须是编解码器认识的键。不认识的键在解码时被
 * 静默丢弃，写的人却以为它生效——这类残留（改名或删除后没跟上的旧字段）只能在这里拦住。</p>
 *
 * <p>扫描范围是各内容包命名空间下的 {@code templates/*.json}（多数包是
 * {@code machine_max/templates}，M1A2 SEP 与 T-90A 分别是 {@code m1a2_sep/templates}、
 * {@code t90a/templates}），新增内容包无需改动本测试。</p>
 */
class TemplateIntegrityTest {

    /** 与 {@link VehicleData#CODEC} 的字段名一一对应；Codec 增删顶层字段时同步这里。 */
    private static final Set<String> VEHICLE_FIELDS = Set.of(
            "name", "uuid", "pos", "min", "max", "hp_ratio", "parts",
            "connections", "track_links", "meta", "split_fragment");

    /** 与 {@code RegularPartData.CODEC} 的字段名一一对应；Codec 增删零件字段时同步这里。 */
    private static final Set<String> PART_FIELDS = Set.of(
            "registry_key", "name", "uuid", "variant", "assembling_progress",
            "shared_durability_ratio", "material_assembling_progress", "assembling",
            "destroyed", "destroy_time", "texture_name", "sub_parts", "staleness");

    @Test
    void everyTemplateShipsAtFullState() throws Exception {
        List<Path> templates = ContentFiles.jsonInEveryNamespace("templates");
        assertFalse(templates.isEmpty(), "未找到任何内容包模板：" + ContentFiles.PACKS);

        List<String> violations = new ArrayList<>();
        for (Path template : templates) {
            collectViolations(template, violations);
        }

        assertTrue(violations.isEmpty(),
                "模板必须是出厂状态（耐久、组装进度与连接点完整度为 1，陈旧度为 0），以下字段偏离：\n  "
                        + String.join("\n  ", violations));
    }

    @Test
    void everyTemplateDecodes() throws Exception {
        List<Path> templates = ContentFiles.jsonInEveryNamespace("templates");
        assertFalse(templates.isEmpty(), "未找到任何内容包模板：" + ContentFiles.PACKS);

        List<String> failures = new ArrayList<>();
        for (Path template : templates) {
            DataResult<VehicleData> decoded = VehicleData.CODEC.parse(JsonOps.INSTANCE, ContentFiles.json(template));
            decoded.error().ifPresent(error ->
                    failures.add(ContentFiles.describe(template) + "：" + error.message()));
        }

        assertTrue(failures.isEmpty(),
                "模板必须能被加载器用的 VehicleData 编解码器读出（读不出时模板静默消失，"
                        + "/mm vehicle summon 与结构车位都拿不到它）：\n  " + String.join("\n  ", failures));
    }

    /**
     * 模板里的每个键都必须是编解码器认识的键。
     *
     * <p>不认识的键在解码时被静默丢弃，写的人却以为它生效——改名或删除后没跟上的旧字段只能在这里
     * 拦住。字段名清单与 {@link VehicleData#CODEC} 和 {@code RegularPartData.CODEC} 一一对应，
     * Codec 增删字段时同步这里；模板用到新字段却漏改清单时本条会失败，方向是安全的。</p>
     */
    @Test
    void everyTemplateUsesOnlyFieldsTheCodecKnows() throws Exception {
        List<Path> templates = ContentFiles.jsonInEveryNamespace("templates");
        assertFalse(templates.isEmpty(), "未找到任何内容包模板：" + ContentFiles.PACKS);

        List<String> violations = new ArrayList<>();
        for (Path template : templates) {
            String file = ContentFiles.describe(template);
            JsonObject root = ContentFiles.json(template);
            reportUnknown(violations, file, "根层", root.keySet(), VEHICLE_FIELDS);
            for (Map.Entry<String, JsonObject> entry : fileParts(root).entrySet()) {
                reportUnknown(violations, file, "零件 " + entry.getKey(),
                        entry.getValue().keySet(), PART_FIELDS);
            }
        }

        assertTrue(violations.isEmpty(),
                "模板里出现了编解码器不认识的键（解码时被静默丢弃，等于写了不生效）：\n  "
                        + String.join("\n  ", violations));
    }

    private static void reportUnknown(List<String> violations, String file, String where,
                                      Set<String> written, Set<String> known) {
        Set<String> unknown = new TreeSet<>(written);
        unknown.removeAll(known);
        if (!unknown.isEmpty()) violations.add(file + " / " + where + "：" + unknown);
    }

    /**
     * 模板里的零件，按零件 uuid 索引；数组与历史的对象形状都接受。
     *
     * <p>历史对象形状的键只是 DTO {@code uuid} 的副本，因此一律取 DTO 里的身份。</p>
     */
    private static Map<String, JsonObject> fileParts(JsonObject root) {
        Map<String, JsonObject> parts = new LinkedHashMap<>();
        JsonElement element = root.get("parts");
        if (element == null) return parts;
        if (element.isJsonArray()) {
            for (JsonElement partElement : element.getAsJsonArray()) {
                addPart(parts, partElement.getAsJsonObject());
            }
        } else if (element.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : element.getAsJsonObject().entrySet()) {
                addPart(parts, entry.getValue().getAsJsonObject());
            }
        }
        return parts;
    }

    private static void addPart(Map<String, JsonObject> parts, JsonObject part) {
        JsonElement uuid = part.get("uuid");
        if (uuid == null) return;
        parts.put(uuid.getAsString(), part);
    }

    /** 逐部件、逐子零件、逐连接点记录所有低于满值的比例字段与非零的陈旧度。 */
    private static void collectViolations(Path template, List<String> violations) throws Exception {
        String file = ContentFiles.describe(template);
        JsonObject root = ContentFiles.json(template);
        Map<String, JsonObject> parts = fileParts(root);
        if (parts.isEmpty()) {
            violations.add(file + "：缺少 parts");
            return;
        }

        for (Map.Entry<String, JsonObject> entry : parts.entrySet()) {
            String uuid = entry.getKey();
            JsonObject part = entry.getValue();
            checkFull(violations, file, uuid, "shared_durability_ratio", part);
            checkFull(violations, file, uuid, "assembling_progress", part);
            checkZero(violations, file, uuid, "staleness", part);

            JsonObject subParts = part.getAsJsonObject("sub_parts");
            if (subParts == null) {
                violations.add(file + " / " + uuid + "：缺少 sub_parts");
                continue;
            }
            for (Map.Entry<String, JsonElement> subEntry : subParts.entrySet()) {
                String where = uuid + "/" + subEntry.getKey();
                JsonObject subPart = subEntry.getValue().getAsJsonObject();
                checkFull(violations, file, where, "durability_ratio", subPart);

                JsonObject connectors = subPart.getAsJsonObject("connector_data");
                if (connectors == null) continue;
                for (Map.Entry<String, JsonElement> connector : connectors.entrySet()) {
                    checkFull(violations, file, where + " -> " + connector.getKey(), "integrity_ratio",
                            connector.getValue().getAsJsonObject());
                }
            }
        }
    }

    /** 显式写出的数值；缺失或写 null 时返回 null，由调用方按 Codec 默认值放行。 */
    private static Float explicit(JsonObject owner, String key) {
        JsonElement value = owner.get(key);
        if (value == null || value.isJsonNull()) return null;
        return value.getAsFloat();
    }

    /** 比例字段应当等于 1（满值），低于 1 记为违规。 */
    private static void checkFull(List<String> violations, String file, String where, String key, JsonObject owner) {
        Float value = explicit(owner, key);
        if (value != null && value < 1f) violations.add(file + " / " + where + "：" + key + " = " + value);
    }

    /** 陈旧度应当等于 0（出厂状态），大于 0 记为违规。 */
    private static void checkZero(List<String> violations, String file, String where, String key, JsonObject owner) {
        Float value = explicit(owner, key);
        if (value != null && value > 0f) violations.add(file + " / " + where + "：" + key + " = " + value);
    }
}
