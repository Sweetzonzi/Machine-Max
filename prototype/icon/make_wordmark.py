"""生成 prototype/icon/index.html：宽体矢量字标方向（字形修正版）。

字形直接在最终坐标系里构造：每条笔画都是等厚（垂直于笔画方向的厚度 = T）的带状多边形，
再用 shapely 求并集得到单个轮廓。斜体不再用整体错切，避免斜切把一个方向的笔画压细、
另一个方向压粗；M 的竖腿与斜笔在顶部有实打实的重叠，不再只靠一个点相连。
"""
import math
import pathlib
import sys

from shapely.affinity import translate
from shapely.geometry import LineString, Polygon
from shapely.ops import unary_union

H = 100.0
T = 24.0
RED, WHITE, PLATE = "#E5352B", "#F4F4F1", "#0E1013"


def f(v):
    s = f"{v:.2f}".rstrip("0").rstrip(".")
    return "0" if s in ("-0", "") else s


def clean_ring(pts, eps=1e-6):
    """去掉并集结果里共线的多余顶点。"""
    out = []
    n = len(pts)
    for i in range(n):
        x0, y0 = pts[i - 1]
        x1, y1 = pts[i]
        x2, y2 = pts[(i + 1) % n]
        if abs((x1 - x0) * (y2 - y1) - (y1 - y0) * (x2 - x1)) > eps:
            out.append((x1, y1))
    return out


def path_d(geom, dx=0.0, dy=0.0):
    polys = [geom] if geom.geom_type == "Polygon" else list(geom.geoms)
    parts = []
    for poly in polys:
        for ring in [poly.exterior] + list(poly.interiors):
            pts = clean_ring(list(ring.coords)[:-1])
            parts.append("M" + " L".join(f"{f(x + dx)} {f(y + dy)}" for x, y in pts) + "Z")
    return "".join(parts)


def band(x_bot, x_top, h):
    """水平厚度为 h 的斜带：中心线从 (x_bot, H) 到 (x_top, 0)，上下端水平切齐。"""
    return Polygon([(x_bot - h / 2, H), (x_bot + h / 2, H), (x_top + h / 2, 0), (x_top - h / 2, 0)])


def letter_m(W, alpha, cL, cR, yv0, fb, thick=T):
    """宽体 M。
    alpha：竖腿倾角；cL / cR：左、右斜笔中心线在顶边相对竖腿中心线的内移量；
    yv0：两条斜笔中心线的交点高度；fb：V 底端平切的宽度。
    斜笔在两条下缘的交点之上截断，截断处两下缘之间的宽度正好是 fb，不留台阶。
    """
    k = math.tan(math.radians(alpha))
    hl = thick / math.cos(math.radians(alpha))
    xl, xr = hl / 2, W - hl / 2
    kk = H * k
    xv = W / 2 + (H - yv0) * k
    CL, CR = xl + kk + cL, xr + kk - cR
    bL, bR = math.atan2(xv - CL, yv0), math.atan2(CR - xv, yv0)
    hL, hR = thick / math.cos(bL), thick / math.cos(bR)
    tL, tR = math.tan(bL), math.tan(bR)
    # 左斜笔下缘：x = CL - hL/2 + y·tL；右斜笔下缘：x = CR + hR/2 - y·tR
    yq = ((CR + hR / 2) - (CL - hL / 2)) / (tL + tR)
    yv = yq - fb / (tL + tR)
    left = Polygon([(CL - hL / 2, 0), (CL + hL / 2, 0),
                    (CL - hL / 2 + yv * tL + hL, yv), (CL - hL / 2 + yv * tL, yv)])
    right = Polygon([(CR - hR / 2, 0), (CR + hR / 2, 0),
                     (CR + hR / 2 - yv * tR, yv), (CR + hR / 2 - yv * tR - hR, yv)])
    # 每条斜笔在另一条斜笔的下缘处截断：两条斜笔在 V 底相交后不再互相越过
    big, e = 1e4, 10.0
    left_half = Polygon([(CL - hL / 2 - e * tL, -e), (CL - hL / 2 + (H + e) * tL, H + e),
                         (big, H + e), (big, -e)])
    right_half = Polygon([(CR + hR / 2 + e * tR, -e), (CR + hR / 2 - (H + e) * tR, H + e),
                          (-big, H + e), (-big, -e)])
    left, right = left.intersection(right_half), right.intersection(left_half)
    shape = unary_union([
        band(xl, xl + kk, hl),
        band(xr, xr + kk, hl),
        left,
        right,
    ])
    # 斜笔不得伸出两条竖腿外缘围成的平行四边形
    bound = Polygon([(0, H), (kk, 0), (W + kk, 0), (W, H)])
    return shape.intersection(bound)


