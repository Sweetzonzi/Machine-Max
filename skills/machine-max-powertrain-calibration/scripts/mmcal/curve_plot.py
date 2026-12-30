"""动力源静态曲线与内燃机净输出试算。绘图只用 Python 标准库。"""

from __future__ import annotations

import json
import math
from html import escape
from pathlib import Path

from .source import Engine, PowerCurve


def target_curve(engine, torque, torque_rpm, kw, power_rpm):
    """给定两个净输出峰值，返回怠速至红线区间的试算扭矩函数。拒绝物理上冲突的目标。"""
    if not isinstance(engine, Engine):
        raise ValueError("--target 只适用于内燃机")
    spec = dict(max_torque=torque, max_torque_rpm=torque_rpm, max_power=kw * 1000,
                max_power_rpm=power_rpm, idle_rpm_torque_ratio=engine.idle_ratio)
    return Engine.specification(spec, engine.idle_rpm, engine.red_line_rpm)[0]


def _step(span):
    """给纵轴选约五个主刻度。"""
    unit = 10 ** math.floor(math.log10(span / 5))
    return next(k * unit for k in (1, 1.5, 2, 2.5, 4, 5, 8, 10) if 5 * k * unit >= span)


def write_plot(path: Path, source: PowerCurve, name: str, target=None):
    """写出可独立打开的矢量图或交互页，输入转速用 rpm，功率用 kW。"""
    ext = path.suffix.lower()
    if ext not in (".svg", ".html"):
        raise ValueError("--plot 文件名须以 .svg 或 .html 结尾")
    start = getattr(source, "idle_rpm", 0)
    end = source.red_line_rpm
    if not 0 <= start < end or not all(math.isfinite(v) and v > 0 for v in
                                        (end, source.max_power, source.max_torque)):
        raise ValueError("绘图需要有效的转速范围、峰值功率和峰值扭矩")
    trial = target_curve(source, *target) if target else None
    # 同时采样曲线转折点和静态净功率峰值，避免窄峰被等距采样漏掉。
    peak, at = source.peak_net_power()
    speeds = {start + (end - start) * i / 500 for i in range(500)}
    speeds.update((start, end, at, source.max_power_rpm))
    speeds.update(source.speeds)
    if target:
        speeds.update((target[1], target[3]))
    rows = []
    for n in sorted(r for r in speeds if start <= r <= end):
        torque = source.torque(n)
        drag = source.damping_torque(n)
        row = ([n, torque + drag, torque, -drag] if isinstance(source, Engine)
               else [n, torque, torque - drag, -drag])
        if trial:
            row.append(trial(n))
        if not all(math.isfinite(v) for v in row):
            raise ValueError(f"{n:g} rpm 处存在无效曲线值")
        rows.append(row)

    path.parent.mkdir(parents=True, exist_ok=True)
    if ext == ".html":
        preset = editor_preset(source)
        if target:
            preset["goal"] = target
            preset["trial"] = [[n, t, drag] for n, _, _, drag, t in rows]
        path.write_text(editor_html([preset]), encoding="utf-8")
        return

    title = escape(name)
    gross, net, goal = "#79899b", "#bd501d", "#007969"
    series = [(1, gross, "内阻前" if isinstance(source, Engine) else "电磁输出"), (2, net, "当前净输出")]
    if target:
        series.append((4, goal, "试算净输出"))
    svg = ['<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1120 464" width="1120" height="464" '
           'role="img" aria-labelledby="title">',
           f'<title id="title">{title} · {escape(source.source)} · {source.kind}扭矩与功率</title>',
           '<rect width="1120" height="464" fill="white"/>',
           '<g font-family="Microsoft YaHei, Noto Sans CJK SC, sans-serif" fill="#192f45" font-size="14">']

    def label(x, y, text, extra=""):
        svg.append(f'<text x="{x:g}" y="{y:g}" {extra}>{text}</text>')

    def line(x1, y1, x2, y2, color, extra=""):
        svg.append(f'<line x1="{x1:g}" y1="{y1:g}" x2="{x2:g}" y2="{y2:g}" stroke="{color}" {extra}/>')

    label(32, 38, escape(source.source if len(source.source) <= 48 else "…" + source.source[-45:]),
          'font-size="21" font-weight="bold"')
    for index, (col, color, text) in enumerate(series):
        x = 674 + index * 144
        line(x, 30, x + 26, 30, color, 'stroke-width="3"' + (' stroke-dasharray="6 4"' if col == 1 else ''))
        label(x + 34, 35, text, f'fill="{color}" font-weight="bold"')

    info = f'曲线峰值 {source.max_power / 1000:g} kW　·　满开净峰值 {peak/1000:.1f} kW @ {at:g} rpm'
    if target:
        info += f'　｜　试算目标 {target[0]:g} N·m @ {target[1]:g} rpm，{target[2]:g} kW @ {target[3]:g} rpm'
    label(32, 71, info, 'fill="#465c70" font-size="15"')
    line(32, 90, 1088, 90, "#d7e0e8")
    for panel, (left, heading) in enumerate(((84, "扭矩  /  N·m"), (628, "功率  /  kW"))):
        label(left, 124, heading, 'font-size="17" font-weight="bold"')
        scale = [row[0] * math.pi / 30000 if panel else 1 for row in rows]
        values = [[row[j] * k for row, k in zip(rows, scale)] for j, _, _ in series]
        high = max(max(map(max, values)), source.max_power / 1000 if panel else source.max_torque)
        low = min(map(min, values))
        tick = _step(high)
        high = math.ceil(high / tick) * tick
        low = min(0, low * 1.05)
        dx, dy = 452 / (end - start), 230 / (high - low)
        zero = 147 + high * dy
        xs = [left + (row[0] - start) * dx for row in rows]
        for j in range(round(high / tick) + 1):
            value = j * tick
            y = zero - value * dy
            line(left, y, left + 452, y, "#dee5ed" if j else "#99a9b9")
            label(left - 11, y + 5, f"{value:g}", 'text-anchor="end" fill="#516478"')
        # 优先标出两端和峰值转速，在空开的位置补整千或整百刻度。
        marks = {start: "#516478", end: "#516478"}
        def mark(n, color):
            if min(abs(n - tick_rpm) * dx for tick_rpm in marks) >= 53:
                marks[n] = color

        if target:
            mark(target[3 if panel else 1], goal)
        mark(rows[values[1].index(max(values[1]))][0], net)
        step = _step((end - start) * .8)
        for j in range(math.ceil(start / step), math.ceil(end / step)):
            mark(j * step, "#516478")
        for n, color in sorted(marks.items()):
            x = left + (n - start) * dx
            line(x, 378, x, 383, color)
            label(x, 403, f"{n:.0f}", f'text-anchor="middle" fill="{color}"')
        label(left + 452, 123, "转速  /  rpm", 'text-anchor="end" fill="#65778a"')
        if panel:
            y = zero - source.max_power / 1000 * dy
            line(left, y, left + 452, y, "#8b9aaa", 'stroke-dasharray="2 4"')
        for (col, color, _), ys in zip(series, values):
            points = " ".join(f"{x:.2f},{zero - v * dy:.2f}" for x, v in zip(xs, ys))
            style = 'stroke-width="2.2" stroke-dasharray="7 4"' if col == 1 else 'stroke-width="3.5"'
            svg.append(f'<polyline id="c{panel}-{col}" points="{points}" fill="none" stroke="{color}" '
                       f'stroke-linejoin="round" {style}/>')
            if col != 1:
                i = ys.index(max(ys))
                svg.append(f'<circle class="peak" cx="{xs[i]:.2f}" cy="{zero - ys[i]*dy:.2f}" r="5" '
                           f'fill="{color}" stroke="white" stroke-width="1.5"/>')

    note = "静态轴端曲线，未计怠速调节、车控限转和传动损失。"
    if trial:
        note += "试算按净值给峰，红线功率取目标峰值的 90%。"
    elif not isinstance(source, Engine):
        note += "电机按理想供电估算，未计电网和步内供电限制。"
    label(32, 444, note, 'fill="#516478"')
    svg.append('</g></svg>')
    path.write_text("\n".join(svg), encoding="utf-8")


def editor_preset(source: PowerCurve) -> dict:
    """按内容包字段名生成滑条初值。功率用 W，转速用 rpm，扭矩用 N·m。"""
    fields = dict(source.fields(), damping_factors=source.damping)
    return dict(name=source.source, fields=fields)


def editor_html(presets: list[dict]) -> str:
    """把一组动力源装入离线滑条页。只嵌入曲线参数和可选的固定试算线。"""
    template = Path(__file__).resolve().parents[2] / "assets" / "curve-editor.html"
    data = json.dumps(presets, allow_nan=False, ensure_ascii=False, separators=(",", ":"))
    # JSON 字符串里的标签不能结束 script 元素。
    return template.read_text(encoding="utf-8").replace(
        '<script id="presets" type="application/json">[]</script>',
        '<script id="presets" type="application/json">' + data.replace("<", r"\u003c") + '</script>')
