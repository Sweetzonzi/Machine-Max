#!/usr/bin/env python3
"""单个动力源的曲线形状评估。

显示峰值、功率带、红线输出及反拖。可按内燃机或电机规格导出扭矩点表。

用法示例：

    python curve.py --pack Machine-Max_K17                     # 整车的动力源
    python curve.py --pack Machine-Max_Civilian --subsystem machine_max:mini_ev_motor
    python curve.py --pack Machine-Max_K17 --csv > k17_curve.csv   # 逐 rpm 全表
    python curve.py --pack Machine-Max_Civilian --template ae86 --plot ae86.html
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

from mmcal.cli import add_common, flush_warnings, load_pack, pick_template
from mmcal.pack import Registry
from mmcal.source import SOURCES, Engine, RAD
from mmcal.vehicle import resolve_vehicle

POWER_BAND = 0.9      # 「功率带」= 功率不低于峰值的这个比例


def build_source(args, registry: Registry, pack):
    """按 `--subsystem` 取单个定义，否则取整车模板的动力源。"""
    if args.subsystem:
        entry = registry.need("subsystems", args.subsystem, "--subsystem")
        kind = str(entry.data.get("type", "")).split(":")[-1]
        if kind not in SOURCES:
            raise SystemExit(f"{entry.path}: 类型 {kind or '未知'} 不是动力源（可选 engine / motor）")
        return SOURCES[kind].from_entry(entry), entry.path.stem
    vehicle = resolve_vehicle(registry, pack, pick_template(args, pack))
    source_kind, ref, hybrid = vehicle.power_source_ref()
    if ref is None:
        raise SystemExit("整车没有 machine_max:engine 或 machine_max:motor 子系统")
    if hybrid:
        registry.warnings.append("整车同时有内燃机与电机（混动），只评估内燃机")
    sub_part, _, ref = ref
    entry = registry.need("subsystems", ref["definition"], sub_part.part_id)
    return SOURCES[source_kind].from_entry(entry), vehicle.name


def power_band(source) -> tuple:
    """功率不低于峰值 `POWER_BAND` 的转速区间，返回 (低, 高, 峰值, 峰值转速)。"""
    peak, peak_rpm = source.peak_power()
    if peak <= 0:
        return 0.0, 0.0, 0.0, 0.0
    # 控制点和首段可能出现的功率顶点把曲线分成单调段。只取包含首个峰值的连续带。
    speeds = sorted(set(source.speeds) | {0.0, peak_rpm, source.red_line_rpm})
    threshold = POWER_BAND * peak

    def edge(neighbors):
        inside = peak_rpm
        for outside in neighbors:
            if source.curve_power(outside) >= threshold:
                inside = outside
                continue
            for _ in range(52):
                mid = (inside + outside) / 2
                if source.curve_power(mid) >= threshold:
                    inside = mid
                else:
                    outside = mid
            break
        return inside

    i = speeds.index(peak_rpm)
    return edge(reversed(speeds[:i])), edge(speeds[i+1:]), peak, peak_rpm


def torque_peak(source) -> tuple:
    """内燃机取首个峰值转速，电机取首个峰值区间终点。"""
    return source.max_torque, source.max_torque_rpm if isinstance(source, Engine) else source.torque_end


def sample_rpms(source, points: int) -> list:
    """沿转速轴等距取点，电机包含起步扭矩，两者均包含红线。"""
    top = source.red_line_rpm
    points = max(points, 2)
    start = 1 if isinstance(source, Engine) else 0
    return sorted({top * i / (points - 1) for i in range(start, points - 1)} | {top})


def sample(source, rpm: float) -> tuple:
    """同一转速的内阻前扭矩、阻力矩幅值、净矩及相应功率，供表格和 CSV 共用。"""
    drag = source.damping_torque(rpm)
    gross = source.torque(rpm) + (drag if isinstance(source, Engine) else 0)
    return rpm, gross, drag, source.net_torque(rpm), gross * rpm * RAD, source.net_power(rpm)


def rows_csv(source, step: float) -> list:
    rows = []
    rpm = step if isinstance(source, Engine) else 0.0
    while rpm <= source.red_line_rpm:
        rows.append(sample(source, rpm))
        rpm = round(rpm + step, 6)
    return rows


def report_text(name, source, points):
    peak, peak_rpm = source.peak_power()
    net_peak, net_rpm = source.peak_net_power()
    tau_peak, tau_rpm = torque_peak(source)
    lo, hi, _, _ = power_band(source)
    util = source.power_utilization()
    red_tau = source.torque(source.red_line_rpm)
    reserve = tau_peak / red_tau if red_tau > 0 else None
    red_fraction = red_tau / tau_peak if tau_peak > 0 else 0.0
    deviation = abs(peak - source.max_power) / source.max_power if source.max_power else 0.0

    lines = []
    push = lines.append
    push(f"# {name} 动力源曲线")
    push("")
    push("## 参数")
    push("| 项 | 值 |")
    push("|---|---|")
    for label, value in source.rows():
        push(f"| {label} | {value} |")
    push(f"| 定义 | `{source.source}` |")
    push("")
    push("## 形状")
    push("| 指标 | 值 |")
    push("|---|---|")
    push(f"| 扭矩峰值 | {tau_peak:.0f} N·m @ {tau_rpm:.0f} rpm |")
    if not isinstance(source, Engine):
        push(f"| 电磁功率峰值 | {peak / 1000:.1f} kW @ {peak_rpm:.0f} rpm |")
    push(f"| 轴端净功率峰值 | {net_peak / 1000:.1f} kW @ {net_rpm:.0f} rpm |")
    push(f"| 净峰值处净功率 / 内阻前功率 | {util:.3f} |")
    push(f"| {POWER_BAND:.0%} 功率带 | {lo:.0f} → {hi:.0f} rpm"
         f"（{hi - lo:.0f} rpm，占红线 {(hi - lo) / source.red_line_rpm:.0%}） |")
    push(f"| 红线处扭矩 | {red_tau:.0f} N·m（峰值的 {red_fraction:.0%}） |")
    push(f"| 扭矩储备系数 | {reserve:.2f} |" if reserve is not None else "| 扭矩储备系数 | 未定义 |")
    push(f"| 内阻 @ 红线 | {source.damping_torque(source.red_line_rpm):.0f} N·m |")
    push("")
    push("## 采样")
    push("| rpm | 内阻前 τ (N·m) | 内阻 (N·m) | 净 τ (N·m) | 内阻前 P (kW) | 净 P (kW) |")
    push("|---|---|---|---|---|---|")
    for rpm in sample_rpms(source, points):
        _, gross, drag, net, power, net_power = sample(source, rpm)
        push(f"| {rpm:.0f} | {gross:.1f} | {drag:.1f} | {net:.1f} | "
             f"{power / 1000:.1f} | {net_power / 1000:.1f} |")
    push("")
    push("## 诊断")
    push("")
    if not source.spec:
        push("- 扭矩和功率峰值由点表推得。")
    elif deviation > 0.01:
        push(f"- `max_power` 字段 {source.max_power / 1000:.1f} kW 与曲线峰值 "
             f"{peak / 1000:.1f} kW 偏差 {deviation:.1%}，超出 1% 的容差。")
    else:
        push(f"- `max_power` 与曲线峰值偏差 {deviation:.2%}，在 1% 容差内。")
    push(f"- 功率不低于峰值 {POWER_BAND:.0%} 的区间是 {lo:.0f}~{hi:.0f} rpm，宽 "
         f"{hi - lo:.0f} rpm。换挡后的转速要落在这段之内，否则换完档就掉出功率带。")
    if reserve is None:
        push("- 红线处没有正扭矩，无法计算扭矩储备系数。")
    elif reserve >= 1.05:
        push(f"- 扭矩储备 {reserve:.2f}：红线扭矩是峰值的 {red_fraction:.0%}，高转仍有余量。")
    else:
        push(f"- 扭矩储备 {reserve:.2f}：扭矩曲线接近平直，牵引力随转速变化很小。")
    intervals = dict(torque_peak_start_rpm=source.max_torque_rpm, torque_peak_end_rpm=source.torque_end,
                     power_peak_end_rpm=source.power_end, mode="spec" if source.spec else "torque_curve")
    return "\n".join(lines), dict(
        **intervals,
        source=source.source, kind=source.kind,
        max_power=source.max_power, curve_peak=peak, curve_peak_rpm=peak_rpm,
        net_peak=net_peak, net_peak_rpm=net_rpm, power_util=util,
        torque_peak=tau_peak, torque_peak_rpm=tau_rpm,
        red_line_torque=red_tau, reserve=reserve,
        power_band=dict(low=lo, high=hi, ratio=POWER_BAND),
        cap_onset_rpm=None,
        damping_at_red_line=source.damping_torque(source.red_line_rpm),
        max_power_deviation=deviation,
    )


def main(argv=None):
    parser = argparse.ArgumentParser(description="动力源扭矩/功率曲线评估")
    add_common(parser)
    parser.add_argument("--template", help="模板名；包内有多个模板时必填")
    parser.add_argument("--subsystem", help="直接指定动力源定义 id，如 k17:k17_engine")
    parser.add_argument("--points", type=int, default=11, help="采样点数，默认 11")
    parser.add_argument("--csv", action="store_true", help="逐 rpm 输出 CSV（可直接画图）")
    parser.add_argument("--step", type=float, default=50.0, help="CSV 的转速步长 rpm，默认 50")
    parser.add_argument("--json", action="store_true", help="输出 JSON 而不是 Markdown")
    parser.add_argument("--plot", type=Path, help="写出静态 .svg 或可拖动动力参数的离线 .html 曲线图")
    parser.add_argument("--export-curve", type=Path, help="将动力源转为含红线和扭矩点表的 JSON 片段")
    parser.add_argument("--target", type=float, nargs=4, metavar=("NM", "RPM_T", "KW", "RPM_P"),
                        help="在图上叠加内燃机净输出试算，依次给峰值扭矩、对应转速、峰值功率和对应转速")
    args = parser.parse_args(argv)
    if args.target and not args.plot:
        parser.error("--target 需要 --plot")

    script_dir = Path(__file__).resolve().parent
    _, registry, pack = load_pack(args, script_dir)
    if pack is None:
        return 0
    source, name = build_source(args, registry, pack)

    if args.export_curve:
        try:
            args.export_curve.parent.mkdir(parents=True, exist_ok=True)
            with args.export_curve.open("x", encoding="utf-8") as dest:
                print(json.dumps(source.fields(points=True), allow_nan=False, indent=2), file=dest)
        except OSError as exc:
            parser.error(str(exc))
    if args.plot:
        from mmcal.curve_plot import write_plot
        try:
            write_plot(args.plot, source, name, args.target)
        except (ValueError, OSError) as exc:
            parser.error(str(exc))

    if args.csv:
        print("rpm,torque_nm,damping_nm,net_torque_nm,power_w,net_power_w")
        for row in rows_csv(source, max(args.step, 0.5)):
            print(f"{row[0]:.1f},{row[1]:.4f},{row[2]:.4f},{row[3]:.4f},{row[4]:.1f},{row[5]:.1f}")
        flush_warnings(registry)
        return 0

    text, data = report_text(name, source, args.points)
    print(json.dumps(data, ensure_ascii=False, indent=2) if args.json else text)
    flush_warnings(registry)
    return 0


if __name__ == "__main__":
    sys.exit(main())