def letter_x(alpha, psi, phi, thick=T):
    """宽体 X 的两条斜杠（反斜杠、斜杠）。交点落在字身中线（随倾角偏移）的中高处。"""
    k = math.tan(math.radians(alpha))
    xm = H * k / 2
    t1, t2 = math.tan(math.radians(psi)), math.tan(math.radians(phi))
    h1 = thick / math.cos(math.radians(psi))
    h2 = thick / math.cos(math.radians(phi))
    back = band(xm + t1 * H / 2, xm - t1 * H / 2, h1)
    slash = band(xm - t2 * H / 2, xm + t2 * H / 2, h2)
    return back, slash


SPECS = {
    # alpha 倾角, M 宽, 左/右斜笔内移, 斜笔交点高, V 底平切宽, 字距, X 反斜杠角, X 斜杠角, X 与 M 的底部间距
    "cross":   dict(alpha=20, W=140, cL=8, cR=3, yv0=80, fb=14, gap=12, psi=34, phi=56, gx=9),
    "redx":    dict(alpha=20, W=140, cL=8, cR=3, yv0=80, fb=14, gap=12, psi=34, phi=56, gx=9),
    "stripes": dict(alpha=20, W=140, cL=8, cR=3, yv0=80, fb=14, gap=12, psi=34, phi=56, gx=9),
    "upright": dict(alpha=0, W=150, cL=6, cR=6, yv0=80, fb=14, gap=26, psi=45, phi=45, gx=18),
}


def measure_gap(m, m2, ys=(2.0, 25.0, 50.0, 75.0, 98.0)):
    """量两个 M 之间在若干高度上的实际水平空隙。"""
    out = []
    for y in ys:
        line = LineString([(-1e4, y), (1e4, y)])
        seg_a, seg_b = line.intersection(m), line.intersection(m2)
        seg_a = [seg_a] if seg_a.geom_type == "LineString" else list(seg_a.geoms)
        seg_b = [seg_b] if seg_b.geom_type == "LineString" else list(seg_b.geoms)
        out.append((y, round(min(g.bounds[0] for g in seg_b) - max(g.bounds[2] for g in seg_a), 2)))
    return out


def wordmark_parts(kind, gap=None, gx=None):
    """返回 (部件列表[(id, 填充, 几何)], xmin, xmax)。局部单位：字高 100。"""
    s = dict(SPECS[kind])
    if gap is not None:
        s["gap"] = gap
    if gx is not None:
        s["gx"] = gx
    alpha = s["alpha"]
    k = math.tan(math.radians(alpha))
    m = letter_m(s["W"], alpha, s["cL"], s["cR"], s["yv0"], s["fb"])
    back, slash = letter_x(alpha, s["psi"], s["phi"])
    # 字距按底边量：斜体字的最右点在顶边、最左点在底边，用包围盒相加会把空隙放大一个斜距
    m2 = translate(m, xoff=s["W"] + s["gap"])
    right_bottom = m2.bounds[2] - H * k
    x0 = right_bottom + s["gx"] - slash.bounds[0]
    back, slash = translate(back, xoff=x0), translate(slash, xoff=x0)
    parts = []
    if kind == "stripes":
        w, g = 20.0, 9.0
        for i in range(3):
            xb = m.bounds[0] - s["gap"] - w / 2 - (2 - i) * (w + g)
            parts.append((f"stripe-{i + 1}", RED, band(xb, xb + H * k, w)))
    parts += [("m-1", WHITE, m), ("m-2", WHITE, m2)]
    if kind in ("cross", "upright"):
        parts += [("x-back", WHITE, back), ("x-slash", RED, slash)]
    elif kind == "redx":
        parts.append(("x", RED, unary_union([back, slash])))
    else:
        parts.append(("x", WHITE, unary_union([back, slash])))
    xmin = min(p[2].bounds[0] for p in parts)
    xmax = max(p[2].bounds[2] for p in parts)
    return parts, xmin, xmax


