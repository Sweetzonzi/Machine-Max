#!/usr/bin/env python3
"""脚本自检。

    python test_scripts.py            # 在 scripts/ 目录下直接跑
    python -m unittest test_scripts   # 或用 unittest

断言里的数值都来自实际内容包，用作回归基线：整车侧取 Machine-Max_K17，
单速车与传动箱取 Machine-Max_Civilian 的 mini_ev。
"""

import contextlib
import io
import json
import math
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
from types import SimpleNamespace
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import calibrate  # noqa: E402
import curve  # noqa: E402
import drag  # noqa: E402
import gears  # noqa: E402
import mmcal  # noqa: E402
from mmcal.curve_plot import target_curve, write_plot  # noqa: E402
import suspension  # noqa: E402

PACK_ROOT = Path(__file__).resolve().parents[3] / "src/main/resources/spark_modules"


def run_cli(module, argv):
    """跑一次入口脚本，返回 (退出码, stdout)。"""
    buffer = io.StringIO()
    with contextlib.redirect_stdout(buffer), contextlib.redirect_stderr(io.StringIO()):
        code = module.main(argv)
    return code, buffer.getvalue()


def run_json(module, argv):
    code, text = run_cli(module, argv)
    if code != 0:
        raise AssertionError(f"{module.__name__} 退出码 {code}")
    return json.loads(text)


def need_packs(cls):
    if not PACK_ROOT.is_dir():
        raise unittest.SkipTest(f"找不到内容包目录 {PACK_ROOT}")


class JsoncTest(unittest.TestCase):
    def test_strips_line_and_block_comments(self):
        text = '{\n  "a": 1, // 注释\n  /* 块注释 */\n  "b": "http://x//y"\n}'
        self.assertEqual(json.loads(mmcal.strip_jsonc(text)), {"a": 1, "b": "http://x//y"})

    def test_strips_trailing_commas(self):
        self.assertEqual(json.loads(mmcal.strip_jsonc('{"a": [1, 2,],}')), {"a": [1, 2]})


class ParseTest(unittest.TestCase):
    def test_power_units(self):
        self.assertAlmostEqual(mmcal.parse_power("500 PS"), 500 * mmcal.PS, places=3)
        self.assertAlmostEqual(mmcal.parse_power("368 kW"), 368000.0, places=3)
        self.assertAlmostEqual(mmcal.parse_power("500hp"), 500 * 745.6998715822702, places=3)

    def test_accel(self):
        v, seconds = mmcal.parse_accel("50:3.0")
        self.assertAlmostEqual(v, 50 / 3.6, places=6)
        self.assertAlmostEqual(seconds, 3.0)


