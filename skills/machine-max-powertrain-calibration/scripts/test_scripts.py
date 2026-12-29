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
import unittest
from types import SimpleNamespace
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import calibrate  # noqa: E402
import curve  # noqa: E402
import drag  # noqa: E402
import gears  # noqa: E402
import mmcal  # noqa: E402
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
        # max_power 是硬上限，必须与曲线峰值一致（≤1%）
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
        self.assertAlmostEqual(top["red_kmh"], 100.1, delta=0.2)
        self.assertAlmostEqual(top["kmh"], 72.19, delta=0.2)
        self.assertEqual(top["bound"], "功率")
        self.assertEqual(top["gear"], 7)

    def test_aero_defaults_to_unit_coefficient(self):
        part = SimpleNamespace(hydro=None, projected_area=(2, 3, 4), hitboxes={},
                               part_id="blank", name="root", mass=1)
        result = mmcal.drag_area(SimpleNamespace(sub_parts=[part]))
        self.assertEqual(result["default"], 1)
        self.assertEqual(result["total"], 4)

    def test_ground_pack_uses_tuned_coefficient(self):
        vehicle = self.data["vehicle"]
        self.assertEqual(vehicle["aero_source"], "pack")
        self.assertAlmostEqual(vehicle["cd_area"], vehicle["area_sum"]["z"] / 3, places=5)
        self.assertEqual(vehicle["engagement_compression"], 3)
        top = self.data["top_speed"]["top"]
        expected = .5 * 1.29 * vehicle["cd_area"] * (3 * top["kmh"] / 3.6) ** 2
        self.assertAlmostEqual(top["forces"]["aero"], expected, places=5)

    def test_empty_vehicle_uses_empty_mass_in_physics(self):
        empty = run_json(calibrate, ["--pack", "Machine-Max_K17",
                                     "--pack-root", str(PACK_ROOT),
                                     "--occupant-mass", "0", "--json"])
        self.assertEqual(empty["vehicle"]["operating_mass"], empty["vehicle"]["mass"])
        self.assertGreater(empty["gearbox"]["gears"][0]["accel"],
                           self.data["gearbox"]["gears"][0]["accel"])
        # 质量只通过滚阻与加速影响极速，减重后极速略升
        self.assertGreater(empty["top_speed"]["top"]["kmh"],
                           self.data["top_speed"]["top"]["kmh"])
        self.assertIn("## 摘要", self.text)

    def test_wheel_torque_limit_caps_gear_force(self):
        registry = mmcal.Registry()
        registry.load_root(PACK_ROOT)
        vehicle = mmcal.resolve_vehicle(registry, registry.packs["machine_max:k17"], "k17")
        source = mmcal.Engine.from_entry(registry.need("subsystems", "k17:k17_engine", "test"))
        gearbox = mmcal.Gearbox.from_entry(
            registry.need("subsystems", "k17:k17_gearbox", "test"))
        material = mmcal.Material.from_entry(
            registry.need("materials", "machine_max:off_road_tire", "test"))
        drive = mmcal.drive_system(vehicle, registry)
        drive["ends"] = [mmcal.DriveEnd(str(i), 100.0, 0.0, 0.0, "test") for i in range(8)]
        sol = mmcal.solve(vehicle, source, gearbox, drive, material)
        self.assertEqual(sol.gears[0]["bound"], "轮端夹紧")
        self.assertAlmostEqual(sol.gears[0]["force"], 800.0 / sol.r)
        self.assertAlmostEqual(sol.gears[0]["accel"], sol.gears[0]["force"] / sol.mass)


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
        self.assertAlmostEqual(top["kmh"], 57.23, delta=0.5)
        self.assertAlmostEqual(top["red_kmh"], 162.7, delta=0.5)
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


class CurveTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        need_packs(cls)
        cls.k17 = run_json(curve, ["--pack", "Machine-Max_K17",
                                   "--pack-root", str(PACK_ROOT), "--json"])
        cls.ev = run_json(curve, ["--pack", "Machine-Max_Civilian",
                                  "--subsystem", "machine_max:mini_ev_motor",
                                  "--pack-root", str(PACK_ROOT), "--json"])

    def test_engine_shape(self):
        self.assertAlmostEqual(self.k17["curve_peak"], 551520.9, delta=200.0)
        self.assertAlmostEqual(self.k17["torque_peak"], 2560.0, places=3)
        self.assertAlmostEqual(self.k17["torque_peak_rpm"], 2000.0, places=0)
        self.assertIsNone(self.k17["cap_onset_rpm"])

    def test_max_power_deviation(self):
        # max_power 与曲线峰值必须对上，硬上限才真正生效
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

    def test_csv_has_one_row_per_step(self):
        code, text = run_cli(curve, ["--pack", "Machine-Max_K17", "--csv", "--step", "500",
                                     "--pack-root", str(PACK_ROOT)])
        self.assertEqual(code, 0)
        lines = text.strip().splitlines()
        self.assertEqual(len(lines), 7)          # 表头 + 500…3000
        self.assertTrue(lines[1].startswith("500.0,"))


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

    def test_compression_only_scales_dynamic_pressure(self):
        for k in (1, 2.5, 3, 8):
            row = run_json(drag, ["--pack", "Machine-Max_K17", "--speeds", "40",
                                  "--engagement-compression", str(k), "--json",
                                  "--pack-root", str(PACK_ROOT)])
            self.assertEqual(row["engagement_compression"], k)
            self.assertEqual(row["cd_area"], self.data["cd_area"])
            self.assertEqual(row["rolling_force"], self.data["rolling_force"])
            self.assertAlmostEqual(row["speeds"][0]["aero"],
                                   self.data["speeds"][0]["aero"] * (k / 3) ** 2)

    def test_reject_invalid_compression(self):
        for entry in (drag, calibrate):
            for value in ("nan", "inf", "0.5", "8.1"):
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
        self.assertAlmostEqual(self.two["wheel"]["max_drive_torque"], 28000.0, places=1)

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
        self.assertAlmostEqual(top["kmh"], 55.30, delta=0.1)
        self.assertEqual(top["bound"], "功率")
        self.assertEqual(top["gear"], 6)
        top = run_json(calibrate, ["--pack", "Machine-Max_MTLB", "--template", "mtlb",
                                   "--pack-root", str(PACK_ROOT), "--json",
                                   "--engagement-compression", "1"])["top_speed"]["top"]
        self.assertAlmostEqual(top["kmh"], 61.5, delta=0.2)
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
        self.assertAlmostEqual(self.pkt["top_speed"]["top"]["kmh"], 54.82, delta=0.1)
        self.assertLess(self.pkt["top_speed"]["top"]["kmh"], self.mtlb["top_speed"]["top"]["kmh"])

    def test_multiple_sources_flag_estimate_in_report(self):
        registry = mmcal.Registry()
        registry.load_root(PACK_ROOT)
        vehicle = mmcal.resolve_vehicle(registry, registry.packs["machine_max:civilian"], "ae86")
        part, _, ref = next(vehicle.subsystem_refs(":engine"))
        part.subsystems["second_engine"] = dict(ref)
        drive = mmcal.drive_system(vehicle, registry)
        self.assertTrue(any("2 个动力源" in note and "验收" in note for note in drive["notes"]))

    def test_wheel_rpm_and_shared_limit(self):
        registry = mmcal.Registry()
        registry.load_root(PACK_ROOT)
        vehicle = mmcal.resolve_vehicle(registry, registry.packs["machine_max:civilian"], "ae86")
        def definition(kind, name):
            return registry.need(kind, "machine_max:" + name, "test")
        source = mmcal.Engine.from_entry(definition("subsystems", "ae86_engine"))
        box = mmcal.Gearbox.from_entry(definition("subsystems", "ae86_gearbox"))
        material = mmcal.Material.from_entry(definition("materials", "off_road_tire"))
        drive = mmcal.drive_system(vehicle, registry)
        driven = [e for e in drive["ends"] if e.max_drive_torque > 0]
        self.assertEqual(len(driven), 2)
        self.assertAlmostEqual(driven[0].max_speed, 30000 * math.pi / 30)
        entry = SimpleNamespace(data={"roll": {"max_rpm": 600}},
                                pack=SimpleNamespace(namespace="test"), path=Path("slow.json"))
        self.assertAlmostEqual(mmcal.DriveEnd.from_wheel_entry(entry, "wheel").max_speed, 20 * math.pi)
        driven[0].max_speed = 20
        driven[0].max_drive_torque = 500
        sol = mmcal.solve(vehicle, source, box, drive, material)
        self.assertEqual(sol.top["bound"], "车轮转速")
        self.assertAlmostEqual(sol.top["kmh"], 20 * sol.r * mmcal.KMH)
        self.assertAlmostEqual(sol.top["forces"]["traction"], 1000 / sol.r)

    def test_track_speed_cap_binds_before_red_line(self):
        """履带主动轮的角速度上限是一条独立的极速上限。"""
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
        for end in drive["ends"]:
            end.max_speed = 20.0
        sol = mmcal.solve(vehicle, source, gearbox, drive, material)
        self.assertEqual(sol.top["bound"], "履带转速")
        self.assertAlmostEqual(sol.top["kmh"], 20.0 * sol.r * mmcal.KMH, delta=0.05)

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

    def test_top_speed_is_red_line_bound_at_reference_scale(self):
        top = self.data["top_speed"]["top"]
        self.assertAlmostEqual(top["kmh"], 66.82, delta=0.2)
        self.assertEqual(top["bound"], "功率")
        self.assertEqual(top["gear"], 7)
        top = run_json(calibrate, ["--pack", "Machine-Max_Sdkfz234",
                                   "--pack-root", str(PACK_ROOT), "--json",
                                   "--engagement-compression", "1"])["top_speed"]["top"]
        self.assertAlmostEqual(top["red_kmh"], 80.0, delta=0.2)
        self.assertAlmostEqual(top["kmh"], 80.0, delta=0.2)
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