def compare_page():
    """字距对照表：同一比例尺下排若干 gap，标注实际空隙。"""
    rows = []
    for gap in (0, 3, 6, 9, 12, 20):
        parts, xmin, xmax = wordmark_parts("cross", gap=gap)
        m = parts[0][2]
        m2 = parts[1][2]
        measured = dict(measure_gap(m, m2))
        w = xmax - xmin
        body = "".join(f'<path d="{path_d(g, -xmin, 0)}" fill="{fill}"/>' for _, fill, g in parts)
        rows.append(f'''<div class="row">
  <div class="tag">gap={gap}<br><b>实测 {measured[98]} / {measured[50]} / {measured[2]}</b><br><span>底 / 中 / 顶</span></div>
  <svg viewBox="0 0 {f(w)} 100" height="120" width="{f(w * 1.2)}">{body}</svg>
</div>''')
    return f'''<!doctype html><meta charset="utf-8"><style>
  body{{margin:0;background:#0E1013;color:#D6D9DD;font-family:"Segoe UI","Microsoft YaHei",sans-serif}}
  .row{{display:flex;align-items:center;gap:24px;padding:10px 24px;border-bottom:1px solid #22262B}}
  .tag{{width:200px;font-size:14px;line-height:1.5}} .tag b{{color:#fff}}
  .tag span{{color:#8A9097;font-size:12px}}
</style><div style="padding:16px 24px;font-size:15px">M–M 字距对照（同一比例尺，实测值为水平空隙）</div>
{"".join(rows)}'''


def compare_gx_page():
    """固定 M–M=12，只变 M–X 的底边空隙。"""
    rows = []
    for gx in (6, 9, 12, 15, 18):
        parts, xmin, xmax = wordmark_parts("cross", gx=gx)
        w = xmax - xmin
        body = "".join(f'<path d="{path_d(g, -xmin, 0)}" fill="{fill}"/>' for _, fill, g in parts)
        rows.append(f'''<div class="row">
  <div class="tag">M–X = <b>{gx}</b></div>
  <svg viewBox="0 0 {f(w)} 100" height="120" width="{f(w * 1.2)}">{body}</svg>
</div>''')
    return f'''<!doctype html><meta charset="utf-8"><style>
  body{{margin:0;background:#0E1013;color:#D6D9DD;font-family:"Segoe UI","Microsoft YaHei",sans-serif}}
  .row{{display:flex;align-items:center;gap:24px;padding:10px 24px;border-bottom:1px solid #22262B}}
  .tag{{width:200px;font-size:14px;line-height:1.5;color:#D6D9DD}} .tag b{{color:#fff}}
</style><div style="padding:16px 24px;font-size:15px">固定 M–M = 12，只变 M–X 的底边空隙</div>
{"".join(rows)}'''


def wordmark(kind):
    """返回 (标记, xmin, xmax)。局部单位：字高 100。"""
    parts, xmin, xmax = wordmark_parts(kind)
    return "".join(f'<path d="{path_d(g)}" fill="{fill}"/>' for _, fill, g in parts), xmin, xmax