class K17Test(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        need_packs(cls)
        cls.code, cls.text = run_cli(calibrate, ["--pack", "Machine-Max_K17",
                                                 "--pack-root", str(PACK_ROOT)])
        cls.json_code, cls.json_text = run_cli(
            calibrate, ["--pack", "Machine-Max_K17", "--pack-root", str(PACK_ROOT), "--json"])
        cls.data = json.loads(cls.json_text)

    def test_exit_ok(self):
        self.assertEqual(self.code, 0)
        self.assertEqual(self.json_code, 0)

    def test_mass_and_geometry(self):
        vehicle = self.data["vehicle"]
        self.assertAlmostEqual(vehicle["mass"], 22000.0, places=1)
        self.assertAlmostEqual(vehicle["operating_mass"], 22060.0, places=1)
        self.assertAlmostEqual(vehicle["occupant_mass"], 60.0, places=1)
        self.assertAlmostEqual(vehicle["power_to_weight_kw_per_t"],
                               self.data["power_source"]["peak_power"] / vehicle["operating_mass"])
        self.assertEqual(vehicle["wheels"], 8)
        self.assertAlmostEqual(vehicle["radius"], 0.84375, places=5)
        # 面积必须来自模型包围盒，不能等于 JSON 里的 -1
        self.assertGreater(vehicle["area"]["z"], 5.0)

    def test_material(self):
        self.assertAlmostEqual(self.data["vehicle"]["c_rr"], 0.04, places=4)
        self.assertAlmostEqual(self.data["vehicle"]["mu"], 1.5 * 0.7, places=4)

    def test_engine(self):
        source = self.data["power_source"]
        self.assertEqual(source["kind"], "内燃机")
        self.assertAlmostEqual(source["peak_power"], 551521.0, delta=200.0)
        self.assertAlmostEqual(source["peak_rpm"], 2401.0, places=0)
        self.assertAlmostEqual(source["power_util"], 0.937, delta=0.005)
        # 满负荷曲线必须达到标称净功率（≤1%）
        self.assertLess(abs(source["max_power"] - source["peak_power"]) / source["max_power"], 0.01)

    def test_gears(self):
        gears_data = self.data["gearbox"]["gears"]
        self.assertEqual(len(gears_data), 7)
        self.assertAlmostEqual(gears_data[0]["ratio"], 51.81, places=2)
        self.assertAlmostEqual(gears_data[-1]["ratio"], 9.54, places=2)
        self.assertAlmostEqual(gears_data[0]["force"] / 1000, 157.20, delta=0.05)
        self.assertTrue(all(g["bound"] == "动力源" for g in gears_data))

    def test_top_speed(self):
        top = self.data["top_speed"]["top"]
        vehicle = self.data["vehicle"]
        gears = self.data["gearbox"]["gears"]
        red = self.data["power_source"]["red_line_rpm"]
        expected = red * math.pi / 30 * vehicle["radius"] / gears[-1]["ratio"] * mmcal.KMH
        self.assertAlmostEqual(top["red_kmh"], expected)
        self.assertAlmostEqual(top["kmh"], expected)
        self.assertEqual(top["bound"], "红线")
        self.assertEqual(top["gear"], len(gears))
        self.assertGreater(top["forces"]["traction"], top["forces"]["aero"] + top["forces"]["rolling"])

    def test_drag_area_can_limit_top_speed_before_redline(self):
        """把红线车速处的压差阻力设为净牵引力的两倍，验证功率平衡根。"""
        top = self.data["top_speed"]["top"]
        area = 2 * top["forces"]["traction"] / (.5 * mmcal.RHO * (top["kmh"] / mmcal.KMH) ** 2)
        args = ["--pack", "Machine-Max_K17", "--pack-root", str(PACK_ROOT),
                "--cd-area", str(area), "--json"]
        loaded = run_json(calibrate, args)["top_speed"]["top"]
        empty = run_json(calibrate, args + ["--occupant-mass", "0"])["top_speed"]["top"]
        self.assertLess(loaded["kmh"], empty["kmh"])
        self.assertLess(empty["kmh"], top["kmh"])
        for row in (loaded, empty):
            self.assertEqual(row["bound"], "功率")
            drag_n = .5 * mmcal.RHO * area * (row["kmh"] / mmcal.KMH) ** 2
            self.assertAlmostEqual(row["forces"]["traction"], drag_n + row["forces"]["rolling"])

    def test_aero_defaults_to_unit_coefficient(self):
        part = SimpleNamespace(hydro=None, projected_area=(2, 3, 4), hitboxes={},
                               part_id="blank", name="root", mass=1)
        result = mmcal.drag_area(SimpleNamespace(sub_parts=[part]))
        self.assertEqual(result["default"], 1)
        self.assertEqual(result["total"], 4)

    def test_ground_pack_uses_tuned_coefficient(self):
        vehicle = self.data["vehicle"]
        self.assertEqual(vehicle["aero_source"], "pack")
        self.assertNotIn("engagement_compression", vehicle)
        top = self.data["top_speed"]["top"]
        expected = .5 * mmcal.RHO * vehicle["cd_area"] * (top["kmh"] / mmcal.KMH) ** 2
        self.assertAlmostEqual(top["forces"]["aero"], expected, places=5)

    def test_empty_vehicle_uses_empty_mass_in_physics(self):
        empty = run_json(calibrate, ["--pack", "Machine-Max_K17",
                                     "--pack-root", str(PACK_ROOT),
                                     "--occupant-mass", "0", "--json"])
        self.assertEqual(empty["vehicle"]["operating_mass"], empty["vehicle"]["mass"])
        self.assertGreater(empty["gearbox"]["gears"][0]["accel"],
                           self.data["gearbox"]["gears"][0]["accel"])
        # 红线约束下，空车滚阻较小，同一传动比的红线车速相同。
        light, loaded = empty["top_speed"]["top"], self.data["top_speed"]["top"]
        self.assertEqual(light["kmh"], loaded["kmh"])
        self.assertAlmostEqual(loaded["forces"]["rolling"] - light["forces"]["rolling"],
                               self.data["vehicle"]["occupant_mass"] * mmcal.G * self.data["vehicle"]["c_rr"])
        self.assertIn("## 摘要", self.text)

    def test_gear_force_limited_by_tire_grip_or_source(self):
        registry = mmcal.Registry()
        registry.load_root(PACK_ROOT)
        vehicle = mmcal.resolve_vehicle(registry, registry.packs["machine_max:k17"], "k17")
        source = mmcal.Engine.from_entry(registry.need("subsystems", "k17:k17_engine", "test"))
        gearbox = mmcal.Gearbox.from_entry(
            registry.need("subsystems", "k17:k17_gearbox", "test"))
        material = mmcal.Material.from_entry(
            registry.need("materials", "machine_max:off_road_tire", "test"))
        drive = mmcal.drive_system(vehicle, registry)
        sol = mmcal.solve(vehicle, source, gearbox, drive, material)
        grip = sol.mu * sol.mass * mmcal.G * sol.n_driven / sol.n_total
        for row in sol.gears:
            force = source.max_torque * row["ratio"] / sol.r
            self.assertAlmostEqual(row["force"], min(grip, force))
            self.assertEqual(row["bound"], "附着" if grip < force else "动力源")
        self.assertAlmostEqual(sol.gears[0]["accel"], sol.gears[0]["force"] / sol.mass)


class WheelTreeTest(unittest.TestCase):
    def test_balanced_wheel_branches(self):
        systems = {
            "engine": dict(type="machine_max:engine", definition="engine", power_output="box"),
            "box": dict(type="machine_max:gearbox", definition="box", power_output="center"),
            "center": dict(type="machine_max:transmission", definition="transfer", power_outputs={"a": 2, "b": 3}),
            "a": dict(type="machine_max:transmission", definition="diff", power_outputs={"fl": 3, "fr": 3}),
            "b": dict(type="machine_max:transmission", definition="diff", power_outputs={"rl": 2, "rr": 2}),
        }
        parts = [SimpleNamespace(part_id="body", subsystems=systems, hitboxes={})]
        for name in ("fl", "fr", "rl", "rr"):
            systems[name] = dict(type="machine_max:wheel_driver", definition="wheel")
            parts.append(SimpleNamespace(part_id=name, subsystems={}, hitboxes={"wheel": {"type": "wheel"}},
                                         geo={"wheel": [{"size": [4, 16, 16]}]}))
        vehicle = mmcal.Vehicle("fixture", Path("fixture.json"), parts)
        definitions = {"engine": dict(idle_rpm=600, torque_curve={"600": 100, "3000": 100}),
                       "box": dict(final_ratio=5, ratios=[0, 2]), "wheel": {}}
        registry = SimpleNamespace(need=lambda kind, key, part: SimpleNamespace(
            data=definitions[key], pack=SimpleNamespace(namespace="fixture"), path=Path(key)))
        drive = gears.collect_drive(vehicle, registry)
        self.assertEqual(drive["transmission"].ratios, dict.fromkeys(("fl", "fr", "rl", "rr"), 6))
        self.assertEqual(drive["gearbox"].final_ratio, 5)
        systems["b"]["power_outputs"]["rr"] = 1
        with self.assertRaisesRegex(SystemExit, "逐轴求解"):
            mmcal.drive_system(vehicle, registry)
        del systems["b"]["power_outputs"]["rr"]
        with self.assertRaisesRegex(SystemExit, "逐轴求解"):
            mmcal.drive_system(vehicle, registry)
        systems["b"]["power_outputs"]["rr"] = 2
        systems["b"]["power_outputs"]["a"] = 1
        with self.assertRaisesRegex(SystemExit, "汇合或回路"):
            mmcal.drive_system(vehicle, registry)


class TransmissionTest(unittest.TestCase):
    """传动箱 power_outputs 的减速比必须进总传动比。"""

    @classmethod
    def setUpClass(cls):
        need_packs(cls)
        _, cls.mini_text = run_cli(calibrate, ["--pack", "Machine-Max_Civilian",
                                               "--template", "mini_ev",
                                               "--pack-root", str(PACK_ROOT)])
        cls.mini = run_json(calibrate, ["--pack", "Machine-Max_Civilian", "--template", "mini_ev",
                                        "--pack-root", str(PACK_ROOT), "--json"])
        cls.k17 = run_json(calibrate, ["--pack", "Machine-Max_K17",
                                       "--pack-root", str(PACK_ROOT), "--json"])

    def test_mini_ev_ratio(self):
        transmission = self.mini["transmission"]
        self.assertEqual(transmission["ratio"], 8.0)
        self.assertEqual(transmission["outputs"],
                         {"subsystem.machine_max.left_back_wheel_driver": 8.0,
                          "subsystem.machine_max.right_back_wheel_driver": 8.0})
        # 无变速箱时总传动比就是传动箱减速比
        self.assertEqual(self.mini["gearbox"]["gears"][0]["ratio"], 8.0)

    def test_mini_ev_top_speed(self):
        top = self.mini["top_speed"]["top"]
        forces = top["forces"]
        vehicle = self.mini["vehicle"]
        expected = math.sqrt((forces["traction"] - forces["rolling"]) /
                             (.5 * mmcal.RHO * vehicle["cd_area"]))
        self.assertAlmostEqual(top["kmh"], expected * mmcal.KMH)
        self.assertLess(top["kmh"], top["red_kmh"])
        self.assertAlmostEqual(top["red_kmh"], self.mini["power_source"]["red_line_rpm"]
                               * math.pi / 30 * vehicle["radius"] / self.mini["transmission"]["ratio"] * mmcal.KMH)
        self.assertEqual(top["bound"], "功率")

    def test_k17_ratio_is_one(self):
        self.assertEqual(self.k17["transmission"]["ratio"], 1.0)
        # 7 档 = 0.867 × final_ratio 11 × r_trans 1
        self.assertAlmostEqual(self.k17["gearbox"]["gears"][-1]["ratio"], 9.54, places=2)

    def test_missing_gearbox_keeps_transmission(self):
        """没有变速箱时挡位退化为 1.00，传动箱减速比照常生效。"""
        self.assertEqual(self.mini["gearbox"]["source"], "")
        self.assertGreater(self.mini["transmission"]["ratio"], 1.0)
        self.assertIn("传动箱减速比", self.mini_text)
        self.assertIn("| 变速箱 | 无 |", self.mini_text)


class MotorTest(unittest.TestCase):
    def setUp(self):
        self.motor = mmcal.Motor(max_power=20000.0, max_torque=85.0, red_line_rpm=10000.0,
                                 red_line_power_ratio=0.8, damping=[2.0, 0.05, 0.00005],
                                 source="test")

    def test_base_speed(self):
        base_rad = 20000.0 / 85.0
        self.assertAlmostEqual(self.motor.base_rpm, base_rad * 30 / math.pi, places=3)

    def test_curve_shape(self):
        # 恒扭矩区、基速处满功率、红线处按比例衰减
        self.assertAlmostEqual(self.motor.torque(100.0), 85.0, places=6)
        self.assertAlmostEqual(self.motor.curve_power(self.motor.base_rpm), 20000.0, delta=1.0)
        self.assertAlmostEqual(self.motor.curve_power(10000.0), 16000.0, delta=1.0)

    def test_motor_drag_uses_angular_speed_and_blends_at_low_rpm(self):
        self.assertEqual(self.motor.torque(0.0), self.motor.max_torque)
        for rpm in (0, 100, 200, 5000, -5000):
            w = abs(rpm) * math.pi / 30
            expected = min(1.0, abs(rpm) / 200) * (2 + 0.05 * w + 0.00005 * w ** 2)
            self.assertAlmostEqual(self.motor.damping_torque(rpm), expected)

    def test_raw_torque_defaults_to_torque(self):
        self.assertAlmostEqual(self.motor.raw_torque(5000.0), self.motor.torque(5000.0))


    def test_motor_spec_and_map_share_the_same_curve(self):
        spec = self.motor
        fields = spec.fields(points=True)
        self.assertEqual(set(fields), {"red_line_rpm", "torque_curve"})
        self.assertEqual(len(fields["torque_curve"]), 2)
        table = mmcal.Motor(**fields, damping=spec.damping)
        for rpm in (0, 25, -500, -spec.base_rpm, spec.base_rpm, 6500, 10000, -11000):
            self.assertAlmostEqual(table.torque(rpm), spec.torque(rpm))
        self.assertEqual(table.max_torque_rpm, 0)
        self.assertAlmostEqual(table.torque_end, spec.base_rpm)
        self.assertEqual(table.fields(), fields)

    def test_motor_stall_segment_reaches_peak_between_points(self):
        motor = mmcal.Motor(torque_curve={"1000": 0, "0": 200}, damping=[1])
        self.assertEqual(motor.max_power_rpm, 500)
        self.assertAlmostEqual(motor.max_power, 50000 * math.pi / 30)
        self.assertAlmostEqual(motor.torque(-250), 150)
        self.assertEqual(motor.torque(1000), 0)
        self.assertEqual(motor.net_torque(1000), -1)
        lo, hi, peak, _ = curve.power_band(motor)
        self.assertAlmostEqual(lo, 500 * (1 - math.sqrt(.1)))
        self.assertAlmostEqual(hi, 500 * (1 + math.sqrt(.1)))
        self.assertAlmostEqual(peak, motor.max_power)
        self.assertEqual(curve.rows_csv(motor, 100)[0][:2], (0, 200))

    def test_motor_power_band_and_decimal_keys(self):
        motor = mmcal.Motor(torque_curve={"5000": 40, "2500": 0, "1000.5": 200, "2001": 100},
                            red_line_rpm=6000)
        lo, hi, _, at = curve.power_band(motor)
        self.assertAlmostEqual(lo, .9 * 1000.5)
        self.assertAlmostEqual(hi, 2001 + 499 * .1)
        self.assertEqual(at, 1000.5)
        self.assertEqual(motor.power_end, 2001)
        self.assertAlmostEqual(motor.curve_power(6000), motor.curve_power(5000))
        self.assertAlmostEqual(motor.curve_power(6600), motor.curve_power(5000) * .5)
        self.assertIn("1000.5", motor.fields()["torque_curve"])
        self.assertNotIn("0", motor.fields()["torque_curve"])
        _, data = curve.report_text("motor", motor, 7)
        self.assertEqual(data["mode"], "torque_curve")
        self.assertEqual(data["power_peak_end_rpm"], 2001)

    def test_motor_rejects_invalid_combinations(self):
        points = {"0": 12, "400": 10}
        for bad in ({"max_power": 1200}, {"max_torque": 100}, {"red_line_power_ratio": .8},
                    {"red_line_rpm": 300}):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                mmcal.Motor(torque_curve=points, **bad)
        for bad in ({}, {"0": 100}, {"0": 5, "0.0": 4}, {"0": 10, "1e-999": 4},
                    {"0": 0, "1": 0}, {"1": 10, "2": -1}, {"-1": 10, "2": 1}, {"0": math.inf, "1": 1}):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                mmcal.Motor(torque_curve=bad)
        with self.assertRaises(ValueError):
            mmcal.Motor(1e6, 100, 2000)

    def test_motor_table_editor_keeps_only_map_and_shared_fields(self):
        motor = mmcal.Motor(torque_curve={"0": 170, "1250.25": 125, "5000": 45}, source="demo:motor")
        with tempfile.TemporaryDirectory() as tmp:
            page = Path(tmp) / "motor.html"
            write_plot(page, motor, "motor")
            html = page.read_text(encoding="utf-8")
            data = html.split('<script id="presets" type="application/json">')[1].split("</script>")[0]
            preset, = json.loads(data)
            self.assertEqual(preset["fields"], dict(motor.fields(), damping_factors=motor.damping))
            self.assertNotIn("max_power", preset["fields"])
            self.assertNotIn("idle_rpm", preset["fields"])


class CurvePlotTest(unittest.TestCase):
    """用构造的扭矩和功率目标检查试算曲线，独立于具体车包。"""

    def setUp(self):
        self.demo = dict(max_power=80000, max_torque=180, idle_rpm=800, idle_rpm_torque_ratio=.4,
                         max_torque_rpm=3200, max_power_rpm=5500, red_line_rpm=7000,
                         red_line_power_ratio=.6, damping_factors=[5, .01])
        self.engine = mmcal.Engine(self.demo, "demo:a&b")

    def test_table_peaks_are_exact_and_mixed_modes_fail(self):
        rows = {"4000": 0, "3000": 120, "2001.5": 150, "800": 65, "2400": 150}
        engine = mmcal.Engine(dict(torque_curve=rows), "demo:points")
        self.assertEqual(engine.max_torque_rpm, 2001.5)
        self.assertEqual(engine.torque_end, 2400)
        self.assertEqual(engine.max_power_rpm, 2400)
        self.assertEqual(engine.power_end, 3000)
        self.assertAlmostEqual(engine.net_power(2630), 360000 * math.pi / 30)
        self.assertEqual(engine.torque(4001), 0)
        self.assertEqual(engine.fields()["torque_curve"], rows)
        self.assertEqual(list(engine.fields()["torque_curve"]), ["800", "2001.5", "2400", "3000", "4000"])
        self.assertEqual(engine.red_line_rpm, 4000)
        for field in self.demo.keys() & set(mmcal.Engine.spec_fields):
            with self.subTest(field=field), self.assertRaises(ValueError):
                mmcal.Engine({"torque_curve": rows, field: self.demo[field]}, "demo:bad")

    def test_fractional_rpm_export_round_trip(self):
        engine = mmcal.Engine(dict(self.demo, max_torque_rpm=3210.125), "demo:decimal")
        exported = json.loads(json.dumps(engine.fields(points=True)))
        self.assertIn("3210.125", exported["torque_curve"])
        self.assertEqual(mmcal.Engine(exported, "demo:expanded").points, engine.points)

    def test_invalid_points_and_incompatible_ranges(self):
        for bad in ({}, {"500": 1}, {"500": 1, "500.0": 2}, {"500": 0, "501": 2},
                    {"500": 1, "700": -1}, {"300": 5, "700": float("inf")}, {"0": 1, "700": 2},
                    {"rpm": 1, "700": 2}, {"1e999": 1, "700": 2}, [[500, 1], [700, 2]]):
            with self.subTest(rows=bad), self.assertRaises(ValueError):
                mmcal.Engine(dict(torque_curve=bad), "demo:bad")
        for kwargs in (dict(max_power=50000), dict(max_torque_rpm=[3100, 3050]),
                       dict(max_power_rpm=[3800, 5500]), dict(max_power_rpm=[5500, 7200])):
            with self.subTest(kwargs=kwargs), self.assertRaises(ValueError):
                mmcal.Engine(dict(self.demo, **kwargs), "demo:bad")

    def test_expansion_preserves_power_and_high_drag_does_not_cut_full_load(self):
        spec = dict(self.demo, max_torque_rpm=[2500, 3200], max_power_rpm=[5400, 6000])
        engine = mmcal.Engine(spec, "demo:spec")
        table = mmcal.Engine(dict(engine.fields(points=True), damping_factors=[100]), "demo:table")
        self.assertEqual(table.max_torque_rpm, 2500)
        self.assertEqual(table.torque_end, 3200)
        self.assertEqual(table.max_power_rpm, 5400)
        self.assertEqual(table.power_end, 6000)
        self.assertAlmostEqual(table.max_power, spec["max_power"])
        self.assertAlmostEqual(table.net_torque(3000), spec["max_torque"])
        self.assertLess(table.power_utilization(), engine.power_utilization())
        for rpm, gross, drag, net, power, net_power in curve.rows_csv(table, 125):
            self.assertAlmostEqual(gross - drag, net)
            self.assertAlmostEqual(net, engine.torque(rpm))
            self.assertAlmostEqual(power - net_power, drag * rpm * math.pi / 30)
        for n in range(0, 7100, 7):
            self.assertEqual(table.net_torque(n), engine.net_torque(n))
            self.assertLessEqual(table.net_power(n), spec["max_power"] + 1e-8)

    def test_table_power_band_stops_at_first_valley(self):
        engine = mmcal.Engine(dict(torque_curve={"500": 20, "2000": 200, "3000": 0, "4000": 100}),
                              "demo:two")
        lo, hi, peak, at = curve.power_band(engine)
        self.assertEqual(at, 2000)
        self.assertLess(lo, at)
        self.assertAlmostEqual(hi, 2100)
        self.assertAlmostEqual(engine.net_power(lo), .9 * peak)
        self.assertAlmostEqual(engine.net_power(hi), .9 * peak)

    def test_target_peaks_and_redline(self):
        # 两峰之间的恒扭矩线和恒功率线交点分别靠近左端、居中、靠近右端。
        for cross in (3300, 4500, 5700):
            rated_kw = 175 * cross * math.pi / 30000
            torque = target_curve(self.engine, 175, 3200, rated_kw, 5800)
            self.assertAlmostEqual(torque(800), 175 * .4)
            self.assertAlmostEqual(torque(3200), 175)
            self.assertAlmostEqual(torque(5800) * 5800 * math.pi / 30000, rated_kw)
            self.assertAlmostEqual(torque(7000) * 7000 * math.pi / 30000, .9 * rated_kw)
            for rpm in range(801, 7001):
                prev, now = torque(rpm - 1), torque(rpm)
                self.assertGreater(now, 0)
                self.assertEqual(now > prev, rpm <= 3200)
                self.assertEqual(now * rpm > prev * (rpm - 1), rpm <= 5800)
            # 两个指定峰值处，左右斜率都趋近于零。
            for rpm, fn in ((3200, torque), (5800, lambda n: torque(n) * n * math.pi / 30000)):
                for offset in (-.01, .01):
                    self.assertAlmostEqual(fn(rpm + offset), fn(rpm), delta=1e-6)

    def test_incompatible_targets(self):
        for values in ((180, 3200, 55, 5800), (180, 3200, 120, 5800),
                       (180, 3200, 80, 3200), (180, 300, 80, 5800), (180, 3200, 80, 7200),
                       (float("nan"), 3200, 80, 5800), (180, 3200, 0, 5800)):
            with self.subTest(values=values), self.assertRaises(ValueError):
                target_curve(self.engine, *values)
        motor = mmcal.Motor(12000, 60, 9000, .8, [.5], "demo:motor")
        with self.assertRaisesRegex(ValueError, "内燃机"):
            target_curve(motor, 180, 3200, 80, 5800)

    def test_zero_redline_output_has_no_reserve_ratio(self):
        self.engine = mmcal.Engine(dict(self.demo, red_line_power_ratio=0), "demo:cut")
        motor = mmcal.Motor(12000, 60, 9000, 0, [.18], "demo:m")
        for source in (self.engine, motor):
            with self.subTest(source=source.source):
                _, report = curve.report_text("demo", source, 3)
                self.assertEqual(report["red_line_torque"], 0)
                self.assertIsNone(report["reserve"])

    def test_slider_presets_follow_fields_and_escape_names(self):
        motor = mmcal.Motor(12000, 60, 9000, .78, [.18, .00055], "demo:</script><script>oops")
        with tempfile.TemporaryDirectory() as tmp:
            page = Path(tmp) / "motor.html"
            write_plot(page, motor, "motor")
            html = page.read_text(encoding="utf-8")
            self.assertNotIn(motor.source, html)
            data = html.split('<script id="presets" type="application/json">')[1].split("</script>")[0]
            preset, = json.loads(data)
            self.assertEqual(preset["name"], motor.source)
            self.assertEqual(preset["fields"], dict(max_power=12000, max_torque=60,
                            red_line_rpm=9000, red_line_power_ratio=.78, damping_factors=[.18, .00055]))
            self.assertNotIn("trial", preset)

    def test_slider_trial_uses_initial_damping(self):
        target = [175, 3200, 85, 5800]
        with tempfile.TemporaryDirectory() as tmp:
            page = Path(tmp) / "engine.html"
            write_plot(page, self.engine, "demo", target)
            html = page.read_text(encoding="utf-8")
            data = html.split('<script id="presets" type="application/json">')[1].split("</script>")[0]
            preset, = json.loads(data)
            self.assertEqual(preset["goal"], target)
            self.assertEqual(preset["fields"]["idle_rpm_torque_ratio"], self.engine.idle_ratio)
            self.assertEqual(preset["fields"], self.demo)
            self.assertNotIn("red_line_torque_ratio", preset["fields"])
            points = {n: (t, drag) for n, t, drag in preset["trial"]}
            self.assertAlmostEqual(points[target[1]][0], target[0])
            self.assertAlmostEqual(points[target[3]][0] * target[3] * math.pi / 30000, target[2])
            for n, (_, drag) in points.items():
                self.assertAlmostEqual(drag, -self.engine.damping_torque(n))

    def test_svg_html_and_source_unchanged(self):
        target = [175, 3200, 85, 5800]
        before = self.engine.peak_net_power()
        with tempfile.TemporaryDirectory() as tmp:
            svg = Path(tmp) / "subdir" / "plot.svg"
            write_plot(svg, self.engine, "<demo>", target)
            root = ET.parse(svg).getroot()
            self.assertIn("<demo>", root.find("{*}title").text)
            self.assertEqual(len(root.findall(".//{*}polyline")), 6)
            page = svg.with_suffix(".html")
            write_plot(page, self.engine, "<demo>", target)
            html = page.read_text(encoding="utf-8")
            self.assertNotIn("<demo>", html)
            self.assertIn('type="range"', html)
            self.assertNotIn("<script src=", html)
            with self.assertRaises(ValueError):
                write_plot(svg.with_suffix(".json"), self.engine, "x")
        self.assertEqual(self.engine.peak_net_power(), before)


class CurveTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        need_packs(cls)
        cls.k17 = run_json(curve, ["--pack", "Machine-Max_K17",
                                   "--pack-root", str(PACK_ROOT), "--json"])
        cls.ev_args = ["--pack", "Machine-Max_Civilian", "--subsystem", "machine_max:mini_ev_motor",
                       "--pack-root", str(PACK_ROOT)]
        cls.ev = run_json(curve, cls.ev_args + ["--json"])

    def test_engine_shape(self):
        self.assertAlmostEqual(self.k17["curve_peak"], 551520.9, delta=200.0)
        self.assertAlmostEqual(self.k17["torque_peak"], 2560.0, places=3)
        self.assertAlmostEqual(self.k17["torque_peak_rpm"], 2000.0, places=0)
        self.assertIsNone(self.k17["cap_onset_rpm"])

    def test_max_power_deviation(self):
        # 满负荷净功率峰值应与标称值一致
        self.assertLess(abs(self.k17["max_power_deviation"]), 0.01)

    def test_power_band_covers_upper_rpm(self):
        band = self.k17["power_band"]
        self.assertAlmostEqual(band["high"], 3000.0, delta=1.0)
        self.assertGreater(band["high"] - band["low"], 1000.0)

    def test_motor_by_subsystem(self):
        self.assertEqual(self.ev["kind"], "电机")
        self.assertAlmostEqual(self.ev["max_power"], 20000.0, places=3)
        self.assertAlmostEqual(self.ev["torque_peak_rpm"], self.ev["curve_peak_rpm"] - 1, delta=2)
        self.assertGreater(self.ev["power_band"]["high"] - self.ev["power_band"]["low"], 3000.0)

    def test_export_motor_points(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "points.json"
            result = run_json(curve, self.ev_args + ["--json", "--export-curve", str(path)])
            table = mmcal.Motor(**json.loads(path.read_text(encoding="utf-8")))
            self.assertAlmostEqual(table.max_power, result["max_power"])
            self.assertAlmostEqual(table.torque(0), result["torque_peak"])

    def test_csv_has_one_row_per_step(self):
        code, text = run_cli(curve, ["--pack", "Machine-Max_K17", "--csv", "--step", "500",
                                     "--pack-root", str(PACK_ROOT)])
        self.assertEqual(code, 0)
        lines = text.strip().splitlines()
        self.assertEqual(len(lines), 7)          # 表头 + 500…3000
        self.assertTrue(lines[1].startswith("500.0,"))

    def test_plot_keeps_json_and_csv_outputs(self):
        with tempfile.TemporaryDirectory() as tmp:
            svg = Path(tmp) / "motor.svg"
            args = self.ev_args + ["--plot", str(svg)]
            self.assertEqual(run_json(curve, args + ["--json"]), self.ev)
            self.assertEqual(len(ET.parse(svg).findall(".//{*}polyline")), 4)
            self.assertEqual(run_cli(curve, args + ["--csv"]), run_cli(curve, self.ev_args + ["--csv"]))
            with self.assertRaises(SystemExit) as err:
                run_cli(curve, self.ev_args + ["--target", "175", "3200", "85", "5800"])
            self.assertEqual(err.exception.code, 2)


class DragTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        need_packs(cls)
        cls.data = run_json(drag, ["--pack", "Machine-Max_K17", "--speeds", "40,93",
                                   "--pack-root", str(PACK_ROOT), "--json"])

    def test_rolling(self):
        self.assertAlmostEqual(self.data["c_rr"], 0.04, places=4)
        self.assertAlmostEqual(self.data["operating_mass"], 22060.0)
        self.assertAlmostEqual(self.data["rolling_force"],
                               self.data["c_rr"] * self.data["operating_mass"] * mmcal.G)

    def test_areas(self):
        self.assertAlmostEqual(self.data["front_area_sum"], 21.94, delta=0.2)
        self.assertAlmostEqual(self.data["cd_area"], 7.312, delta=0.001)

    def test_world_speed_sets_dynamic_pressure(self):
        row = run_json(drag, ["--pack", "Machine-Max_K17", "--speeds", "0,36,72,108",
                              "--json", "--pack-root", str(PACK_ROOT)])
        self.assertNotIn("engagement_compression", row)
        self.assertEqual(row["cd_area"], self.data["cd_area"])
        self.assertEqual(row["rolling_force"], self.data["rolling_force"])
        for speed, sample in zip((0, 10, 20, 30), row["speeds"], strict=True):
            expected = .5 * mmcal.RHO * row["cd_area"] * speed ** 2
            self.assertAlmostEqual(sample["aero"], expected)
            self.assertAlmostEqual(sample["wheel_power"], (expected + row["rolling_force"]) * speed)

    def test_vehicle_tools_reject_projectile_settings(self):
        for entry in (drag, calibrate):
            for value in ("1", "3", "8", "nan", "inf", "0.5", "8.1"):
                with self.assertRaises(SystemExit) as err:
                    run_cli(entry, ["--engagement-compression", value, "--list"])
                self.assertEqual(err.exception.code, 2)

    def test_parts_sum_to_total(self):
        self.assertAlmostEqual(sum(p["mass"] for p in self.data["parts"]),
                               self.data["mass"], places=1)
        self.assertAlmostEqual(sum(p["area"] for p in self.data["parts"]),
                               self.data["front_area_sum"], places=2)
        self.assertAlmostEqual(sum(p["cd_area"] for p in self.data["parts"]),
                               self.data["cd_area"], places=2)

    def test_hull_is_largest(self):
        self.assertEqual(self.data["parts"][0]["name"].split("/")[0], "k17_hull")

    def test_speeds(self):
        rows = self.data["speeds"]
        self.assertEqual([r["kmh"] for r in rows], [40.0, 93.0])
        self.assertAlmostEqual(rows[1]["total"], rows[1]["aero"] + rows[1]["rolling"], places=6)
        self.assertGreater(rows[1]["wheel_power"], rows[0]["wheel_power"])


class GearsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        need_packs(cls)
        cls.k17 = run_json(gears, ["--pack", "Machine-Max_K17",
                                   "--pack-root", str(PACK_ROOT), "--json"])
        cls.mini = run_json(gears, ["--pack", "Machine-Max_Civilian", "--template", "mini_ev",
                                    "--pack-root", str(PACK_ROOT), "--json"])

    def test_k17_chain(self):
        self.assertEqual(self.k17["transmission"]["ratio"], 1.0)
        self.assertEqual(len(self.k17["gears"]), 7)
        self.assertAlmostEqual(self.k17["gears"][-1]["ratio"], 9.54, places=2)
        self.assertAlmostEqual(self.k17["gears"][-1]["red_kmh"], 100.1, delta=0.2)

    def test_k17_steps(self):
        self.assertAlmostEqual(self.k17["gears"][0]["step"], 51.81 / 34.54, places=3)
        self.assertIsNone(self.k17["gears"][-1]["step"])

    def test_mini_ev_single_gear(self):
        self.assertEqual(self.mini["gearbox"]["source"], "")
        self.assertEqual(self.mini["transmission"]["ratio"], 8.0)
        self.assertEqual(len(self.mini["gears"]), 1)
        self.assertAlmostEqual(self.mini["gears"][0]["red_kmh"], 162.7, delta=0.5)

    def test_without_power_source(self):
        """动力源还没配时，传动比链照样能给出来，只是没有红线车速。"""
        original = mmcal.vehicle.Vehicle.power_source_ref
        mmcal.vehicle.Vehicle.power_source_ref = lambda self: (None, None, False)
        try:
            data = run_json(gears, ["--pack", "Machine-Max_K17",
                                    "--pack-root", str(PACK_ROOT), "--json"])
        finally:
            mmcal.vehicle.Vehicle.power_source_ref = original
        self.assertEqual(len(data["gears"]), 7)
        self.assertIsNone(data["gears"][0]["red_kmh"])
        self.assertAlmostEqual(data["gears"][0]["ratio"], 51.81, places=2)


class TrackTest(unittest.TestCase):
    """履带驱动：驱动端是主动轮，半径取主动轮碰撞球而不是最大的负重轮。"""

    @classmethod
    def setUpClass(cls):
        need_packs(cls)
        cls.two = run_json(calibrate, ["--pack", "Machine-Max_2S38",
                                       "--pack-root", str(PACK_ROOT), "--json"])
        cls.mtlb = run_json(calibrate, ["--pack", "Machine-Max_MTLB", "--template", "mtlb",
                                        "--pack-root", str(PACK_ROOT), "--json"])
        cls.pkt = run_json(calibrate, ["--pack", "Machine-Max_MTLB", "--template", "mtlb_pkt",
                                       "--pack-root", str(PACK_ROOT), "--json"])

    def test_drive_is_track(self):
        vehicle = self.two["vehicle"]
        self.assertEqual(vehicle["drive_kind"], "track")
        self.assertAlmostEqual(vehicle["mass"], 21500.0, places=1)
        # 主动轮 0.38378 m；车上最大的轮面是负重轮 0.34891 m，两者不能混
        self.assertAlmostEqual(vehicle["radius"], 0.38378, places=5)
        self.assertEqual(self.two["wheel"]["driven"], self.two["wheel"]["total"])

    def test_drive_system_skips_roadwheels(self):
        registry = mmcal.Registry()
        registry.load_root(PACK_ROOT)
        vehicle = mmcal.resolve_vehicle(registry, registry.packs["machine_max:mtlb"], "mtlb")
        drive = mmcal.drive_system(vehicle, registry)
        self.assertEqual(drive["kind"], "track")
        self.assertEqual(len(drive["ends"]), 2)
        self.assertEqual(drive["total"], 2)          # 两条履带都驱动，附着按全车重量
        self.assertAlmostEqual(drive["radius"], 0.33094, places=5)

    def test_2s38_top_speed_is_red_line_bound(self):
        top = self.two["top_speed"]["top"]
        self.assertAlmostEqual(top["red_kmh"], 70.1, delta=0.2)
        self.assertAlmostEqual(top["kmh"], 70.1, delta=0.2)
        self.assertEqual(top["bound"], "红线")
        self.assertEqual(top["gear"], 12)

    def test_2s38_engine_matches_rated_power(self):
        source = self.two["power_source"]
        self.assertAlmostEqual(source["peak_power"], 368000.0, delta=200.0)
        self.assertAlmostEqual(source["peak_rpm"], 2600.0, places=0)
        self.assertLess(abs(source["max_power"] - source["peak_power"]) / source["max_power"], 0.01)

    def test_contact_material_is_track_link(self):
        """滚阻与摩擦读履带配件的 `track_steel`，不是轮面碰撞箱的 `off_road_tire`。"""
        for data in (self.two, self.mtlb):
            self.assertAlmostEqual(data["vehicle"]["c_rr"], 0.04, places=4)
            # track_steel 的前向摩擦取 friction[1] = 1.0，侧向 friction[0] = 0.9。
            self.assertAlmostEqual(data["vehicle"]["mu"], 1.0 * 0.7, places=4)

    def test_mtlb_mass_and_top_speed(self):
        self.assertAlmostEqual(self.mtlb["vehicle"]["mass"], 11920.0, places=1)
        top = self.mtlb["top_speed"]["top"]
        self.assertAlmostEqual(top["red_kmh"], 61.5, delta=0.2)
        self.assertAlmostEqual(top["kmh"], top["red_kmh"])
        self.assertEqual(top["bound"], "红线")
        # 6 档能到红线：牵引力在低转速拉不动，零点有两个，必须取高的那个
        self.assertEqual(top["gear"], 6)
        self.assertAlmostEqual(top["rpm"], 2100.0, delta=1.0)

    def test_pkt_keeps_chassis_calibration(self):
        """机枪塔增加质量和迎风面积，传动比保持相同。"""
        self.assertAlmostEqual(self.pkt["vehicle"]["mass"] - self.mtlb["vehicle"]["mass"], 102.0,
                               places=1)
        self.assertEqual([g["ratio"] for g in self.pkt["gearbox"]["gears"]],
                         [g["ratio"] for g in self.mtlb["gearbox"]["gears"]])
        # 额外载荷使一档可用附着力跨过动力源上限。相同扭矩在更高档位均受动力源限制。
        self.assertEqual([g["tau_w"] for g in self.pkt["gearbox"]["gears"]],
                         [g["tau_w"] for g in self.mtlb["gearbox"]["gears"]])
        self.assertEqual([g["bound"] for g in self.pkt["gearbox"]["gears"]], ["动力源"] * 6)
        self.assertEqual([g["bound"] for g in self.mtlb["gearbox"]["gears"]], ["附着"] + ["动力源"] * 5)
        self.assertGreater(self.pkt["vehicle"]["cd_area"], self.mtlb["vehicle"]["cd_area"])
        bare = self.mtlb["top_speed"]["top"]
        armed = self.pkt["top_speed"]["top"]
        self.assertEqual(armed["bound"], "红线")
        self.assertEqual(armed["kmh"], bare["kmh"])
        for term in ("rolling", "aero"):
            self.assertGreater(armed["forces"][term], bare["forces"][term])

    def test_multiple_sources_flag_estimate_in_report(self):
        registry = mmcal.Registry()
        registry.load_root(PACK_ROOT)
        vehicle = mmcal.resolve_vehicle(registry, registry.packs["machine_max:civilian"], "ae86")
        part, _, ref = next(vehicle.subsystem_refs(":engine"))
        part.subsystems["second_engine"] = dict(ref)
        with self.assertRaisesRegex(SystemExit, "重复占用"):
            mmcal.drive_system(vehicle, registry)
        part.subsystems["merge"] = {"type": "machine_max:transmission", "power_outputs": {ref["power_output"]: 1}}
        part.subsystems["second_engine"]["power_output"] = ref["power_output"] = "merge"
        drive = mmcal.drive_system(vehicle, registry)
        self.assertTrue(any("2 个动力源" in note and "验收" in note for note in drive["notes"]))

    def test_straight_cross_drive_follows_pins(self):
        systems = {
            "engine": dict(type="machine_max:engine", definition="engine", power_output="split"),
            "split": dict(type="machine_max:transmission", definition="split", power_outputs={"aux": 4, "main": 2}),
            "aux": dict(type="machine_max:gearbox", definition="aux", power_output="mix#steering"),
            "main": dict(type="machine_max:gearbox", definition="main", power_output="mix#drive"),
            "mix": dict(type="machine_max:cross_drive", definition="mix", left_output="left", right_output="right"),
            "control": dict(type="machine_max:track_controller", control_outputs={
                "car_control": ["engine", "main", "left", "right"], "cross_control": ["mix"]})
        }
        parts = [SimpleNamespace(part_id="hull", subsystems=systems, hitboxes={})]
        for side in ("left", "right"):
            systems[side] = dict(type="machine_max:track_driver", definition="track", connector="hull_" + side)
            parts.append(SimpleNamespace(name=side, subsystems={}, hitboxes={"wheel": {"type": "wheel"}},
                                         geo={"wheel": [{"size": [4, 16, 16]}]}))
        vehicle = mmcal.Vehicle("fixture", Path("fixture.json"), parts)
        definitions = {"engine": dict(idle_rpm=600, torque_curve={"600": 100, "3000": 100}),
                       "split": dict(mode="rigid"), "main": dict(final_ratio=5, ratios=[0, 2]),
                       "mix": dict(steering_hold_torque=100, drive_ratio=3), "track": {}}
        registry = SimpleNamespace(need=lambda kind, key, part: SimpleNamespace(
            data=definitions[key], pack=SimpleNamespace(namespace="fixture"), path=Path(key)))
        drive = gears.collect_drive(vehicle, registry)
        self.assertEqual(drive["gearbox"].source, "main")
        self.assertEqual(drive["gearbox"].final_ratio, 5)
        self.assertEqual(drive["trans_ratio"], 6)
        self.assertEqual(drive["transmission"].ratios, {"left": 6, "right": 6})
        for data, key, value in [(definitions["split"], "mode", "open"), (definitions["mix"], "steering_hold_torque", 0),
                                 (systems["control"]["control_outputs"], "cross_control", [])]:
            with self.subTest(key=key):
                saved, data[key] = data[key], value
                with self.assertRaisesRegex(SystemExit, "双流箱"):
                    mmcal.drive_system(vehicle, registry)
                data[key] = saved

    def test_cross_drive_requires_both_axis_conditions(self):
        registry = mmcal.Registry()
        registry.load_root(PACK_ROOT)
        vehicle = mmcal.resolve_vehicle(registry, registry.packs["machine_max:civilian"], "ae86")
        part, name, ref = next(vehicle.subsystem_refs(":transmission"))
        left, right = ref["power_outputs"]
        part.subsystems[name] = dict(type="machine_max:cross_drive", left_output=left, right_output=right)
        part.subsystems["turn"] = dict(type="machine_max:motor", power_output=name + "#steering")
        with self.assertRaisesRegex(SystemExit, "双流箱.*#drive.*#steering"):
            mmcal.drive_system(vehicle, registry)
        part.subsystems["turn"]["power_output"] = name + "#drive"
        with self.assertRaisesRegex(SystemExit, "重复占用"):
            mmcal.drive_system(vehicle, registry)

    def test_wheel_drive_follows_wiring_and_ignores_brake_rating(self):
        registry = mmcal.Registry()
        registry.load_root(PACK_ROOT)
        vehicle = mmcal.resolve_vehicle(registry, registry.packs["machine_max:civilian"], "ae86")
        def definition(kind, name):
            return registry.need(kind, "machine_max:" + name, "test")
        source = mmcal.Engine.from_entry(definition("subsystems", "ae86_engine"))
        box = mmcal.Gearbox.from_entry(definition("subsystems", "ae86_gearbox"))
        material = mmcal.Material.from_entry(definition("materials", "off_road_tire"))
        drive = mmcal.drive_system(vehicle, registry)
        outputs = next(vehicle.subsystem_refs(":transmission"))[2]["power_outputs"]
        self.assertEqual({e.name for e in drive["ends"]}, set(outputs))
        self.assertEqual(len(drive["ends"]), 2)
        for end in drive["ends"]:
            end.max_brake_torque = 1.0
        sol = mmcal.solve(vehicle, source, box, drive, material)
        ratio = sol.gears[sol.top["gear"] - 1]["ratio"]
        self.assertAlmostEqual(sol.top["forces"]["traction"],
                               source.net_torque(sol.top["rpm"]) * ratio / sol.r)
        outputs.pop(next(iter(outputs)))
        partial = mmcal.drive_system(vehicle, registry)
        self.assertEqual([e.name for e in partial["ends"]], list(outputs))
        self.assertEqual(partial["total"], drive["total"])
        outputs.clear()
        with self.assertRaisesRegex(SystemExit, "接入动力链"):
            mmcal.drive_system(vehicle, registry)

    def test_track_speed_uses_sprocket_and_source_rpm(self):
        registry = mmcal.Registry()
        registry.load_root(PACK_ROOT)
        vehicle = mmcal.resolve_vehicle(registry, registry.packs["machine_max:mtlb"], "mtlb")
        source = mmcal.Engine.from_entry(
            registry.need("subsystems", "mtlb:mtlb_engine", "test"))
        gearbox = mmcal.Gearbox.from_entry(
            registry.need("subsystems", "mtlb:mtlb_gearbox", "test"))
        material = mmcal.Material.from_entry(
            registry.need("materials", "machine_max:off_road_tire", "test"))
        drive = mmcal.drive_system(vehicle, registry)
        sol = mmcal.solve(vehicle, source, gearbox, drive, material)
        ratio = sol.gears[sol.top["gear"] - 1]["ratio"]
        self.assertAlmostEqual(sol.top["kmh"], sol.top["rpm"] * math.pi / 30 * sol.r * mmcal.KMH / ratio)
        self.assertLessEqual(sol.top["rpm"], source.red_line_rpm + 1e-6)

    def test_gears_accepts_track_vehicle(self):
        data = run_json(gears, ["--pack", "Machine-Max_MTLB", "--template", "mtlb",
                                "--pack-root", str(PACK_ROOT), "--json"])
        self.assertEqual(data["drive_kind"], "track")
        self.assertEqual(len(data["gears"]), 6)
        self.assertAlmostEqual(data["gears"][-1]["ratio"], 4.26, places=2)
        self.assertAlmostEqual(data["gears"][-1]["red_kmh"], 61.5, delta=0.2)


class SdkfzTest(unittest.TestCase):
    """重装八轮装甲车：11.7 t / 210 hp / 80 km/h，自定义公路胎。"""

    @classmethod
    def setUpClass(cls):
        need_packs(cls)
        cls.data = run_json(calibrate, ["--pack", "Machine-Max_Sdkfz234",
                                        "--pack-root", str(PACK_ROOT), "--json"])

    def test_mass(self):
        self.assertAlmostEqual(self.data["vehicle"]["mass"], 11700.0, places=1)
        self.assertAlmostEqual(self.data["vehicle"]["power_to_weight_kw_per_t"], 13.3, delta=0.1)
        self.assertEqual(self.data["vehicle"]["wheels"], 8)

    def test_tire_material(self):
        self.assertAlmostEqual(self.data["vehicle"]["c_rr"], 0.02, places=4)
        self.assertAlmostEqual(self.data["vehicle"]["mu"], 1.45 * 0.7, places=4)

    def test_top_speed_is_red_line_bound(self):
        top = self.data["top_speed"]["top"]
        vehicle = self.data["vehicle"]
        ratio = self.data["gearbox"]["gears"][-1]["ratio"]
        expected = self.data["power_source"]["red_line_rpm"] * math.pi / 30 * vehicle["radius"] / ratio
        self.assertAlmostEqual(top["red_kmh"], expected * mmcal.KMH)
        self.assertAlmostEqual(top["kmh"], expected * mmcal.KMH)
        self.assertEqual(top["bound"], "红线")
        self.assertEqual(top["gear"], 7)

    def test_ratio_chain(self):
        self.assertAlmostEqual(self.data["gearbox"]["gears"][-1]["ratio"], 7.95, places=2)
        self.assertEqual(len(self.data["gearbox"]["gears"]), 7)


class RequirementTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        need_packs(cls)
        cls.code, cls.text = run_cli(
            calibrate, ["--pack", "Machine-Max_K17", "--pack-root", str(PACK_ROOT),
                        "--top-speed", "60", "--power", "500 PS",
                        "--accel", "50:3.0", "--grade", "33", "--gears", "7"])
        cls.strict_code, _ = run_cli(
            calibrate, ["--pack", "Machine-Max_K17", "--pack-root", str(PACK_ROOT),
                        "--accel", "50:3.0", "--strict"])

    def test_rows_present(self):
        for name in ("极速处功率", "0→50 km/h 3s 所需功率", "33° 爬坡牵引力", "档数"):
            self.assertIn(name, self.text)

    def test_infeasible_accel(self):
        rows = [line for line in self.text.splitlines() if line.startswith("| 0→50 km/h 3s")]
        self.assertEqual(len(rows), 1)
        self.assertIn("不通过", rows[0])

    def test_feasible_power(self):
        rows = [line for line in self.text.splitlines() if line.startswith("| 极速处功率")]
        self.assertIn("通过", rows[0])

    def test_strict_exit(self):
        self.assertEqual(self.strict_code, 1)
        self.assertEqual(self.code, 0)

    def test_partial_drive_grip_uses_driven_wheel_load(self):
        data = run_json(calibrate, ["--pack", "Machine-Max_Civilian",
                                    "--template", "mini_ev", "--pack-root", str(PACK_ROOT),
                                    "--grade", "35", "--json"])
        grip = next(row for row in data["residuals"] if row["name"] == "35° 坡面附着")
        self.assertAlmostEqual(grip["avail"],
                               data["vehicle"]["mu"] * data["vehicle"]["operating_mass"]
                               * mmcal.G * math.cos(math.radians(35)) * 2 / 4)
        self.assertFalse(grip["ok"])


class SuspensionTest(unittest.TestCase):
    """悬挂：钳位下限、静挠度与行程占用。"""

    @classmethod
    def setUpClass(cls):
        need_packs(cls)
        cls.two = run_json(suspension, ["--pack", "Machine-Max_2S38",
                                        "--pack-root", str(PACK_ROOT), "--json"])
        cls.mtlb = run_json(suspension, ["--pack", "Machine-Max_MTLB", "--template", "mtlb",
                                         "--pack-root", str(PACK_ROOT), "--json"])

    def test_2s38_has_own_suspension(self):
        """2S38 负重轮走自己的连接点：120 kN/m、7.2 kN·s/m，钳位下限 41 kg。"""
        rows = [r for r in self.two["rows"]
                if r["connector"] == "2s38:2s38_track_road_wheel_left"]
        self.assertEqual(len(rows), 6)
        for row in rows:
            self.assertAlmostEqual(row["stiffness"], 120000.0, places=1)
            self.assertAlmostEqual(row["damping"], 7200.0, places=1)
            self.assertAlmostEqual(row["floor"], 41.0, delta=1.0)
            self.assertGreater(row["margin"], 1.2)
            self.assertEqual(row["flags"], [])
            self.assertAlmostEqual(row["static"], 0.041, delta=0.002)
            self.assertAlmostEqual(row["zeta"], 0.25, delta=0.01)

    def test_2s38_carries_on_twelve_members(self):
        """诱导轮写 `equilibrium: 0`，不算承重成员；12 个负重轮均分簧上质量。"""
        self.assertEqual(self.two["members"], 12)
        self.assertAlmostEqual(self.two["sprung_per_member"], 1723.3, delta=1.0)
        self.assertEqual(self.two["flags"], [])

    def test_mtlb_keeps_generic_mount_and_clears_clamp(self):
        row = next(r for r in self.mtlb["rows"]
                   if r["connector"] == "machine_max:track_road_wheel_left")
        self.assertAlmostEqual(row["floor"], 22.3, delta=0.5)
        self.assertGreater(row["margin"], 1.7)
        self.assertAlmostEqual(row["sag"], 0.183, delta=0.002)

    def test_oversized_camber_spring_is_clamped(self):
        """在内存中给 AE86 左前轮添加过硬的外倾弹簧，独立检验转动惯量钳位。"""
        registry = mmcal.Registry()
        registry.load_root(PACK_ROOT)
        vehicle = mmcal.resolve_vehicle(registry, registry.packs["machine_max:civilian"], "ae86")
        mount = registry.need("connectors", "machine_max:ae86_left_front_wheel", "test")
        mount.data["joint_attrs"]["zr"] = {"stiffness": 4000, "damping": 15}
        result = suspension.suspensions(registry, vehicle)
        zr = [r.as_dict() for r in result["rows"] if r.axis == "zr"]
        self.assertTrue(zr)
        for row in zr:
            self.assertIn("刚度被钳", row["flags"])
            self.assertIn("阻尼被钳", row["flags"])
            self.assertLess(row["margin"], 0.25)

    def test_strict_exit_code(self):
        # 降低物理频率触发钳位，不要求正常装车的悬挂超限。
        code, _ = run_cli(suspension, ["--pack", "Machine-Max_Civilian", "--template", "ae86",
                                       "--tps", "20", "--pack-root", str(PACK_ROOT), "--strict"])
        self.assertEqual(code, 1)
        code, _ = run_cli(suspension, ["--pack", "Machine-Max_2S38",
                                       "--pack-root", str(PACK_ROOT), "--strict"])
        self.assertEqual(code, 0)

    def test_clamp_limits_match_adjust_joint(self):
        """装配时的阻尼上限为 0.95·(4−s)/2·m·tps，s = k/(tps²·m)。"""
        mass, tps, stiffness = 50.0, 100.0, 120000.0
        _, c_max = mmcal.clamp_limits(stiffness, mass, tps)
        s = stiffness / (tps * tps * mass)
        self.assertAlmostEqual(c_max, 0.95 * (4 - s) / 2 * mass * tps, places=6)

    def test_required_size_round_trips(self):
        floor = mmcal.required_size(120000.0, 7200.0)
        self.assertAlmostEqual(floor, 41.0, delta=1.0)
        _, at_floor = mmcal.clamp_limits(120000.0, floor)
        self.assertAlmostEqual(at_floor, 7200.0, delta=5.0)


class LaunchInertiaTest(unittest.TestCase):
    """动力源转子折到轮上的等效质量：一挡起步受它限制，档位表看不出来。"""

    @classmethod
    def setUpClass(cls):
        need_packs(cls)
        cls.code, cls.text = run_cli(calibrate, ["--pack", "Machine-Max_2S38",
                                                 "--pack-root", str(PACK_ROOT)])
        cls.two = run_json(calibrate, ["--pack", "Machine-Max_2S38",
                                       "--pack-root", str(PACK_ROOT), "--json"])
        cls.k17 = run_json(calibrate, ["--pack", "Machine-Max_K17",
                                       "--pack-root", str(PACK_ROOT), "--json"])

    def test_equivalent_mass_is_rotor_times_ratio_squared(self):
        launch = self.two["launch"]
        ratio = self.two["gearbox"]["gears"][0]["ratio"]
        radius = self.two["vehicle"]["radius"]
        self.assertAlmostEqual(launch["equivalent_mass"],
                               launch["inertia"] * ratio ** 2 / radius ** 2, delta=1.0)
        self.assertAlmostEqual(launch["multiple"],
                               launch["equivalent_mass"] / self.two["vehicle"]["operating_mass"],
                               places=3)

    def test_2s38_locked_inertia_and_warning(self):
        launch = self.two["launch"]
        self.assertAlmostEqual(launch["inertia"], 1.5)
        self.assertAlmostEqual(launch["multiple"], 0.947, delta=0.01)
        self.assertAlmostEqual(launch["accel"], 1500 / 1.5 * 0.38378 / 44.77, delta=0.02)
        self.assertFalse(any("折算惯量" in note for note in self.two["notes"]))
        self.assertIn("一挡折算惯量", self.text)

        # 用人为超重的飞轮验证超限提示，避免依赖第一方车必须存在标定错误。
        registry = mmcal.Registry()
        registry.load_root(PACK_ROOT)
        vehicle = mmcal.resolve_vehicle(registry, registry.packs["machine_max:2s38"], "2s38")
        source = mmcal.Engine.from_entry(registry.need("subsystems", "2s38:2s38_engine", "test"))
        source.inertia = 10
        drive = mmcal.drive_system(vehicle, registry)
        box = mmcal.Gearbox(1, [44.77], 0, "test")
        sol = mmcal.solve(vehicle, source, box, drive, mmcal.contact_material(vehicle, registry, drive))
        self.assertTrue(any("折算惯量" in note for note in sol.notes))

    def test_motor_launch_uses_stall_torque_and_top_speed_checks_narrow_knots(self):
        registry = mmcal.Registry()
        registry.load_root(PACK_ROOT)
        vehicle = mmcal.resolve_vehicle(registry, registry.packs["machine_max:2s38"], "2s38")
        drive = mmcal.drive_system(vehicle, registry)
        material = mmcal.contact_material(vehicle, registry, drive)
        motor = mmcal.Motor(torque_curve={"0": 0, "1523": 0, "1523.25": 2000, "1523.5": 0, "3000": 0})
        sol = mmcal.solve(vehicle, motor, mmcal.Gearbox(1, [20], 0, "test"), drive, material)
        self.assertEqual(sol.launch["stall_force"], 0)
        self.assertGreater(sol.gears[0]["force"], 0)
        self.assertGreaterEqual(sol.top["rpm"], 1523.25)
        self.assertLess(sol.top["rpm"], 1523.5)
        self.assertTrue(any("零速牵引力" in note for note in sol.notes))

    def test_k17_stays_below_threshold(self):
        self.assertLess(self.k17["launch"]["multiple"], 3)
        self.assertFalse(any("折算惯量" in note for note in self.k17["notes"]))


class PowerSourceCalibrationTest(unittest.TestCase):
    """第一方源轴标定必须留有净扭矩和怠速恢复能力。"""

    def test_all_sources(self):
        need_packs(self)
        registry = mmcal.Registry()
        registry.load_root(PACK_ROOT)
        for cid, entry in registry.entries["subsystems"].items():
            model = {"machine_max:engine": mmcal.Engine, "machine_max:motor": mmcal.Motor}.get(
                entry.data.get("type"))
            if model is None:
                continue
            with self.subTest(source=cid):
                source = model.from_entry(entry)
                self.assertGreater(source.inertia, 0)
                self.assertTrue(math.isfinite(source.inertia))
                self.assertTrue(all(x >= 0 and math.isfinite(x) for x in source.damping))
                self.assertGreater(source.damping_torque(source.red_line_rpm), 0)
                self.assertGreater(source.net_torque(source.red_line_rpm), 0)
                if model is mmcal.Engine:
                    self.assertGreater(source.net_torque(source.idle_rpm), 0)
                self.assertGreaterEqual(source.peak_net_power()[0] / source.peak_power()[0], 0.85)


class CliTest(unittest.TestCase):
    def test_list(self):
        code, text = run_cli(calibrate, ["--pack-root", str(PACK_ROOT), "--list"])
        self.assertEqual(code, 0)
        self.assertIn("machine_max:k17", text)

    def test_unknown_pack(self):
        with self.assertRaises(SystemExit):
            run_cli(calibrate, ["--pack", "no-such-pack", "--pack-root", str(PACK_ROOT)])

    def test_every_entry_point_lists(self):
        for module in (calibrate, curve, drag, gears, suspension):
            code, text = run_cli(module, ["--pack-root", str(PACK_ROOT), "--list"])
            self.assertEqual(code, 0)
            self.assertIn("模板：", text)


if __name__ == "__main__":
    unittest.main(verbosity=2)
