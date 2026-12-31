package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 加载与物理线程共用的净矩约定，使用合成规格和点表验证。 */
class EngineCurveTest {
    private static final double RAD = Math.PI / 30;
    private static final String SPEC = """
            {"idle_rpm":800, "red_line_rpm":7000, "max_torque":200, "max_torque_rpm":[2500,3500],
             "max_power":100000, "max_power_rpm":[5600,6200], "idle_rpm_torque_ratio":0.4}
            """;

    /** 测试线程经正式编解码路径加载。
     * @param json 合成的内燃机字段
     * @return 解析成功的曲线，失败时抛出异常
     */
    private static EngineCurve read(String json) {
        return EngineCurve.CODEC.codec().parse(JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow();
    }

    /** 测试线程逐转速检查平台和全域极值。 */
    @Test void respectsBothPeakIntervalsAndTheRedline() {
        var c = read(SPEC);
        assertEquals(80, c.torqueAt(800 * RAD), 1e-9);
        assertEquals(2500, c.torqueStartRpm);
        assertEquals(3500, c.torqueEndRpm);
        assertEquals(5600, c.powerStartRpm);
        assertEquals(6200, c.powerEndRpm);
        for (int n = 1; n <= 7000; n++) {
            double t = c.torqueAt(n * RAD), p = t * (n * RAD);
            assertTrue(t > 0 && t <= 200 + 1e-9 && p <= 100000 + 1e-8);
            if (n >= 2500 && n <= 3500) assertEquals(200, t, 1e-9);
            if (n >= 5600 && n <= 6200) assertEquals(100000, p, 1e-8);
        }
        assertEquals(90000, 7000 * RAD * c.torqueAt(7000 * RAD), 1e-8);
        for (double w : new double[]{0, -100, 7001 * RAD, Double.NaN, Double.POSITIVE_INFINITY})
            assertEquals(0, c.torqueAt(w));
    }

    /** 测试线程验证功率插值、非连续同峰、末点到红线延拓及两种表示的往返。 */
    @Test void derivesFirstPeakWithoutOvershoot() {
        String table = """
                {"torque_curve":{"3000":100,"2000":200,"1000":100,"4000":100,"1800":200},"red_line_rpm":4500}
                """;
        var c = read(table);
        assertEquals(50, c.torqueAt(500 * RAD), 1e-9);
        assertEquals(140, c.torqueAt(2500 * RAD), 1e-9);
        assertEquals(1800, c.torqueStartRpm);
        assertEquals(2000, c.torqueEndRpm);
        assertEquals(2000, c.powerStartRpm);
        assertEquals(2000, c.powerEndRpm);
        assertEquals(400000 * RAD, c.maxPower, 1e-8);
        assertEquals(c.maxPower, 4500 * RAD * c.torqueAt(4500 * RAD), 1e-8);
        for (String input : new String[]{table, SPEC}) {
            var curve = read(input);
            var encoded = EngineCurve.CODEC.codec().encodeStart(JsonOps.INSTANCE, curve).getOrThrow();
            assertEquals(JsonParser.parseString(input), encoded);
            assertEquals(curve.maxPower, read(encoded.toString()).maxPower);
        }
    }

    /** 测试线程检查零宽过渡、默认红线、恒功率点和零矩末点。 */
    @Test void acceptsTouchingPeaksAndZeroEnd() {
        var c = read("{\"max_torque\":160,\"max_torque_rpm\":3400,\"max_power_rpm\":3400,\"max_power\":"
                + (160 * 3400 * RAD) + "}");
        assertEquals(160, c.torqueAt(3400 * RAD), 1e-9);
        assertEquals(7500, c.redLineRpm);
        c = read("{\"torque_curve\":{\"1000\":50,\"2000\":0,\"500\":100}}");
        assertEquals(2000, c.redLineRpm);
        assertEquals(1000, c.powerEndRpm);
        assertEquals(0, c.torqueAt(2000 * RAD));
        assertEquals(50000 * RAD, 710 * RAD * c.torqueAt(710 * RAD), 1e-9);
    }

    /** 测试线程验证键按数值排序，小数转速不舍入，缺省红线取最大转速。 */
    @Test void sortsRpmKeysNumerically() {
        var c = read("""
                {"torque_curve":{"10000":30,"950.25":100,"8e2":50,"4000":90}}
                """);
        assertEquals(10000, c.redLineRpm);
        assertEquals(950.25, c.torqueStartRpm);
        assertEquals(100, c.torqueAt(950.25 * RAD), 1e-9);
        assertEquals(4000, c.powerStartRpm);
        assertEquals(50, c.torqueAt(800 * RAD), 1e-9);
    }

    /** 测试线程验证满开、松油、损伤及怠速调速的净矩平衡。 */
    @Test void appliesDragExactlyOnce() {
        var c = read(SPEC);
        double w = 3000 * RAD;
        assertEquals(200, c.netTorque(w, 1, 12, 1, .2, .01), 1e-9);
        assertEquals(94, c.netTorque(w, .5, 12, 1, .2, .01), 1e-9);
        assertEquals(94, c.netTorque(w, 1, 12, .5, .2, .01), 1e-9);
        assertEquals(-12, c.netTorque(w, 0, 12, 1, .2, .01), 1e-9);
        assertEquals(0, c.netTorque(800 * RAD, 0, 9, 1, .2, .01), 1e-9);
        assertEquals(80, c.netTorque(0, 0, 0, 1, .2, .01), 1e-9);
        assertEquals(0, c.netTorque(0, 0, 0, 0, .2, .01));
    }

    /** 测试线程校验红线两侧连续性和无量纲衰减，覆盖规格、红线延拓和零净矩端点。 */
    @Test void fadesRedlineCombustionByRelativeOverspeed() {
        for (var curve : new EngineCurve[]{
                read(SPEC),
                read("""
                        {"torque_curve":{"500":50,"1800":100},"red_line_rpm":2400}
                        """),
                read("""
                        {"torque_curve":{"500":50,"3000":0}}
                        """)}) {
            double red = curve.redLineRpm * RAD;
            double burn = curve.torqueAt(red) + 12;
            assertEquals(burn, curve.overspeedBurn(Math.nextUp(red), 12), 1e-9);
            assertEquals(burn / 5, curve.overspeedBurn(1.04 * red, 12), 1e-9);
            assertEquals(burn / 25, curve.overspeedBurn(1.08 * red, 12), 1e-9);
            assertEquals(0, curve.overspeedBurn(100 * red, 12), 1e-9);
        }
    }

    /** 测试线程验证两种配置的互斥性、物理可行性及坏点拒绝。 */
    @Test void rejectsAmbiguousOrImpossibleData() {
        for (String input : new String[]{"{}", SPEC.replace("100000", "70000"), SPEC.replace("100000", "130000"),
                SPEC.replace("[2500,3500]", "[3500,2500]"), SPEC.replace("6200", "7100"),
                SPEC.replace("6200", "6200,6400"), SPEC.replace("0.4", "0"),
                SPEC.replace("{", "{\"torque_curve\":{\"500\":80,\"600\":90},"),
                "{\"torque_curve\":{\"500\":80,\"600\":90},\"red_line_power_ratio\":0.5}",
                "{\"torque_curve\":{\"500\":80,\"600\":90},\"red_line_rpm\":550}",
                "{\"torque_curve\":{\"500\":0,\"600\":80}}", "{\"torque_curve\":{\"500\":80}}",
                "{\"torque_curve\":{\"500\":20,\"500.0\":80}}", "{\"torque_curve\":{\"500\":20,\"600\":-1}}",
                "{\"torque_curve\":{\"500\":20,\"600\":1e999}}", "{\"torque_curve\":{\"500\":20,\"600\":[1,2]}}",
                "{\"torque_curve\":[[500,20],[600,80]]}", "{\"torque_curve\":{\"500\":20,\"rpm\":40}}",
                "{\"torque_curve\":{\"0\":20,\"600\":40}}", "{\"torque_curve\":{\"500\":20,\"1e999\":40}}"}) {
            assertTrue(EngineCurve.CODEC.codec().parse(JsonOps.INSTANCE, JsonParser.parseString(input))
                    .error().isPresent(), input);
        }
    }
}