def export_svg(out_path, kind="cross", pad=5.0, px_width=1024):
    """独立字标 SVG：透明底，坐标已烘焙（无 transform），每条路径带 id。"""
    parts, xmin, xmax = wordmark_parts(kind)
    w = math.ceil(xmax - xmin + 2 * pad)
    h = math.ceil(H + 2 * pad)
    lines = [
        f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {w} {h}" width="{px_width}" height="{round(px_width * h / w)}">',
        '  <title>MMX</title>',
        '  <g id="mmx">',
    ]
    for pid, fill, geom in parts:
        lines.append(f'    <path id="{pid}" fill="{fill}" d="{path_d(geom, pad - xmin, pad)}"/>')
    lines += ['  </g>', '</svg>', '']
    out_path.write_text("\n".join(lines), encoding="utf-8")
    return w, h


def place(markup, xmin, xmax, cx, cy, width):
    s = width / (xmax - xmin)
    tx = cx - s * (xmin + xmax) / 2
    ty = cy - s * H / 2
    return f'<g transform="translate({f(tx)},{f(ty)}) scale({f(s)})">{markup}</g>'


def square(sym_id, kind):
    markup, xmin, xmax = wordmark(kind)
    wm_w = 400.0
    wm_h = wm_w / (xmax - xmin) * H
    car_h, gap = 250.0, 36.0
    top = (512 - (car_h + gap + wm_h)) / 2
    wcy = top + car_h + gap + wm_h / 2
    return f'''<symbol id="{sym_id}" viewBox="0 0 512 512">
  <rect width="512" height="512" rx="72" fill="{PLATE}"/>
  <use href="#car-exploded" x="56" y="{f(top)}" width="400" height="250"/>
  {place(markup, xmin, xmax, 256, wcy, wm_w)}
</symbol>'''


def wide_lockup(sym_id, kind):
    markup, xmin, xmax = wordmark(kind)
    wm_w = xmax - xmin
    car_h = 168.0
    car_w = car_h * 400 / 190
    gap = 40.0
    left = (1024 - (car_w + gap + wm_w)) / 2
    return f'''<symbol id="{sym_id}" viewBox="0 0 1024 512">
  <rect width="1024" height="512" rx="72" fill="{PLATE}"/>
  <use href="#car-assembled" x="{f(left)}" y="{f((512 - car_h) / 2)}" width="{f(car_w)}" height="{f(car_h)}"/>
  {place(markup, xmin, xmax, left + car_w + gap + wm_w / 2, 256, wm_w)}
</symbol>'''


def wordmark_only(sym_id, kind):
    markup, xmin, xmax = wordmark(kind)
    return f'''<symbol id="{sym_id}" viewBox="0 0 1024 512">
  <rect width="1024" height="512" rx="72" fill="{PLATE}"/>
  {place(markup, xmin, xmax, 512, 256, 760)}
</symbol>'''


def lab_page():
    """字形检查页：每个字标放大显示，带字高线。"""
    rows = []
    for kind in ("cross", "stripes", "upright"):
        markup, xmin, xmax = wordmark(kind)
        rows.append(f'''<svg viewBox="0 0 1600 420" width="1600" height="420">
  <rect width="1600" height="420" fill="#0E1013"/>
  <path d="M40 110H1560 M40 310H1560" stroke="#3A4047" stroke-width="1"/>
  {place(markup, xmin, xmax, 800, 210, 1440)}
</svg>''')
    return ("<!doctype html><meta charset='utf-8'><body style='margin:0;background:#222'>"
            + "".join(rows) + "</body>")


