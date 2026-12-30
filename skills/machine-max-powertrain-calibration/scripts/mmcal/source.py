"""动力源曲线：内燃机与电机。

两种曲线的形状不同，但对外接口一致：`torque(rpm)` / `net_torque(rpm)` /
`curve_power(rpm)` / `peak_power()`。
"""

from __future__ import annotations

import math
import re
from bisect import bisect_left

from .constants import DEFAULT_ENGINE, DEFAULT_MOTOR
from .pack import Entry


class PowerCurve:
    """两种动力源共用的功率与峰值求值。"""

    max_power: float
    max_torque: float
    red_line_rpm: float
    damping: list
    source: str
    kind = ""

    def torque(self, rpm: float) -> float:      # pragma: no cover - 由子类实现
        raise NotImplementedError

    def raw_torque(self, rpm: float) -> float:
        """曲线定义的扭矩，内燃机为净扭矩，电机为电磁扭矩。"""
        return self.torque(rpm)

    def damping_torque(self, rpm: float) -> float:  # pragma: no cover
        raise NotImplementedError

    def net_torque(self, rpm: float) -> float:
        return self.torque(rpm) - self.damping_torque(rpm)

    def curve_power(self, rpm: float) -> float:
        """曲线功率 τ(n)·ω，内燃机按净值，电机按电磁扭矩。"""
        return self.torque(rpm) * rpm * math.pi / 30

    def net_power(self, rpm: float) -> float:
        return self.net_torque(rpm) * rpm * math.pi / 30

    def _table(self, table, motor):
        if not isinstance(table, dict) or len(table) < 2:
            raise ValueError("torque_curve 需要至少两个转速键和对应的扭矩")
        for key, value in table.items():
            if not isinstance(key, str) or not re.fullmatch(r"[0-9]+(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?", key):
                raise ValueError(f"torque_curve 转速键无效 {key!r}")
            n, t = float(key), _number(value, f"torque_curve[{key}]")
            zero = motor and n == 0 and re.fullmatch(r"0+(?:\.0+)?(?:[eE][+-]?[0-9]+)?", key)
            if (not zero and not MIN_RPM < n <= MAX_RPM) or t < 0 or not math.isfinite(n * t):
                raise ValueError(f"torque_curve[{key}] 转速无效、扭矩为负或功率溢出")
            self.points.append([n, t])
        self.points.sort(key=lambda row: row[0])
        for left, right in zip(self.points, self.points[1:]):
            if left[0] * RAD >= right[0] * RAD:
                raise ValueError(f"torque_curve 转速重复或过近 {right[0]} rpm")

    def _interpolate(self, rpm):
        i = bisect_left(self.speeds, rpm)
        if i == 0:
            return self.points[0][1] if rpm == 0 else self.points[0][1] * (rpm / self.speeds[0])
        n, t = self.points[i - 1]
        if i == len(self.points):
            return t * (n / rpm)
        right, value = self.points[i]
        if rpm == right:
            return value
        if n == 0:
            return t + (value - t) * (rpm / right)
        return value + (value - t) * n / (right - n) * ((rpm - right) / rpm)

    def _peak_span(self, values, end):
        peak = max(values)
        first = next(i for i, v in enumerate(values) if v >= peak * (1 - 1e-9))
        last = first
        while last + 1 < len(values) and values[last + 1] >= peak * (1 - 1e-9):
            last += 1
        return peak, self.speeds[first], end if last == len(values) - 1 else self.speeds[last]

    def _peaks(self):
        self.speeds = [n for n, _ in self.points]
        self.max_torque, self.max_torque_rpm, self.torque_end = self._peak_span(
            [t for _, t in self.points], self.speeds[-1])
        self.max_power, self.max_power_rpm, self.power_end = self._peak_span(
            [n * RAD * t for n, t in self.points], self.red_line_rpm)
        (_, t0), (n1, t1) = self.points[:2]
        if self.speeds[0] == 0 and t1 < .5 * t0:
            n = n1 * (.5 / (1 - t1 / t0))
            p = (.5 * t0) * (n * RAD)
            if p >= self.max_power:
                self.max_power = p
                self.max_power_rpm = self.power_end = n
        if not (0 < self.max_power < math.inf and math.isfinite(self.max_torque * 1.5)):
            raise ValueError("扭矩须有限且峰值功率为正")
        for (a, ta), (b, tb) in zip(self.points, self.points[1:]):
            if not math.isfinite((tb - ta) * (a * RAD) / (b * RAD - a * RAD)):
                raise ValueError("扭矩点间距过小或数值溢出")

    def peak_power(self) -> tuple:
        return self.max_power, self.max_power_rpm

    def peak_net_power(self) -> tuple:
        """按至多 24000 个采样区间估算轴端峰值，并检查全部转折点。"""
        count = min(24000, math.ceil(self.red_line_rpm))
        speeds = set(self.speeds) | {self.max_power_rpm, min(200, self.red_line_rpm)}
        speeds.update(self.red_line_rpm * (i / count) for i in range(count + 1))
        n = max(sorted(speeds), key=self.net_power)
        return self.net_power(n), n

    def fields(self, points=False) -> dict:
        """可直接写入型号的曲线字段。电机的隐式零速点无需写入。"""
        fields = dict(red_line_rpm=self.red_line_rpm)
        if isinstance(self, Engine):
            fields["idle_rpm"] = self.idle_rpm
        if points or not self.spec:
            rows = self.points
            if isinstance(self, Motor) and self.implicit_zero and len(rows) > 2:
                rows = rows[1:]
            fields["torque_curve"] = {str(n).removesuffix(".0"): t for n, t in rows}
        else:
            fields.update(self.spec)
        return fields

    def power_utilization(self) -> float:
        """净峰值所在转速的净功率占内阻前功率之比。"""
        power, rpm = self.peak_net_power()
        indicated = power + self.damping_torque(rpm) * rpm * math.pi / 30
        return power / indicated if indicated else 0.0

    def rows(self) -> list:      # pragma: no cover - 由子类实现
        raise NotImplementedError


