package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 测试线程验证电机规格、扭矩点表与电磁功率上限。 */
class MotorCurveTest {
    private static final double RAD = Math.PI / 30;

    /** 测试线程使用正式型号编解码器。
     * @param json 合成电机参数
     * @return 成功时返回电机曲线，解码失败抛出异常
     */
    private static MotorCurve read(String json) {
        return MotorCurve.CODEC.codec().parse(JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow();
    }

    /** 测试线程对照规格公式，覆盖默认值、零速、反转和超红线衰减。 */
    @Test void specificationMatchesPowerLawInBothDirections() {
        var c = read("{\"max_power\":30000}");
        assertEquals(0, c.torqueStartRpm);
        assertEquals(300 / RAD, c.torqueEndRpm, 1e-9);
        assertEquals(300 / RAD, c.powerStartRpm, 1e-9);
        assertEquals(10000, c.redLineRpm);
        assertEquals(100, c.torqueAt(0));
        for (int rpm = 0; rpm <= 11000; rpm++) {
            double w = rpm * RAD;
            double expected = w <= 300 ? 100
                    : rpm <= 10000 ? (30000 - 6000 * (w - 300) / (10000 * RAD - 300)) / w
                    : 24000 * Math.pow(.5, (rpm - 10000) / 1000.0) / w;
            assertEquals(expected, c.torqueAt(w), 1e-10);
            assertEquals(c.torqueAt(w), c.torqueAt(-w));
        }
        assertEquals(0, c.torqueAt(Double.NaN));
        assertEquals(0, c.torqueAt(Double.NEGATIVE_INFINITY));
    }

    /** 测试线程验证无序转速键、隐式起步矩、平台和末点恒功率延伸。 */
    @Test void tableDefinesStallTorqueAndContiguousPeaks() {
        var c = read("""
                {"torque_curve":{"8000":50,"2000":200,"4000.0":100},"red_line_rpm":9000}
                """);
        assertEquals(200, c.maxTorque);
        assertEquals(0, c.torqueStartRpm);
        assertEquals(2000, c.torqueEndRpm);
        assertEquals(400000 * RAD, c.maxPower, 1e-9);
        assertEquals(2000, c.powerStartRpm);
        assertEquals(9000, c.powerEndRpm);
        assertEquals(200, c.torqueAt(-500 * RAD));
        for (int n : new int[]{2000, 3400, 7654, 8500, 9000})
            assertEquals(c.maxPower, c.torqueAt(n * RAD) * n * RAD, 1e-9);
    }

    /** 测试线程验证零速首段内的功率顶点也参与电网预算，两个端点均可为零功率。 */
    @Test void firstSegmentIncludesInteriorPowerMaximum() {
        var c = read("{\"torque_curve\":{\"0\":200,\"1000\":0}}");
        assertEquals(1000, c.redLineRpm);
        assertEquals(100, c.torqueAt(500 * RAD), 1e-9);
        assertEquals(500, c.powerStartRpm);
        assertEquals(500, c.powerEndRpm);
        assertEquals(50000 * RAD, c.maxPower, 1e-9);
        assertEquals(0, c.torqueAt(1100 * RAD));
        var d = read("{\"torque_curve\":{\"0\":200,\"1000\":40,\"2500\":100}}");
        assertEquals(2500, d.powerStartRpm);
        assertEquals(250000 * RAD, d.maxPower, 1e-9);
        assertEquals(120, d.torqueAt(500 * RAD), 1e-9);
        assertEquals(145000 * RAD, d.torqueAt(1750 * RAD) * 1750 * RAD, 1e-9);
    }

    /** 测试线程核对显式零速、非整数转速键和规格字段往返时互斥。 */
    @Test void roundTripRetainsChosenRepresentation() {
        for (var json : new String[]{"{\"max_power\":32000,\"max_torque\":125,\"red_line_power_ratio\":1}",
                "{\"torque_curve\":{\"0\":20,\"1450.5\":100,\"7252.5\":20}}"}) {
            var c = read(json);
            var encoded = MotorCurve.CODEC.codec().encodeStart(JsonOps.INSTANCE, c).getOrThrow();
            assertEquals(JsonParser.parseString(json), encoded);
            assertEquals(c.maxPower, read(encoded.toString()).maxPower);
        }
    }

    /** 测试线程验证无效转速、别名重复、混用字段与不可达功率会在加载时被拒绝。 */
    @Test void rejectsInvalidMotorDefinitions() {
        for (String json : new String[]{"{}", "{\"max_power\":0}", "{\"max_power\":200000}",
                "{\"max_power\":10000,\"max_torque\":0}", "{\"max_power\":10000,\"red_line_power_ratio\":1.1}",
                "{\"torque_curve\":{\"0\":80}}", "{\"torque_curve\":{\"10\":0,\"200\":0}}",
                "{\"torque_curve\":{\"0\":80,\"0.0\":90}}", "{\"torque_curve\":{\"-1\":80,\"500\":90}}",
                "{\"torque_curve\":{\"0\":80,\"1e-999\":90}}", "{\"torque_curve\":{\"0\":80,\"500\":-1}}",
                "{\"torque_curve\":{\"0\":80,\"500\":1e999}}", "{\"torque_curve\":{\"0\":80,\"1e999\":30}}",
                "{\"torque_curve\":{\"0\":80,\"500\":40},\"max_power\":10000}",
                "{\"torque_curve\":{\"0\":80,\"500\":40},\"max_torque\":80}",
                "{\"torque_curve\":{\"0\":80,\"500\":40},\"red_line_power_ratio\":1}",
                "{\"torque_curve\":{\"0\":80,\"500\":40},\"red_line_rpm\":400}"}) {
            assertTrue(MotorCurve.CODEC.codec().parse(JsonOps.INSTANCE, JsonParser.parseString(json))
                    .error().isPresent(), json);
        }
    }
}