SHARED = '''<svg width="0" height="0" style="position:absolute" aria-hidden="true">
  <defs>
    <!-- 车身（车头朝右，局部坐标 400 宽） -->
    <path id="car-body" d="M-5 80 L19 42 L40 43 L113 9 L202 11 L247 37 L395 74 L395 134 L384.4 134 A55 55 0 1 0 275.6 134 L114.4 134 A55 55 0 1 0 5.6 134 L-5 134 Z"/>
    <clipPath id="car-bodyclip"><use href="#car-body"/></clipPath>
    <g id="car-shell">
      <use href="#car-body" fill="#929BA3"/>
      <rect x="-5" y="98" width="400" height="40" fill="#5E666E" clip-path="url(#car-bodyclip)"/>
      <polygon points="228,36 202,15 119,14 60,38 60,48 228,48" fill="#1A1E23"/>
      <path d="M152 13 L147 48" stroke="#929BA3" stroke-width="6"/>
      <path d="M2 27 H34 V33 H6 Z M20 33 H26 V43 H20 Z" fill="#929BA3"/>
    </g>
    <g id="wheel">
      <circle r="47" fill="#474E55"/>
      <circle r="32" fill="#E5352B"/>
      <circle r="24" fill="#14171B"/>
      <g stroke="#E5352B" stroke-width="8">
        <line x1="-25" y1="0" x2="25" y2="0"/>
        <line x1="-12.5" y1="-21.7" x2="12.5" y2="21.7"/>
        <line x1="-12.5" y1="21.7" x2="12.5" y2="-21.7"/>
      </g>
      <circle r="9" fill="#E5352B"/>
      <circle r="3" fill="#14171B"/>
    </g>
    <g id="spring">
      <rect x="-5" y="-24" width="10" height="48" rx="3" fill="#C9CED2"/>
      <g fill="#E5352B">
        <rect x="-10" y="-22" width="20" height="9" rx="2"/>
        <rect x="-10" y="-4.5" width="20" height="9" rx="2"/>
        <rect x="-10" y="13" width="20" height="9" rx="2"/>
      </g>
    </g>
    <symbol id="car-exploded" viewBox="-5 0 400 250">
      <use href="#car-shell" transform="translate(0,-9)"/>
      <path d="M60 80V148 M330 80V148" stroke="#F4F4F1" stroke-opacity=".5" stroke-width="3" stroke-dasharray="6 6"/>
      <use href="#spring" transform="translate(313,111) rotate(-28) scale(0.9)"/>
      <use href="#spring" transform="translate(82,111) rotate(28) scale(0.9)"/>
      <use href="#wheel" transform="translate(60,202)"/>
      <use href="#wheel" transform="translate(330,202)"/>
    </symbol>
    <symbol id="car-assembled" viewBox="-5 0 400 190">
      <use href="#car-shell" transform="translate(0,-9)"/>
      <use href="#wheel" transform="translate(60,133)"/>
      <use href="#wheel" transform="translate(330,133)"/>
    </symbol>
  </defs>
</svg>'''

VARIANTS = [
    ("cross", "V1 红白交叉", "斜体 · MM 白，X 由一白一红两条斜杠交叉"),
    ("redx", "V2 红 X", "斜体 · MM 白，X 整字红"),
    ("stripes", "V3 红条纹", "斜体 · 三道红斜杠 + MMX 全白"),
    ("upright", "V4 正体", "正体宽字 · MM 白，X 一白一红"),
]

tiles = "\n".join(
    f'''  <figure>
    <svg viewBox="0 0 512 512"><use href="#sq-{k}"/></svg>
    <figcaption><b>{title}</b> · {desc}</figcaption>
  </figure>''' for k, title, desc in VARIANTS)

sizes = "\n".join(
    f'''  <div class="set dark">
    <svg width="128" height="128" viewBox="0 0 512 512"><use href="#sq-{k}"/></svg>
    <svg width="64" height="64" viewBox="0 0 512 512"><use href="#sq-{k}"/></svg>
    <svg width="32" height="32" viewBox="0 0 512 512"><use href="#sq-{k}"/></svg>
  </div>''' for k, _, _ in VARIANTS)

light = "\n".join(
    f'    <svg width="64" height="64" viewBox="0 0 512 512"><use href="#sq-{k}"/></svg>' for k, _, _ in VARIANTS)