RAD = math.pi / 30
# 音效采样使用单精度，须容纳正的怠速和两倍红线。
MIN_RPM = 2.0 ** -150
MAX_RPM = (2 - 2.0 ** -23) * 2.0 ** 126


def _number(value, name):
    if type(value) not in (int, float) or not math.isfinite(value):
        raise ValueError(f"{name} 需要有限数值")
    return float(value)


def _span(data, name):
    value = data.get(name)
    pair = value if isinstance(value, list) else [value, value]
    if len(pair) != 2:
        raise ValueError(f"{name} 应为单值或 [起点, 终点]")
    return tuple(_number(x, name) for x in pair)


class Engine(PowerCurve):
    """满负荷曲轴净扭矩。与内容包共用两种输入格式，按功率线性插值。"""

    kind = "内燃机"
    spec_fields = ("max_torque", "max_torque_rpm", "max_power", "max_power_rpm",
                   "idle_rpm_torque_ratio", "red_line_power_ratio")

    def __init__(self, data: dict, source: str):
        self.source = source
        self.inertia = _number(data.get("inertia", DEFAULT_ENGINE["inertia"]), "inertia")
        self.damping = [_number(v, "damping_factors") for v in
                        data.get("damping_factors", DEFAULT_ENGINE["damping_factors"])]
        self.idle_rpm = _number(data.get("idle_rpm", DEFAULT_ENGINE["idle_rpm"]), "idle_rpm")
        if not MIN_RPM < self.idle_rpm <= MAX_RPM or self.inertia <= 0:
            raise ValueError("idle_rpm 和 inertia 必须大于零")
        self.spec = {k: data[k] for k in self.spec_fields if k in data}
        self.points = []
        if "torque_curve" in data:
            if self.spec:
                raise ValueError("torque_curve 与峰值和比例字段互斥")
            self._table(data["torque_curve"], motor=False)
            last = self.points[-1][0]
            self.red_line_rpm = _number(data.get("red_line_rpm", last), "red_line_rpm")
            if not last <= self.red_line_rpm <= MAX_RPM or self.idle_rpm >= self.red_line_rpm:
                raise ValueError("红线需覆盖全部点且高于怠速")
        else:
            self.red_line_rpm = _number(data.get("red_line_rpm", DEFAULT_ENGINE["red_line_rpm"]), "red_line_rpm")
            self._compile()
        self._peaks()
        if self.torque(self.idle_rpm) <= 0:
            raise ValueError("怠速处的满开净矩必须为正")
        self.idle_ratio = self.torque(self.idle_rpm) / self.max_torque

    @classmethod
    def from_entry(cls, entry: Entry) -> "Engine":
        try:
            return cls(entry.data, f"{entry.pack.namespace}:{entry.path.stem}")
        except (ValueError, TypeError) as exc:
            raise SystemExit(f"{entry.path}: {exc}") from exc

    @staticmethod
    def specification(spec: dict, idle: float, end: float):
        """构造规格解析函数及平台端点，转速取怠速至红线。"""
        t = _number(spec.get("max_torque"), "max_torque")
        p = _number(spec.get("max_power"), "max_power")
        ta, tb = _span(spec, "max_torque_rpm")
        pa, pb = _span(spec, "max_power_rpm")
        low, high = (_number(spec.get(k, DEFAULT_ENGINE[k]), k) for k in Engine.spec_fields[-2:])
        if not (idle < ta <= tb <= pa <= pb <= end <= MAX_RPM and t > 0 and p > 0 and math.isfinite(t * end)
                and 0 < low <= 1 and 0 <= high <= 1):
            raise ValueError("检查峰值、比例与转速顺序，要求怠速 < 扭矩平台 ≤ 功率平台 ≤ 红线")
        if not tb * (1 - 1e-12) <= p / (t * RAD) <= pa * (1 + 1e-12):
            raise ValueError(f"峰值功率应在 {t * tb * RAD / 1000:g} 到 {t * pa * RAD / 1000:g} kW 之间")

        def sample(n):
            if n <= ta:
                u = (n - idle) / (ta - idle)
                return t * (low + (1 - low) * u * (1 + u * (1 - u)))
            if n <= tb:
                return t
            if n < pa:
                u = (n - tb) / (pa - tb)
                a, b = max(0, p - t * tb * RAD) * (1 - u), max(0, t * pa * RAD - p) * u
                return (p - (a * (a / (a + b)) if a else 0)) / (n * RAD)
            if n <= pb:
                return p / (n * RAD)
            u = (n - pb) / (end - pb)
            return p * (1 - (1 - high) * u * u) / (n * RAD)

        return sample, [(idle, t * low), (ta, t), (tb, t), (pa, p / (pa * RAD)),
                        (pb, p / (pb * RAD)), (end, p * high / (end * RAD))]

    def _compile(self):
        sample, anchors = self.specification(self.spec, self.idle_rpm, self.red_line_rpm)
        p, t = self.spec["max_power"], self.spec["max_torque"]

        def append(n, torque, depth=0):
            left, value = self.points[-1]
            mid = (left + n) * .5
            if depth < 10 and left < mid < n:
                for u in (.25, .5, .75):
                    at = left + (n - left) * u
                    diff = abs(sample(at) - (value * left * (1 - u) + n * torque * u) / at)
                    if diff > t * .001 or diff * at * RAD > p * .001:
                        append(mid, sample(mid), depth + 1)
                        append(n, torque, depth + 1)
                        return
            self.points.append([n, torque])

        self.points.append(list(anchors[0]))
        for i, (rpm, value) in enumerate(anchors[1:], 1):
            if rpm > self.points[-1][0]:
                if i in (2, 4):
                    self.points.append([rpm, value])
                else:
                    append(rpm, value)

    def torque(self, rpm: float) -> float:
        if not 0 < rpm <= self.red_line_rpm:
            return 0.0
        return self._interpolate(rpm)

    net_torque = torque

    peak_net_power = PowerCurve.peak_power

    def damping_torque(self, rpm: float) -> float:
        w = abs(rpm) * RAD
        return sum(c * w ** i for i, c in enumerate(self.damping)) if w else 0.0

    def rows(self) -> list:
        def span(a, b):
            return f"{a:g}" if a == b else f"{a:g}–{b:g}"
        return [
            ("类型", self.kind + (" · 规格" if self.spec else " · 扭矩点表")),
            ("怠速 / 红线", f"{self.idle_rpm:g} / {self.red_line_rpm:g} rpm"),
            ("峰值净扭矩", f"{self.max_torque:g} N·m @ {span(self.max_torque_rpm, self.torque_end)} rpm"),
            ("峰值净功率", f"{self.max_power / 1000:g} kW @ {span(self.max_power_rpm, self.power_end)} rpm"),
        ]


