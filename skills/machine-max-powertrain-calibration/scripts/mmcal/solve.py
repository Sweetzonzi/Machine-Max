"""求解：由整车事实与传动参数算出档位表、极速与绑定约束。

按内容包参数和世界空速计算静态包线，未计入动态项。
"""

from __future__ import annotations

import math
from dataclasses import dataclass, field

from .constants import BLOCK_FRICTION, BLOCK_ROLLING, G, KMH
from .aero import DEFAULT_QUADRATIC, aero, drag_area
from .driveline import Material, Transmission
from .geometry import hitbox_boxes, silhouette_area, sub_part_area
from .source import Motor, PowerCurve
from .vehicle import Vehicle


@dataclass
class Solution:
    curb_mass: float
    occupant_mass: float
    mass: float
    r: float
    drive_kind: str
    n_driven: int
    n_total: int
    max_drive_torque: float
    area: tuple
    area_sum: tuple
    cd_area: float
    aero_source: str
    c_rr: float
    mu: float
    gears: list
    top: dict
    top_upper: dict
    launch: dict | None
    peak_power: tuple
    power_util: float
    rated_power: float
    transmission: object
    transmission_ratio: float
    notes: list = field(default_factory=list)


def solve(vehicle: Vehicle, source: PowerCurve, gearbox, drive: dict,
          material: Material, area_override=None,
          transmission: Transmission | None = None, occupant_mass: float = 60.0,
          cd_area_override: float | None = None) -> Solution:
    mass = vehicle.mass + occupant_mass
    r = float(drive["radius"])
    notes = list(drive["notes"])
    radii = list(drive["radii"])
    if drive["kind"] == "wheel" and len(radii) > 1:
        notes.append(f"轮面半径不唯一 {radii}，按最大者 {r:.5f} 计算")

    # 只有 max_drive_torque > 0 的驱动端被驱动；其余是随动轮，只分担质量。
    ends = drive["ends"]
    driven = [e for e in ends if e.max_drive_torque > 0] or ends
    n_driven = len(driven)
    n_total = max(int(drive["total"]), len(ends), n_driven)
    drive_limits = [e.max_drive_torque for e in driven]
    limit_per_end = min(drive_limits)
    if len({round(x, 3) for x in drive_limits}) > 1:
        notes.append(f"驱动端力矩上限不一致 {sorted({round(x, 1) for x in drive_limits})}，"
                     f"按等比开放差速器估算，每端取最小上限")
    if n_driven < n_total:
        notes.append(f"{n_total} 个车轮里 {n_driven} 个被驱动，"
                     f"附着上限按驱动轮占比 {n_driven / n_total:.2f} 折算")

    # 最高档能跑多快还有一条独立上限：驱动轮的角速度上限。
    speed_caps = [(e.max_speed * r, e.kind) for e in driven if e.max_speed is not None]
    v_cap, cap_kind = min(speed_caps) if speed_caps else (None, None)

    # 挡位之后的固定减速：变速箱终传比 × 传动箱减速比。
    trans_ratio = transmission.driven_ratio({e.name for e in driven}, notes) \
        if transmission is not None else 1.0
    stage_ratio = gearbox.final_ratio * trans_ratio

    # 逐子零件 AABB 相加：代码直接施加阻力的口径，不含遮挡，是阻力的上界。
    boxes = [b for sp in vehicle.sub_parts for b in hitbox_boxes(sp)]
    area_sum = [0.0, 0.0, 0.0]
    for sp in vehicle.sub_parts:
        for i, value in enumerate(sub_part_area(sp)):
            area_sum[i] += value
    # 轮廓：所有包围盒投影后的并集面积，接近物理正投影。
    area_union = tuple(silhouette_area(boxes, axis) for axis in (0, 1, 2))
    if area_override:
        area = tuple(float(x) for x in area_override)
        area_sum = area
    else:
        area = area_union
        explicit = [sp for sp in vehicle.sub_parts if any(p > 0 for p in sp.projected_area)]
        if explicit:
            notes.append(f"{len(explicit)} 个子零件显式声明了 projected_area，"
                         f"轮廓面积仍按模型包围盒计算")

    mu = material.friction_xy[1] * BLOCK_FRICTION
    c_rr = material.c_rr * BLOCK_ROLLING    # 地面方块倍数
    grip = mu * mass * G * n_driven / n_total

    # 气动：逐子零件按包内气动点求前向 Cd·A；未声明气动点的零件按默认系数 1.0 计入。
    aero_info = drag_area(vehicle)
    if cd_area_override is not None:
        cd_area = float(cd_area_override)
        aero_source = "override"
    else:
        cd_area = aero_info["total"]
        aero_source = "pack"
    if aero_info["default"]:
        notes.append(f"{aero_info['default']} 个子零件未声明 hydrodynamics，"
                     f"前向二阶系数按默认 {DEFAULT_QUADRATIC:g} 计入")

    forward = gearbox.forward()
    gears = []
    for index, ratio in enumerate(forward, start=1):
        total_ratio = ratio * stage_ratio
        tau_w = source.max_torque * total_ratio / n_driven
        source_force = source.max_torque * total_ratio / r
        motor_force = min(tau_w, limit_per_end) * n_driven / r
        force = min(motor_force, grip)
        if grip < motor_force:
            bound = "附着"
        elif motor_force < source_force:
            bound = "轮端夹紧"
        else:
            bound = "动力源"
        gears.append(dict(gear=index, ratio=total_ratio, tau_w=tau_w,
                          force=force, accel=force / mass, bound=bound))

    # 源转子在离合器锁合、轮胎纯滚动时折算到车身纵向的质量。
    # 字段口径见 references/engineering-model.md §十二。
    launch = None
    inertia = float(getattr(source, "inertia", 0.0) or 0.0)
    if inertia > 0 and gears:
        equivalent = inertia * gears[0]["ratio"] ** 2 / (r * r)
        launch = dict(inertia=inertia, equivalent_mass=equivalent,
                      multiple=equivalent / mass,
                      accel=source.max_torque / inertia * r / gears[0]["ratio"])
        if equivalent > 3 * mass:
            notes.append(
                f"刚性轴系假设：一挡折算惯量 {equivalent:,.1f} kg = {equivalent / mass:.1f} 倍运行质量"
                f"（I {inertia:g} kg·m² × i₁²/r²），对应参考加速度 {launch['accel']:.2f} m/s²；"
                f"检查离合锁合后源转子升速占用的扭矩")

    def traction(v: float, total_ratio: float) -> float:
        # 静态极速搜索限于红线内。夹住边界转速，消除浮点误差。
        rpm = min(v * total_ratio / r * 30 / math.pi, source.red_line_rpm)
        tau = source.net_torque(rpm)
        if tau <= 0:
            return 0.0
        tau_w = tau * total_ratio / n_driven
        return min(tau_w, limit_per_end) * n_driven / r

    if launch and isinstance(source, Motor):
        launch["stall_force"] = min(grip, traction(0, gears[0]["ratio"]))
        if source.torque(0) < source.max_torque:
            notes.append(f"电机在静止时提供 {source.torque(0):g} N·m，低于峰值 {source.max_torque:g} N·m。"
                         "坡道起步需按零速牵引力核对。")
        if launch["stall_force"] <= c_rr * mass * G:
            notes.append("零速牵引力未超过估算滚阻，静态极速不保证能从静止达到。")

    def solve_top(drag: float) -> dict:
        def resistance(v: float) -> float:
            return aero(drag, v) + c_rr * mass * G

        def feasible(v: float, total_ratio: float) -> bool:
            return traction(v, total_ratio) >= resistance(v)

        # 任意点表可以有多个可行速度区间。检查所有节点与功率峰，避免漏掉窄峰。
        steps = 200
        best = (0.0, 0, 0.0)
        for index, ratio in enumerate(forward, start=1):
            total_ratio = ratio * stage_ratio
            speed_per_rpm = math.pi / 30 * r / total_ratio
            v_red = source.red_line_rpm * speed_per_rpm
            if v_cap is not None:
                v_red = min(v_red, v_cap)
            speeds = {v_red * (i / steps) for i in range(steps + 1)}
            speeds.update(min(v_red, rpm * speed_per_rpm) for rpm in source.speeds)
            speeds.add(min(v_red, source.max_power_rpm * speed_per_rpm))
            v, hi = 0.0, v_red
            for x in sorted(speeds, reverse=True):
                if feasible(x, total_ratio):
                    if x == v_red:
                        v = v_red
                        break
                    lo = x
                    for _ in range(60):
                        mid = (lo + hi) / 2
                        if feasible(mid, total_ratio):
                            lo = mid
                        else:
                            hi = mid
                    v = lo
                    break
                hi = x
            if v > best[0]:
                best = (v, index, v * total_ratio / r * 30 / math.pi)


        v, gear, rpm = best
        total_ratio = gears[gear - 1]["ratio"]
        red_top = source.red_line_rpm * math.pi / 30 * r / total_ratio
        bound = "红线" if abs(v - red_top) < 0.05 else "功率"
        if v_cap is not None and v >= v_cap - 1e-6:
            v, bound = v_cap, "履带转速" if cap_kind == "track" else "车轮转速"
            rpm = v * total_ratio / r * 30 / math.pi
        return dict(
            kmh=v * KMH, gear=gear, rpm=rpm,
            red_kmh=red_top * KMH,
            bound=bound,
            forces=dict(
                traction=traction(v, total_ratio),
                aero=aero(drag, v),
                rolling=c_rr * mass * G,
                damping=source.damping_torque(rpm) * total_ratio / r,
            ))

    top = solve_top(cd_area)
    top_upper = top

    peak = source.peak_power()
    rated = peak[0]
    util = source.power_utilization()

    if abs(rated - source.max_power) / source.max_power > 0.01:
        notes.append(
            f"max_power 字段 {source.max_power:.0f} W 与曲线峰值 {rated:.0f} W 偏差 "
            f"{abs(rated - source.max_power) / source.max_power * 100:.1f}% > 1%")

    return Solution(curb_mass=vehicle.mass, occupant_mass=occupant_mass, mass=mass,
                    r=r, drive_kind=drive["kind"],
                    n_driven=n_driven, n_total=n_total, max_drive_torque=limit_per_end,
                    area=area, area_sum=tuple(area_sum),
                    cd_area=cd_area, aero_source=aero_source,
                    c_rr=c_rr, mu=mu, gears=gears, top=top, top_upper=top_upper, launch=launch,
                    peak_power=peak, power_util=util, rated_power=rated,
                    transmission=transmission, transmission_ratio=trans_ratio, notes=notes)