html = f'''<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<title>Machine-Max 图标方向草图 · 宽体矢量字标</title>
<style>
  :root {{ --page: #1B1D21; --ink: #D6D9DD; --mute: #8A9097; }}
  * {{ box-sizing: border-box; }}
  body {{ margin: 0; background: var(--page); color: var(--ink);
         font-family: "Segoe UI", "Microsoft YaHei", sans-serif; }}
  h1 {{ font-size: 20px; font-weight: 600; margin: 24px 24px 4px; }}
  p.note {{ margin: 0 24px 8px; color: var(--mute); font-size: 13px; }}
  .grid4 {{ display: grid; grid-template-columns: repeat(4, 1fr); gap: 24px; padding: 16px 24px; }}
  .grid2 {{ display: grid; grid-template-columns: repeat(2, 1fr); gap: 24px; padding: 0 24px 16px; }}
  figure {{ margin: 0; }}
  figure svg {{ width: 100%; height: auto; display: block; }}
  figcaption {{ padding: 8px 2px 0; font-size: 14px; }}
  figcaption b {{ color: #fff; }}
  .sizes {{ display: flex; gap: 28px; padding: 8px 24px 24px; align-items: flex-end; flex-wrap: wrap; }}
  .sizes .set {{ display: flex; gap: 10px; align-items: flex-end; padding: 12px; border-radius: 10px; }}
  .sizes .dark {{ background: #111316; }}
  .sizes .light {{ background: #ECECEC; }}
  .sizes svg {{ display: block; }}
</style>
</head>
<body>

<h1>Machine-Max 图标方向草图 · 宽体矢量字标</h1>
<p class="note">粗略比例稿，只验证方向与 64px 可读性，不是定稿。字形由等厚笔画求并集得到（字高 100、笔画厚 24、斜体 20°），不依赖字体文件。配色：底 #0E1013 / 红 #E5352B / 白 #F4F4F1。</p>

{SHARED}

<div class="grid4">
{tiles}
</div>

<div class="grid2">
  <figure>
    <svg viewBox="0 0 1024 512"><use href="#wide-cross"/></svg>
    <figcaption><b>横版组合</b> · 车头朝向字标，用于 README / 百科头图 / 画廊</figcaption>
  </figure>
  <figure>
    <svg viewBox="0 0 1024 512"><use href="#wm-cross"/></svg>
    <figcaption><b>字标单独使用</b> · 不带车，只留字</figcaption>
  </figure>
</div>

<div class="sizes">
{sizes}
  <div class="set light">
{light}
  </div>
</div>

<svg width="0" height="0" style="position:absolute" aria-hidden="true">
  <defs>
{square("sq-cross", "cross")}
{square("sq-redx", "redx")}
{square("sq-stripes", "stripes")}
{square("sq-upright", "upright")}
{wide_lockup("wide-cross", "cross")}
{wordmark_only("wm-cross", "cross")}
  </defs>
</svg>

</body>
</html>
'''

HERE = pathlib.Path(__file__).resolve().parent


def main():
    if "--lab" in sys.argv:
        out = HERE / "letterforms.html"
        out.write_text(lab_page(), encoding="utf-8")
        print("written", out)
    elif "--compare" in sys.argv:
        out = HERE / "gap-compare.html"
        out.write_text(compare_page(), encoding="utf-8")
        print("written", out)
    elif "--gx" in sys.argv:
        out = HERE / "gap-x-compare.html"
        out.write_text(compare_gx_page(), encoding="utf-8")
        print("written", out)
    else:
        out = HERE / "index.html"
        out.write_text(html, encoding="utf-8")
        print("written", out, len(html))
        svg = HERE / "mmx-wordmark.svg"
        print("written", svg, export_svg(svg))
        parts, _, _ = wordmark_parts("cross")
        print("M-M 实测空隙（底/中/顶）：", measure_gap(parts[0][2], parts[1][2]))


if __name__ == "__main__":
    main()