class Motor(PowerCurve):
    """以绝对转速查询电磁扭矩，支持规格和转速点表。"""

    kind = "电机"

    def __init__(self, max_power=None, max_torque=None, red_line_rpm=None, red_line_power_ratio=None,
                 damping=None, source="", *, torque_curve=None, inertia=DEFAULT_MOTOR["inertia"]):
        self.source = source
        self.inertia = _number(inertia, "inertia")
        if self.inertia <= 0:
            raise ValueError("inertia 必须大于零")
        self.damping = [_number(v, "damping_factors") for v in
                        (DEFAULT_MOTOR["damping_factors"] if damping is None else damping)]
        self.spec = {}
        self.points = []
        if torque_curve is not None:
            if any(v is not None for v in (max_power, max_torque, red_line_power_ratio)):
                raise ValueError("torque_curve 与峰值和红线功率比例互斥")
            self._table(torque_curve, motor=True)
            last = self.points[-1][0]
            self.red_line_rpm = last if red_line_rpm is None else _number(red_line_rpm, "red_line_rpm")
            if not last <= self.red_line_rpm <= MAX_RPM:
                raise ValueError("红线须覆盖全部控制点")
            self.implicit_zero = self.points[0][0] > 0
            if self.implicit_zero:
                self.points.insert(0, [0.0, self.points[0][1]])
        else:
            p = _number(max_power, "max_power")
            t = 100.0 if max_torque is None else _number(max_torque, "max_torque")
            end = 10000.0 if red_line_rpm is None else _number(red_line_rpm, "red_line_rpm")
            high = .8 if red_line_power_ratio is None else _number(red_line_power_ratio, "red_line_power_ratio")
            if not (p > 0 and t > 0 and MIN_RPM < end <= MAX_RPM and 0 <= high <= 1 and t * RAD > 0):
                raise ValueError("检查电机峰值、红线转速与红线功率比例")
            base = p / (t * RAD)
            if not MIN_RPM < base <= end * (1 + 1e-12):
                raise ValueError("电机基速须为正且不超过红线")
            self.spec = dict(max_power=p, max_torque=t, red_line_power_ratio=high)
            self.implicit_zero = True
            self.red_line_rpm = end
            self.points = [[0.0, t]]
            if base * RAD < end * RAD:
                self.points.extend([[base, t], [end, high * p / (end * RAD)]])
            else:
                self.points.append([end, t])
        self._peaks()
        if self.spec:
            self.base_rpm = self.torque_end
            self.red_line_power_ratio = self.spec["red_line_power_ratio"]

    @classmethod
    def from_entry(cls, entry: Entry) -> "Motor":
        data = entry.data
        try:
            fields = {k: data[k] for k in ("max_power", "max_torque", "red_line_rpm", "red_line_power_ratio",
                                           "torque_curve", "inertia") if k in data}
            if any(v is None for v in fields.values()):
                raise ValueError("电机曲线字段不能为 null")
            return cls(**fields, damping=data.get("damping_factors"),
                       source=f"{entry.pack.namespace}:{entry.path.stem}")
        except (TypeError, ValueError) as exc:
            raise SystemExit(f"{entry.path}: {exc}") from exc

    def torque(self, rpm: float) -> float:
        if not math.isfinite(rpm):
            return 0.0
        rpm = abs(rpm)
        limit = self._interpolate(rpm)
        if rpm <= self.red_line_rpm:
            return limit
        return limit * .5 ** ((rpm - self.red_line_rpm) / (.1 * self.red_line_rpm))

    def damping_torque(self, rpm: float) -> float:
        # 报表取阻力矩幅值。电机在 0 到 200 rpm 平滑引入阻力。
        w = abs(rpm) * math.pi / 30
        return min(1.0, abs(rpm) / 200.0) * sum(c * w ** i for i, c in enumerate(self.damping))

    def rows(self) -> list:
        rows = [
            ("类型", self.kind + (" · 规格" if self.spec else " · 扭矩点表")),
            ("红线转速", f"{self.red_line_rpm:g} rpm"),
            ("峰值电磁扭矩", f"{self.max_torque:g} N·m"),
            ("峰值电磁功率", f"{self.max_power / 1000:g} kW"),
        ]
        if self.spec:
            rows.extend([("基速", f"{self.base_rpm:g} rpm"), ("红线功率比", f"{self.red_line_power_ratio:.2f}")])
        else:
            rows.append(("零速电磁扭矩", f"{self.torque(0):g} N·m"))
        return rows


SOURCES = {"engine": Engine, "motor": Motor}


def from_entry(entry: Entry, kind: str) -> PowerCurve:
    if kind not in SOURCES:
        raise SystemExit(f"未知动力源类型 {kind}（可选：{', '.join(SOURCES)}）")
    return SOURCES[kind].from_entry(entry)
